(ns shop.order.repo
  (:require [honey.sql :as sql]
            [next.jdbc :as jdbc]
            [next.jdbc.sql :as jdbc.sql]
            [shop.db :as db]))

(defn lock-idempotency-key! [tx k]
  (jdbc/execute-one! tx ["SELECT 1 AS locked FROM (SELECT pg_advisory_xact_lock(hashtext(?))) AS l" k]))

(defn lock-products [tx ids]
  (jdbc/execute! tx
                 (sql/format {:select [:id :sku :name :price :stock]
                              :from :products
                              :where [:and [:in :id ids] [:= :deleted_at nil]]
                              :order-by [:id]
                              :for :update})
                 db/opts))

(defn decrement-stock! [tx product-id quantity]
  (-> (jdbc/execute-one! tx
                         ["UPDATE products
                           SET stock = stock - ?, version = version + 1, updated_at = now()
                           WHERE id = ? AND stock >= ?"
                          quantity product-id quantity])
      :next.jdbc/update-count
      pos?))

(defn insert-order! [tx order lines]
  (jdbc.sql/insert! tx :orders
                    {:id (:id order)
                     :idempotency_key (:idempotency-key order)
                     :request_hash (:request-hash order)
                     :status (:status order)
                     :customer_name (:customer-name order)
                     :customer_email (:customer-email order)
                     :total (:total order)
                     :payment_ref (:payment-ref order)
                     :card_last4 (:card-last4 order)})
  (jdbc.sql/insert-multi! tx :order_items
                          [:order_id :product_id :sku :name :unit_price :quantity :line_total]
                          (mapv (juxt (constantly (:id order)) :product-id :sku :name
                                      :unit-price :quantity :line-total)
                                lines)))

(defn- attach-items [ds orders]
  (if (empty? orders)
    []
    (let [items (group-by :order-id
                          (jdbc/execute! ds
                                         (sql/format {:select [:order_id :product_id :sku :name
                                                               :unit_price :quantity :line_total]
                                                      :from :order_items
                                                      :where [:in :order_id (mapv :id orders)]
                                                      :order-by [:id]})
                                         db/opts))]
      (mapv #(assoc % :items (get items (:id %) [])) orders))))

(defn find-by-id [ds id]
  (first (attach-items ds (jdbc/execute! ds ["SELECT * FROM orders WHERE id = ?" id] db/opts))))

(defn find-by-idempotency-key [ds k]
  (first (attach-items ds (jdbc/execute! ds ["SELECT * FROM orders WHERE idempotency_key = ?" k] db/opts))))

(defn recent [ds limit]
  (attach-items ds (jdbc/execute! ds
                                  ["SELECT * FROM orders ORDER BY created_at DESC, id LIMIT ?" limit]
                                  db/opts)))
