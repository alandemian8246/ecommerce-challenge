(ns shop.ui.admin
  (:require [clojure.string :as str]
            [reagent.core :as r]
            [shop.ui.api :as api]
            [shop.ui.components :as c]
            [shop.ui.state :as s]))

(def ^:private empty-form
  {:name "" :sku "" :description "" :category "" :price "" :stock "" :weight_kg ""})

(defonce admin
  (r/atom {:q "" :page 1 :result nil :error nil
           :editing nil :form empty-form :errors {} :form-error nil :saving? false
           :categories []
           :import {:dry-run? true :uploading? false :report nil :error nil :file-name nil}}))

(defonce ^:private request-seq (atom 0))
(defonce ^:private debounce (atom nil))

(defn- load! []
  (let [{:keys [q page]} @admin
        n (swap! request-seq inc)]
    (-> (api/request "GET" "/api/products" {:params {:q (str/trim q) :page page :page_size 20 :sort "newest"}})
        (.then (fn [{:keys [ok? body]}]
                 (when (= n @request-seq)
                   (swap! admin assoc :result (when ok? body) :error (when-not ok? (:error body)))))))
    (-> (api/request "GET" "/api/categories")
        (.then (fn [{:keys [ok? body]}] (when ok? (swap! admin assoc :categories body)))))))

(defn- open-form! [product]
  (swap! admin assoc
         :editing (if product (:id product) :new)
         :version (:version product)
         :form (if product
                 (merge empty-form (select-keys product (keys empty-form)) {:stock (str (:stock product))})
                 empty-form)
         :errors {} :form-error nil))

(defn- close-form! []
  (swap! admin assoc :editing nil :errors {} :form-error nil))

(defn- save! []
  (let [{:keys [editing form version]} @admin
        new? (= :new editing)]
    (swap! admin assoc :saving? true :errors {} :form-error nil)
    (-> (api/request (if new? "POST" "PUT")
                     (if new? "/api/products" (str "/api/products/" editing))
                     {:json (cond-> form (not new?) (assoc :version version))})
        (.then (fn [{:keys [ok? status body]}]
                 (swap! admin assoc :saving? false)
                 (cond
                   ok? (do (close-form!)
                           (s/flash! :success (str (:name body) (if new? " created" " saved")))
                           (load!))
                   (= 422 status) (swap! admin assoc :errors (:details body) :form-error (:error body))
                   :else (swap! admin assoc :form-error (:error body))))))))

(defn- delete! [{:keys [id name]}]
  (when (js/confirm (str "Delete \"" name "\"? Existing orders keep their history."))
    (-> (api/request "DELETE" (str "/api/products/" id))
        (.then (fn [{:keys [ok? body]}]
                 (if ok?
                   (do (s/flash! :success (str name " deleted")) (load!))
                   (s/flash! :error (:error body))))))))

