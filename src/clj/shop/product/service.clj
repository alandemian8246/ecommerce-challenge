(ns shop.product.service
  (:require [next.jdbc :as jdbc]
            [shop.db :as db]
            [shop.errors :as errors]
            [shop.product.csv :as csv]
            [shop.product.repo :as repo]
            [shop.product.validation :as v]))

(defn- validated [raw]
  (let [{:keys [product errors]} (v/validate raw)]
    (when errors
      (errors/validation! "Invalid product" errors))
    product))

(defn- with-unique-sku [f sku]
  (try
    (f)
    (catch Exception e
      (if (db/unique-violation? e)
        (errors/conflict! (str "A product with SKU " sku " already exists") {:sku "already exists"})
        (throw e)))))

(defn get-product [ds id]
  (or (repo/find-by-id ds id)
      (errors/not-found! "Product not found")))

(defn search [ds params]
  (repo/search ds params))

(defn categories [ds]
  (repo/categories ds))

(defn create! [ds raw]
  (let [product (validated raw)]
    (or (with-unique-sku #(repo/create! ds product) (:sku product))
        (errors/conflict! (str "A product with SKU " (:sku product) " already exists")
                          {:sku "already exists"}))))

(defn update! [ds id raw]
  (let [version (v/parse-int (:version raw))
        _ (when-not version
            (errors/validation! "Invalid product" {:version "is required"}))
        product (validated raw)]
    (or (with-unique-sku #(repo/update! ds id version product) (:sku product))
        (if (repo/find-by-id ds id)
          (errors/conflict! "The product was modified by someone else. Reload and try again.")
          (errors/not-found! "Product not found")))))

(defn delete! [ds id]
  (when-not (repo/soft-delete! ds id)
    (errors/not-found! "Product not found")))

(defn import-csv! [ds reader {:keys [dry-run? max-rows]}]
  (let [parsed (try
                 (csv/read-rows reader {:max-rows max-rows})
                 (catch Exception e
                   {:error (str "The file is not valid CSV: " (ex-message e))}))]
    (when-let [message (:error parsed)]
      (errors/validation! message nil))
    (let [{:keys [accepted invalid superseded blank]} (csv/plan (:rows parsed))
          outcomes (jdbc/with-transaction [tx ds {:rollback-only dry-run?}]
                     (mapv (fn [{:keys [row product]}]
                             {:row row :sku (:sku product) :outcome (repo/upsert! tx product)})
                           (sort-by (comp :sku :product) accepted)))
          counts (frequencies (map :outcome outcomes))]
      {:dry-run? (boolean dry-run?)
       :total-rows (count (:rows parsed))
       :created (get counts :created 0)
       :updated (get counts :updated 0)
       :unchanged (get counts :unchanged 0)
       :failed (count invalid)
       :superseded (count superseded)
       :blank (count blank)
       :errors invalid
       :superseded-rows superseded
       :blank-rows blank})))
