(ns shop.ui.orders
  (:require [reagent.core :as r]
            [shop.ui.api :as api]
            [shop.ui.components :as c]
            [shop.ui.state :as s]))

(defonce orders (r/atom {:items nil :error nil}))

(defn- load! []
  (-> (api/request "GET" "/api/orders" {:params {:limit 50}})
      (.then (fn [{:keys [ok? body]}]
               (reset! orders {:items (when ok? body) :error (when-not ok? (:error body))})))))

(defn page []
  (r/with-let [_ (load!)]
    (let [{:keys [items error]} @orders]
      [:section.panel
       [:h2 "Recent orders"]
       [c/banner :error error]
       (cond
         (nil? items) [:p.muted "Loading orders"]
         (empty? items) [:p.empty "No orders yet."]
         :else
         [:div.table-wrap
          [:table
           [:thead [:tr [:th "Order"] [:th "Placed"] [:th "Customer"] [:th "Items"] [:th.num "Total"]
                    [:th "Payment"]]]
           [:tbody
            (for [{:keys [id created_at customer_name customer_email items total card_last4 payment_ref]} items]
              ^{:key id}
              [:tr
               [:td [:code (c/short-id id)]]
               [:td (c/date-time created_at)]
               [:td customer_name [:div.muted.small customer_email]]
               [:td [:ul.plain (for [i items] ^{:key (:product_id i)}
                                 [:li (:quantity i) " × " (:name i) " "
                                  [:span.muted.small "(" (:sku i) ")"]])]]
               [:td.num (s/format-money (s/->cents total))]
               [:td "•••• " card_last4 [:div.muted.small payment_ref]]])]]])])))