(defn- form-input [k label & [attrs]]
  (let [{:keys [form errors]} @admin
        id (str "product-" (name k))]
    [c/field {:label label :id id :error (get errors k)}
     [(if (= k :description) :textarea :input)
      (merge {:id id :value (get form k)
              :on-change #(swap! admin assoc-in [:form k] (.. % -target -value))}
             attrs)]]))

(defn- product-form []
  (let [{:keys [editing saving? form-error categories]} @admin]
    [:div.modal-backdrop {:on-click #(when (= (.-target %) (.-currentTarget %)) (close-form!))}
     [:form.modal {:on-submit (fn [e] (.preventDefault e) (save!))
                   :role "dialog" :aria-modal true :aria-labelledby "product-form-title"}
      [:h2#product-form-title (if (= :new editing) "New product" "Edit product")]
      [form-input :name "Name" {:maxLength 200}]
      [:div.row
       [form-input :sku "SKU" {:maxLength 64}]
       [form-input :category "Category" {:list "category-options" :maxLength 64}]]
      [:datalist#category-options (for [cat categories] ^{:key cat} [:option {:value cat}])]
      [form-input :description "Description" {:rows 3 :maxLength 2000}]
      [:div.row
       [form-input :price "Price (USD)" {:inputMode "decimal"}]
       [form-input :stock "Stock" {:inputMode "numeric"}]
       [form-input :weight_kg "Weight (kg)" {:inputMode "decimal"}]]
      [c/banner :error form-error]
      [:div.actions
       [:button.secondary {:type "button" :on-click close-form!} "Cancel"]
       [:button.primary {:type "submit" :disabled saving?} (if saving? "Saving" "Save")]]]]))

(defn- upload! [file-input]
  (when-let [file (some-> file-input .-files (aget 0))]
    (let [data (js/FormData.)
          dry-run? (get-in @admin [:import :dry-run?])]
      (.append data "file" file)
      (swap! admin update :import assoc :uploading? true :error nil :report nil)
      (-> (api/request "POST" "/api/imports" {:form-data data :params {:dry_run dry-run?}})
          (.then (fn [{:keys [ok? body]}]
                   (swap! admin update :import assoc
                          :uploading? false
                          :report (when ok? body)
                          :error (when-not ok? (:error body)))
                   (when (and ok? (not dry-run?)) (load!))))))))

(defn- import-report [{:keys [dry_run total_rows created updated unchanged failed superseded blank
                              errors superseded_rows]}]
  [:div.report
   [:p (if dry_run "Dry run: nothing was saved. " "Import complete. ")
    (str total_rows " rows read.")]
   [:dl.stats
    (for [[label v] [["Created" created] ["Updated" updated] ["Unchanged" unchanged]
                     ["Rejected" failed] ["Superseded" superseded] ["Blank" blank]]]
      ^{:key label} [:div [:dt label] [:dd v]])]
   (when (seq errors)
     [:details {:open true}
      [:summary (str failed " rejected rows")]
      [:table
       [:thead [:tr [:th "Row"] [:th "SKU"] [:th "Name"] [:th "Problems"]]]
       [:tbody
        (for [{:keys [row sku name errors]} errors]
          ^{:key row}
          [:tr [:td row] [:td (or sku "-")] [:td (or name "-")]
           [:td (str/join "; " (map (fn [[k v]] (str (clojure.core/name k) " " v)) errors))]])]]])
   (when (seq superseded_rows)
     [:details
      [:summary (str superseded " rows replaced by a later row with the same SKU")]
      [:table
       [:thead [:tr [:th "Row"] [:th "SKU"] [:th "Replaced by row"]]]
       [:tbody
        (for [{:keys [row sku superseded_by_row]} superseded_rows]
          ^{:key row} [:tr [:td row] [:td sku] [:td superseded_by_row]])]]])])

(defn- import-panel []
  (r/with-let [file-input (atom nil)]
    (let [{:keys [dry-run? uploading? report error file-name]} (:import @admin)]
      [:section.panel
       [:h2 "Import from CSV"]
       [:p.muted.small "Columns: name, sku, description, category, price, stock, weight_kg. "
        "Rows are matched by SKU: new SKUs are created, existing ones are updated, and the last row wins when a SKU repeats."]
       [:div.import-controls
        [:input {:type "file" :accept ".csv,text/csv" :ref #(reset! file-input %)
                 :on-change #(swap! admin assoc-in [:import :file-name] (some-> % .-target .-files (aget 0) .-name))}]
        [:label.checkbox
         [:input {:type "checkbox" :checked dry-run?
                  :on-change #(swap! admin assoc-in [:import :dry-run?] (.. % -target -checked))}]
         "Dry run (validate only)"]
        [:button.primary {:disabled (or uploading? (nil? file-name)) :on-click #(upload! @file-input)}
         (cond uploading? "Uploading" dry-run? "Validate" :else "Import")]]
       [c/banner :error error]
       (when report [import-report report])])))

(defn- products-table []
  (let [{:keys [result error q]} @admin]
    [:section.panel
     [:div.panel-header
      [:h2 "Products"]
      [:input.search {:type "search" :placeholder "Filter" :aria-label "Filter products" :value q
                      :on-change (fn [e]
                                   (swap! admin assoc :q (.. e -target -value) :page 1)
                                   (js/clearTimeout @debounce)
                                   (reset! debounce (js/setTimeout load! 250)))}]
      [:button.primary {:on-click #(open-form! nil)} "New product"]]
     [c/banner :error error]
     (when result
       [:<>
        [:div.table-wrap
         [:table
          [:thead [:tr [:th "SKU"] [:th "Name"] [:th "Category"] [:th.num "Price"] [:th.num "Stock"]
                   [:th.num "Weight"] [:th]]]
          [:tbody
           (for [{:keys [id sku name category price stock weight_kg] :as p} (:items result)]
             ^{:key id}
             [:tr
              [:td [:code sku]] [:td name] [:td category]
              [:td.num (s/format-money (s/->cents price))]
              [:td.num {:class (when (zero? stock) "warn")} stock]
              [:td.num weight_kg " kg"]
              [:td.actions
               [:button.link {:on-click #(open-form! p)} "Edit"]
               [:button.link.danger {:on-click #(delete! p)} "Delete"]]])]]]
        (when (empty? (:items result)) [:p.empty "No products yet. Create one or import a CSV."])
        [c/pagination result #(do (swap! admin assoc :page %) (load!))]])]))

(defn page []
  (r/with-let [_ (load!)]
    [:div.admin
     [import-panel]
     [products-table]
     (when (:editing @admin) [product-form])]))
