(ns shop.ui.state
  (:require [cljs.reader :as reader]
            [reagent.core :as r]))

(def ^:private cart-storage-key "shop.cart")

(defn- load-cart []
  (try
    (or (some-> (.getItem js/localStorage cart-storage-key) reader/read-string) {})
    (catch :default _ {})))

(defonce state
  (r/atom {:route :shop
           :cart (load-cart)
           :checkout-key (str (random-uuid))
           :flash nil}))

(defonce ^:private persist-cart
  (add-watch state ::persist
             (fn [_ _ old new]
               (when (not= (:cart old) (:cart new))
                 (try
                   (.setItem js/localStorage cart-storage-key (pr-str (:cart new)))
                   (catch :default _ nil))))))

(defn ->cents [price]
  (js/Math.round (* 100 (js/parseFloat price))))

(defn format-money [cents]
  (str "$" (.toLocaleString (/ cents 100) "en-US" #js {:minimumFractionDigits 2
                                                       :maximumFractionDigits 2})))

(defn cents->decimal [cents]
  (.toFixed (/ cents 100) 2))

(defn flash! [kind message]
  (let [id (random-uuid)]
    (swap! state assoc :flash {:kind kind :message message :id id})
    (js/setTimeout #(when (= id (get-in @state [:flash :id])) (swap! state dissoc :flash)) 4000)))

(defn- cart-changed [s]
  (assoc s :checkout-key (str (random-uuid))))

(defn cart-lines []
  (vals (:cart @state)))

(defn cart-count []
  (reduce + 0 (map :quantity (cart-lines))))

(defn cart-total-cents []
  (reduce + 0 (map (fn [{:keys [product quantity]}]
                     (* quantity (->cents (:price product))))
                   (cart-lines))))

(defn in-cart [product-id]
  (get-in @state [:cart product-id :quantity] 0))

(defn add-to-cart! [product]
  (swap! state (fn [s]
                 (-> s
                     (update-in [:cart (:id product)]
                                (fn [line]
                                  {:product product
                                   :quantity (min (:stock product) (inc (or (:quantity line) 0)))}))
                     cart-changed))))

(defn set-quantity! [product-id quantity]
  (swap! state (fn [s]
                 (let [stock (get-in s [:cart product-id :product :stock])
                       q (max 1 (min stock quantity))]
                   (-> s
                       (assoc-in [:cart product-id :quantity] q)
                       cart-changed)))))

(defn remove-from-cart! [product-id]
  (swap! state #(-> % (update :cart dissoc product-id) cart-changed)))

(defn refresh-cart-product! [product]
  (swap! state (fn [s]
                 (if (get-in s [:cart (:id product)])
                   (-> s
                       (assoc-in [:cart (:id product) :product] product)
                       (update-in [:cart (:id product) :quantity] #(min % (:stock product)))
                       cart-changed)
                   s))))

(defn clear-cart! []
  (swap! state #(-> % (assoc :cart {}) cart-changed)))
