(ns shop.ui.core
  (:require [reagent.dom.client :as rdc]
            [shop.ui.admin :as admin]
            [shop.ui.catalog :as catalog]
            [shop.ui.components :as c]
            [shop.ui.orders :as orders]
            [shop.ui.state :as s]))

(def ^:private routes
  {"#/manage" :manage
   "#/orders" :orders})

(defn- sync-route! []
  (swap! s/state assoc :route (get routes (.. js/window -location -hash) :shop)))

(defn- nav-link [route href label]
  [:a {:href href :class (when (= route (:route @s/state)) "active")
       :aria-current (when (= route (:route @s/state)) "page")}
   label])

(defn- flash []
  (when-let [{:keys [kind message]} (:flash @s/state)]
    [:div.flash [c/banner kind message]]))

(defn- app []
  [:<>
   [:header.topbar
    [:a.brand {:href "#/"} "Shop"]
    [:nav
     [nav-link :shop "#/" (let [n (s/cart-count)] (if (pos? n) (str "Catalog · " n " in cart") "Catalog"))]
     [nav-link :manage "#/manage" "Manage products"]
     [nav-link :orders "#/orders" "Orders"]]]
   [flash]
   [:main
    (case (:route @s/state)
      :manage [admin/page]
      :orders [orders/page]
      [catalog/page])]])

(defonce ^:private root (rdc/create-root (js/document.getElementById "app")))

(defn ^:dev/after-load render []
  (rdc/render root [app]))

(defn init []
  (sync-route!)
  (.addEventListener js/window "hashchange" sync-route!)
  (render))
