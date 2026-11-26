(ns shop.ui.catalog
  (:require [clojure.string :as str]
            [reagent.core :as r]
            [shop.ui.api :as api]
            [shop.ui.components :as c]
            [shop.ui.state :as s]))

(defonce catalog
  (r/atom {:q "" :category "" :in-stock? false :sort "name" :page 1
           :result nil :loading? false :error nil :categories []}))

(defonce ^:private request-seq (atom 0))
(defonce ^:private debounce (atom nil))

(defn load! []
  (let [{:keys [q category in-stock? sort page]} @catalog
        n (swap! request-seq inc)]
    (swap! catalog assoc :loading? true)
    (-> (api/request "GET" "/api/products" {:params {:q (str/trim q) :category category
                                                     :in_stock in-stock? :sort sort
                                                     :page page :page_size 12}})
        (.then (fn [{:keys [ok? body]}]
                 (when (= n @request-seq)
                   (swap! catalog assoc
                          :loading? false
                          :result (when ok? body)
                          :error (when-not ok? (:error body)))))))))

(defn load-categories! []
  (-> (api/request "GET" "/api/categories")
      (.then (fn [{:keys [ok? body]}]
               (when ok? (swap! catalog assoc :categories body))))))

(defn- update-filter! [k v & {:keys [debounced?]}]
  (swap! catalog assoc k v :page 1)
  (js/clearTimeout @debounce)
  (if debounced?
    (reset! debounce (js/setTimeout load! 250))
    (load!)))

