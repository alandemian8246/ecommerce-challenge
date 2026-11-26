(ns shop.ui.components
  (:require [clojure.string :as str]))

(defn field [{:keys [label error id]} input]
  [:label.field {:for id}
   [:span.field-label label]
   input
   (when error [:span.field-error error])])

(defn banner [kind message]
  (when message
    [:div.banner {:class (name kind) :role (if (= kind :error) "alert" "status")} message]))

(defn pagination [{:keys [page page_size total]} on-page]
  (let [pages (max 1 (js/Math.ceil (/ total page_size)))]
    (when (> pages 1)
      [:nav.pagination
       [:button.secondary {:disabled (<= page 1) :on-click #(on-page (dec page))} "Previous"]
       [:span (str "Page " page " of " pages)]
       [:button.secondary {:disabled (>= page pages) :on-click #(on-page (inc page))} "Next"]])))

(defn error-details [details]
  (when (map? details)
    [:ul.error-list
     (for [[k v] details]
       ^{:key (str k)} [:li [:code (name k)] " " (if (string? v) v (str v))])]))

(defn short-id [id]
  (first (str/split (str id) #"-")))

(defn date-time [iso]
  (when iso (.toLocaleString (js/Date. iso))))
