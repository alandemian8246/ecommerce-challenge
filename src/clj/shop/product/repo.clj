(ns shop.product.repo
  (:require [clojure.string :as str]
            [honey.sql :as sql]
            [next.jdbc :as jdbc]
            [shop.db :as db]))

(def ^:private columns
  [:id :sku :name :description :category :price :stock :weight_kg :version :created_at :updated_at])

(def ^:private returning
  "RETURNING id, sku, name, description, category, price, stock, weight_kg, version, created_at, updated_at")

(def sort-orders
  {"name" [[:name :asc] [:id :asc]]
   "price_asc" [[:price :asc] [:id :asc]]
   "price_desc" [[:price :desc] [:id :asc]]
   "newest" [[:created_at :desc] [:id :desc]]})

(defn- like-pattern [q]
  (str "%" (str/replace q #"[\\%_]" "\\\\$0") "%"))

(defn find-by-id [ds id]
  (jdbc/execute-one! ds
                     (sql/format {:select columns
                                  :from :products
                                  :where [:and [:= :id id] [:= :deleted_at nil]]})
                     db/opts))

(defn search [ds {:keys [q category in-stock? sort page page-size]}]
  (let [where (cond-> [:and [:= :deleted_at nil]]
                q (conj (let [p (like-pattern q)]
                          [:or [:ilike :name p] [:ilike :sku p] [:ilike :description p]]))
                category (conj [:= :category category])
                in-stock? (conj [:> :stock 0]))
        total (:count (jdbc/execute-one! ds
                                         (sql/format {:select [[:%count.* :count]]
                                                      :from :products
                                                      :where where})
                                         db/opts))
        items (jdbc/execute! ds
                             (sql/format {:select columns
                                          :from :products
                                          :where where
                                          :order-by (get sort-orders sort (get sort-orders "name"))
                                          :limit page-size
                                          :offset (* (dec page) page-size)})
                             db/opts)]
    {:items items :total total :page page :page-size page-size}))

(defn categories [ds]
  (->> (jdbc/execute! ds
                      ["SELECT DISTINCT category FROM products WHERE deleted_at IS NULL ORDER BY category"]
                      db/opts)
       (mapv :category)))

(defn- values [{:keys [sku name description category price stock weight-kg]}]
  [sku name description category price stock weight-kg])

(defn create! [ds product]
  (jdbc/execute-one! ds
                     (into [(str "INSERT INTO products (sku, name, description, category, price, stock, weight_kg)
                                  VALUES (?, ?, ?, ?, ?, ?, ?)
                                  ON CONFLICT (sku) DO UPDATE SET
                                    name = EXCLUDED.name,
                                    description = EXCLUDED.description,
                                    category = EXCLUDED.category,
                                    price = EXCLUDED.price,
                                    stock = EXCLUDED.stock,
                                    weight_kg = EXCLUDED.weight_kg,
                                    version = products.version + 1,
                                    created_at = now(),
                                    updated_at = now(),
                                    deleted_at = NULL
                                  WHERE products.deleted_at IS NOT NULL "
                                 returning)]
                           (values product))
                     db/opts))

(defn update! [ds id version product]
  (jdbc/execute-one! ds
                     (-> [(str "UPDATE products SET
                                  sku = ?, name = ?, description = ?, category = ?,
                                  price = ?, stock = ?, weight_kg = ?,
                                  version = version + 1, updated_at = now()
                                WHERE id = ? AND version = ? AND deleted_at IS NULL "
                               returning)]
                         (into (values product))
                         (conj id version))
                     db/opts))

(defn soft-delete! [ds id]
  (-> (jdbc/execute-one! ds
                         ["UPDATE products
                           SET deleted_at = now(), updated_at = now(), version = version + 1
                           WHERE id = ? AND deleted_at IS NULL"
                          id])
      :next.jdbc/update-count
      pos?))

(defn upsert! [tx product]
  (let [result (jdbc/execute-one! tx
                                  (into ["INSERT INTO products (sku, name, description, category, price, stock, weight_kg)
                                          VALUES (?, ?, ?, ?, ?, ?, ?)
                                          ON CONFLICT (sku) DO UPDATE SET
                                            name = EXCLUDED.name,
                                            description = EXCLUDED.description,
                                            category = EXCLUDED.category,
                                            price = EXCLUDED.price,
                                            stock = EXCLUDED.stock,
                                            weight_kg = EXCLUDED.weight_kg,
                                            version = products.version + 1,
                                            updated_at = now(),
                                            deleted_at = NULL
                                          WHERE (products.name, products.description, products.category,
                                                 products.price, products.stock, products.weight_kg,
                                                 products.deleted_at IS NULL)
                                                IS DISTINCT FROM
                                                (EXCLUDED.name, EXCLUDED.description, EXCLUDED.category,
                                                 EXCLUDED.price, EXCLUDED.stock, EXCLUDED.weight_kg, TRUE)
                                          RETURNING id, (xmax = 0) AS inserted"]
                                        (values product))
                                  db/opts)]
    (cond
      (nil? result) :unchanged
      (:inserted result) :created
      :else :updated)))