(defn- search-bar []
  (let [{:keys [q category in-stock? sort categories]} @catalog]
    [:div.toolbar
     [:input.search {:type "search" :placeholder "Search by name, SKU or description"
                     :aria-label "Search products" :value q
                     :on-change #(update-filter! :q (.. % -target -value) :debounced? true)}]
     [:select {:aria-label "Category" :value category
               :on-change #(update-filter! :category (.. % -target -value))}
      [:option {:value ""} "All categories"]
      (for [cat categories] ^{:key cat} [:option {:value cat} cat])]
     [:select {:aria-label "Sort" :value sort
               :on-change #(update-filter! :sort (.. % -target -value))}
      [:option {:value "name"} "Name"]
      [:option {:value "price_asc"} "Price: low to high"]
      [:option {:value "price_desc"} "Price: high to low"]
      [:option {:value "newest"} "Newest"]]
     [:label.checkbox
      [:input {:type "checkbox" :checked in-stock?
               :on-change #(update-filter! :in-stock? (.. % -target -checked))}]
      "In stock only"]]))

(defn- product-card [{:keys [id name sku description category price stock weight_kg] :as product}]
  (let [qty (s/in-cart id)
        sold-out? (zero? stock)]
    [:article.card
     [:div.card-body
      [:div.card-meta [:span.badge category] [:span.muted sku]]
      [:h3 name]
      [:p.description description]]
     [:div.card-footer
      [:div
       [:div.price (s/format-money (s/->cents price))]
       [:div.muted.small
        (cond sold-out? "Out of stock"
              (< stock 10) (str "Only " stock " left")
              :else (str stock " in stock"))
        " · " weight_kg " kg"]]
      [:button {:disabled (or sold-out? (>= qty stock))
                :on-click #(s/add-to-cart! product)}
       (if (pos? qty) (str "Add (" qty ")") "Add to cart")]]]))

(defn- results []
  (let [{:keys [result loading? error]} @catalog]
    [:section
     [c/banner :error error]
     (cond
       (and loading? (nil? result)) [:p.muted "Loading products"]
       (and result (empty? (:items result))) [:p.empty "No products match your search."]
       result [:<>
               [:p.muted.small (str (:total result) (if (= 1 (:total result)) " product" " products"))]
               [:div.grid {:class (when loading? "loading")}
                (for [p (:items result)] ^{:key (:id p)} [product-card p])]
               [c/pagination result #(do (swap! catalog assoc :page %) (load!))]])]))

(defonce checkout
  (r/atom {:form {:name "" :email "" :card_number "4242 4242 4242 4242" :expiry "12/30" :cvc "123"}
           :errors {} :error nil :submitting? false :order nil}))

(defn- refresh-cart! []
  (doseq [{:keys [product]} (s/cart-lines)]
    (-> (api/request "GET" (str "/api/products/" (:id product)))
        (.then (fn [{:keys [ok? status body]}]
                 (cond ok? (s/refresh-cart-product! body)
                       (= 404 status) (s/remove-from-cart! (:id product))))))))

(defn- error-message [{:keys [status body]}]
  (let [shortages (get-in body [:details :insufficient_stock])]
    (cond
      (seq shortages)
      (str (:error body) ": "
           (str/join ", " (map #(str (:name %) " (" (:available %) " available)") shortages))
           ". Your cart was updated.")

      (= 402 status) (str "Payment failed: " (:error body))
      :else (:error body))))

(defn- place-order! []
  (let [{:keys [form]} @checkout
        cart (s/cart-lines)]
    (swap! checkout assoc :submitting? true :error nil :errors {})
    (-> (api/request "POST" "/api/orders"
                     {:headers {"Idempotency-Key" (:checkout-key @s/state)}
                      :json {:items (map (fn [{:keys [product quantity]}]
                                           {:product_id (:id product) :quantity quantity})
                                         cart)
                             :customer {:name (:name form) :email (:email form)}
                             :payment (select-keys form [:card_number :expiry :cvc])
                             :expected_total (s/cents->decimal (s/cart-total-cents))}})
        (.then (fn [{:keys [ok? status body] :as response}]
                 (swap! checkout assoc :submitting? false)
                 (cond
                   ok? (do (swap! checkout assoc :order body)
                           (s/clear-cart!)
                           (load!))
                   (= 422 status) (swap! checkout assoc :errors (:details body) :error (:error body))
                   :else (do (swap! checkout assoc :error (error-message response))
                             (when (= 409 status) (refresh-cart!)))))))))

(defn- checkout-field [k label attrs]
  (let [{:keys [form errors]} @checkout
        error-key (keyword (case k
                             (:name :email) (str "customer." (name k))
                             (str "payment." (name k))))]
    [c/field {:label label :id (str "checkout-" (name k)) :error (get errors error-key)}
     [:input (merge {:id (str "checkout-" (name k)) :value (get form k)
                     :on-change #(swap! checkout assoc-in [:form k] (.. % -target -value))}
                    attrs)]]))

(defn- order-confirmation [{:keys [id total items]}]
  [:div.confirmation
   [:h3 "Order placed"]
   [:p "Order " [:code (c/short-id id)] " was paid. Total " [:strong (s/format-money (s/->cents total))]]
   [:ul (for [i items] ^{:key (:product_id i)} [:li (:quantity i) " × " (:name i)])]
   [:button.secondary {:on-click #(swap! checkout assoc :order nil)} "Continue shopping"]])

(defn- cart-panel []
  (let [lines (sort-by (comp :name :product) (s/cart-lines))
        {:keys [submitting? error errors order]} @checkout]
    [:aside.cart
     [:h2 "Cart"]
     (cond
       order [order-confirmation order]
       (empty? lines) [:p.muted "Your cart is empty."]
       :else
       [:<>
        [:ul.cart-lines
         (for [{:keys [product quantity]} lines]
           ^{:key (:id product)}
           [:li
            [:div.cart-line-name (:name product)
             [:div.muted.small (s/format-money (s/->cents (:price product))) " each"]]
            [:input.qty {:type "number" :min 1 :max (:stock product) :value quantity
                         :aria-label (str "Quantity of " (:name product))
                         :on-change #(let [v (js/parseInt (.. % -target -value) 10)]
                                       (when-not (js/isNaN v) (s/set-quantity! (:id product) v)))}]
            [:button.link {:on-click #(s/remove-from-cart! (:id product))
                           :aria-label (str "Remove " (:name product))} "Remove"]])]
        [:div.cart-total [:span "Total"] [:strong (s/format-money (s/cart-total-cents))]]
        [:form.checkout {:on-submit (fn [e] (.preventDefault e) (place-order!))}
         [:h3 "Checkout"]
         [checkout-field :name "Full name" {:autoComplete "name" :required true}]
         [checkout-field :email "Email" {:type "email" :autoComplete "email" :required true}]
         [checkout-field :card_number "Card number" {:inputMode "numeric" :autoComplete "cc-number"}]
         [:div.row
          [checkout-field :expiry "Expiry (MM/YY)" {:autoComplete "cc-exp"}]
          [checkout-field :cvc "CVC" {:inputMode "numeric" :autoComplete "cc-csc"}]]
         [:p.hint "Fake payments. Any valid card number is approved. "
          "Use 4000 0000 0000 0002 for a decline or 4000 0000 0000 9995 for insufficient funds."]
         [c/banner :error error]
         (when (and (seq errors) (not (some #(re-find #"^(customer|payment)\." (name %)) (keys errors))))
           [c/error-details errors])
         [:button.primary {:type "submit" :disabled submitting?}
          (if submitting? "Processing" (str "Pay " (s/format-money (s/cart-total-cents))))]]])]))

(defn page []
  (r/with-let [_ (do (load!) (load-categories!))]
    [:div.shop-layout
     [:div
      [search-bar]
      [results]]
     [cart-panel]]))
