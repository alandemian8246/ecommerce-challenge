(ns shop.order.service
  (:require [next.jdbc :as jdbc]
            [shop.errors :as errors]
            [shop.order.repo :as repo]
            [shop.order.validation :as validation]
            [shop.payment :as payment])
  (:import (java.nio.charset StandardCharsets)
           (java.security MessageDigest)
           (java.time Instant ZoneOffset)
           (java.util HexFormat)))

(def max-idempotency-key-length 100)

(defn- request-hash [{:keys [items customer expected-total card-number]}]
  (let [payload (pr-str [items customer (some-> expected-total str) (subs card-number (- (count card-number) 4))])
        digest (.digest (MessageDigest/getInstance "SHA-256")
                        (.getBytes ^String payload StandardCharsets/UTF_8))]
    (.formatHex (HexFormat/of) digest)))

(defn- validated [body]
  (let [{:keys [request errors]} (validation/validate body (.atZone (Instant/now) ZoneOffset/UTC))]
    (when errors
      (errors/validation! "Invalid order" errors))
    request))

(defn- price-lines [items products]
  (let [by-id (into {} (map (juxt :id identity)) products)
        missing (remove by-id (keys items))]
    (when (seq missing)
      (errors/not-found! (str "Products no longer available: " (vec missing))))
    (let [shortages (for [[id qty] items
                          :let [p (by-id id)]
                          :when (< (:stock p) qty)]
                      {:product_id id :sku (:sku p) :name (:name p)
                       :requested qty :available (:stock p)})]
      (when (seq shortages)
        (errors/conflict! "Not enough stock for some items" {:insufficient_stock (vec shortages)})))
    (for [[id qty] items
          :let [p (by-id id)]]
      {:product-id id
       :sku (:sku p)
       :name (:name p)
       :unit-price (:price p)
       :quantity qty
       :line-total (.setScale ^BigDecimal (* (:price p) qty) 2)})))

(defn- check-expected-total [expected total]
  (when (and expected (not (zero? (compare expected total))))
    (errors/conflict! "Prices changed since the cart was loaded. Review the cart and try again."
                      {:expected_total (str expected) :actual_total (str total)})))

(defn- create-order! [tx gateway idempotency-key hash {:keys [items customer card-number expected-total]}]
  (let [lines (price-lines items (repo/lock-products tx (vec (keys items))))
        total (.setScale ^BigDecimal (reduce + 0M (map :line-total lines)) 2)
        _ (check-expected-total expected-total total)
        charge (payment/charge gateway {:amount total :card-number card-number})]
    (when-not (:approved? charge)
      (errors/payment-declined! (:message charge) {:code (:code charge)}))
    (doseq [{:keys [product-id quantity]} lines]
      (when-not (repo/decrement-stock! tx product-id quantity)
        (errors/conflict! "Not enough stock for some items")))
    (let [order-id (random-uuid)]
      (repo/insert-order! tx
                          {:id order-id
                           :idempotency-key idempotency-key
                           :request-hash hash
                           :status "paid"
                           :customer-name (:name customer)
                           :customer-email (:email customer)
                           :total total
                           :payment-ref (:reference charge)
                           :card-last4 (subs card-number (- (count card-number) 4))}
                          lines)
      (repo/find-by-id tx order-id))))

(defn place-order! [{:keys [ds payment]} idempotency-key body]
  (when (and idempotency-key (> (count idempotency-key) max-idempotency-key-length))
    (errors/validation! "Invalid Idempotency-Key header"
                        {"Idempotency-Key" (str "must be at most " max-idempotency-key-length " characters")}))
  (let [request (validated body)
        hash (request-hash request)]
    (jdbc/with-transaction [tx ds]
      (when idempotency-key
        (repo/lock-idempotency-key! tx idempotency-key))
      (if-let [existing (some->> idempotency-key (repo/find-by-idempotency-key tx))]
        (if (= hash (:request-hash existing))
          {:order existing :replayed? true}
          (errors/conflict! "This Idempotency-Key was already used for a different order"))
        {:order (create-order! tx payment idempotency-key hash request)
         :replayed? false}))))

(defn get-order [ds id]
  (or (repo/find-by-id ds id)
      (errors/not-found! "Order not found")))

(defn recent-orders [ds limit]
  (repo/recent ds limit))
