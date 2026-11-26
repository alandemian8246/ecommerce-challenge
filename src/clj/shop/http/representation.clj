(ns shop.http.representation
  (:require [shop.db :as db]))

(defn- decimal-str [^BigDecimal d]
  (when d (.toPlainString d)))

(defn- weight-str [^BigDecimal d]
  (when d (.toPlainString (.stripTrailingZeros d))))

(defn product [p]
  {:id (:id p)
   :sku (:sku p)
   :name (:name p)
   :description (:description p)
   :category (:category p)
   :price (decimal-str (:price p))
   :stock (:stock p)
   :weight_kg (weight-str (:weight-kg p))
   :version (:version p)
   :created_at (db/->iso (:created-at p))
   :updated_at (db/->iso (:updated-at p))})

(defn- order-item [i]
  {:product_id (:product-id i)
   :sku (:sku i)
   :name (:name i)
   :unit_price (decimal-str (:unit-price i))
   :quantity (:quantity i)
   :line_total (decimal-str (:line-total i))})

(defn order [o]
  {:id (str (:id o))
   :status (:status o)
   :customer_name (:customer-name o)
   :customer_email (:customer-email o)
   :total (decimal-str (:total o))
   :payment_ref (:payment-ref o)
   :card_last4 (:card-last-4 o)
   :created_at (db/->iso (:created-at o))
   :items (mapv order-item (:items o))})

(defn import-report [r]
  {:dry_run (:dry-run? r)
   :total_rows (:total-rows r)
   :created (:created r)
   :updated (:updated r)
   :unchanged (:unchanged r)
   :failed (:failed r)
   :superseded (:superseded r)
   :blank (:blank r)
   :errors (mapv #(select-keys % [:row :sku :name :errors]) (:errors r))
   :superseded_rows (mapv (fn [s]
                            {:row (:row s)
                             :sku (:sku s)
                             :superseded_by_row (:superseded-by-row s)
                             :identical (:identical? s)})
                          (:superseded-rows r))
   :blank_rows (:blank-rows r)})
