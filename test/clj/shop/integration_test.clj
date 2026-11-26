(ns shop.integration-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [jsonista.core :as json]
            [next.jdbc :as jdbc]
            [shop.config :as config]
            [shop.db :as db]
            [shop.http.app :as app]
            [shop.order.service :as orders]
            [shop.payment :as payment]
            [shop.product.repo :as repo]
            [shop.product.service :as products])
  (:import (java.io ByteArrayInputStream)
           (java.util.concurrent Executors TimeUnit)))

(def ^:dynamic *deps* nil)

(def enabled? (= "true" (System/getenv "INTEGRATION_TESTS")))

(defn- reset-db! [ds]
  (jdbc/execute! ds ["DROP SCHEMA public CASCADE"])
  (jdbc/execute! ds ["CREATE SCHEMA public"])
  (db/migrate! ds))

(defn- with-system [f]
  (if-not enabled?
    (println "Skipping integration tests, set INTEGRATION_TESTS=true with a database available")
    (with-open [ds (db/start-pool (:db (config/load-config)))]
      (db/await-ready! ds {:attempts 30 :delay-ms 1000})
      (binding [*deps* {:ds ds :payment (payment/fake-gateway) :config (config/load-config)}]
        (f)))))

(use-fixtures :once with-system)

(defn- fresh! [] (reset-db! (:ds *deps*)))

(defn- import-sample! [opts]
  (with-open [r (io/reader "data/sample-products.csv")]
    (products/import-csv! (:ds *deps*) r (merge {:max-rows 1000} opts))))

(defn- product! [overrides]
  (products/create! (:ds *deps*) (merge {:name "Widget" :sku (str "W-" (random-uuid))
                                         :category "Test" :price "10.00" :stock "5" :weight_kg "1"}
                                        overrides)))

(defn- order-body [product-id qty & {:as overrides}]
  (merge {:items [{:product_id product-id :quantity qty}]
          :customer {:name "Ada" :email "ada@example.com"}
          :payment {:card_number "4242424242424242" :expiry "12/40" :cvc "123"}}
         overrides))

(defn- error-type [f]
  (try (f) nil (catch clojure.lang.ExceptionInfo e (:type (ex-data e)))))

(defn- request [method uri body]
  (let [handler (app/app *deps*)
        response (handler (cond-> {:request-method method :uri uri :headers {"accept" "application/json"}}
                            body (-> (assoc :body (ByteArrayInputStream. (json/write-value-as-bytes body)))
                                     (assoc-in [:headers "content-type"] "application/json"))))]
    (update response :body #(when % (json/read-value (slurp %) json/keyword-keys-object-mapper)))))

(when enabled?
  (deftest csv-import
    (fresh!)
    (testing "dry run reports without writing"
      (let [report (import-sample! {:dry-run? true})]
        (is (= 87 (:created report)))
        (is (= 0 (:total (repo/search (:ds *deps*) {:page 1 :page-size 1}))))))
    (testing "first import creates every accepted row"
      (is (= {:created 87 :updated 0 :unchanged 0 :failed 5 :superseded 3 :blank 2}
             (select-keys (import-sample! {}) [:created :updated :unchanged :failed :superseded :blank]))))
    (testing "re-import is idempotent"
      (is (= {:created 0 :updated 0 :unchanged 87}
             (select-keys (import-sample! {}) [:created :updated :unchanged]))))
    (testing "hostile strings are stored verbatim and the table survives"
      (let [{:keys [items]} (repo/search (:ds *deps*) {:q "DROP TABLE" :page 1 :page-size 5})]
        (is (= ["Robert'); DROP TABLE products;--"] (map :name items)))))
    (testing "like wildcards in search are literal"
      (is (= 0 (:total (repo/search (:ds *deps*) {:q "_" :page 1 :page-size 5}))))
      (is (= 1 (:total (repo/search (:ds *deps*) {:q "100%" :page 1 :page-size 5})))))))

(when enabled?
  (deftest product-crud
    (fresh!)
    (let [p (product! {:sku "crud-1"})]
      (is (= "CRUD-1" (:sku p)))
      (is (= :conflict (error-type #(product! {:sku "CRUD-1"}))))
      (testing "optimistic locking"
        (let [updated (products/update! (:ds *deps*) (:id p) {:name "New" :sku "CRUD-1" :price "1" :stock "1"
                                                              :weight_kg "1" :version (:version p)})]
          (is (= "New" (:name updated)))
          (is (= :conflict (error-type #(products/update! (:ds *deps*) (:id p)
                                                          {:name "Stale" :sku "CRUD-1" :price "1" :stock "1"
                                                           :weight_kg "1" :version (:version p)}))))))
      (testing "soft delete hides the product and frees the sku"
        (products/delete! (:ds *deps*) (:id p))
        (is (= :not-found (error-type #(products/get-product (:ds *deps*) (:id p)))))
        (is (= "CRUD-1" (:sku (product! {:sku "CRUD-1"}))))))))

(when enabled?
  (deftest purchasing
    (fresh!)
    (testing "concurrent buyers never oversell"
      (let [p (product! {:stock "5"})
            deps *deps*
            pool (Executors/newFixedThreadPool 10)
            results (->> (range 20)
                         (mapv (fn [_] (.submit pool ^Callable #(error-type (fn [] (orders/place-order! deps nil (order-body (:id p) 1)))))))
                         (mapv deref))]
        (.shutdown pool)
        (.awaitTermination pool 10 TimeUnit/SECONDS)
        (is (= 5 (count (filter nil? results))))
        (is (every? #{:conflict} (remove nil? results)))
        (is (= 0 (:stock (products/get-product (:ds *deps*) (:id p)))))))
    (testing "idempotency key replays the same order once"
      (let [p (product! {:stock "5"})
            first-try (orders/place-order! *deps* "key-1" (order-body (:id p) 2))
            replay (orders/place-order! *deps* "key-1" (order-body (:id p) 2))]
        (is (false? (:replayed? first-try)))
        (is (true? (:replayed? replay)))
        (is (= (get-in first-try [:order :id]) (get-in replay [:order :id])))
        (is (= 3 (:stock (products/get-product (:ds *deps*) (:id p)))))
        (is (= :conflict (error-type #(orders/place-order! *deps* "key-1" (order-body (:id p) 1)))))))
    (testing "declined payment leaves stock untouched"
      (let [p (product! {:stock "5"})]
        (is (= :payment-declined
               (error-type #(orders/place-order! *deps* nil (order-body (:id p) 1 :payment {:card_number "4000000000000002"
                                                                                           :expiry "12/40" :cvc "123"})))))
        (is (= 5 (:stock (products/get-product (:ds *deps*) (:id p)))))))
    (testing "stale cart total is rejected"
      (let [p (product! {:price "10.00"})]
        (is (= :conflict (error-type #(orders/place-order! *deps* nil (order-body (:id p) 1 :expected_total "9.00")))))
        (is (= "10.00" (str (get-in (orders/place-order! *deps* nil (order-body (:id p) 1 :expected_total "10.00"))
                                    [:order :total]))))))))

(when enabled?
  (deftest http-api
    (fresh!)
    (let [created (request :post "/api/products" {:name "<script>alert('xss')</script>" :sku "XS-1"
                                                   :price "1.50" :stock 2 :weight_kg 0.1})]
      (is (= 201 (:status created)))
      (is (= "<script>alert('xss')</script>" (get-in created [:body :name])))
      (is (= "1.50" (get-in created [:body :price])))
      (is (= 422 (:status (request :post "/api/products" {:name "" :sku "X" :price "free" :stock 1 :weight_kg 1}))))
      (is (= 400 (:status (request :get "/api/products/abc" nil))))
      (is (= 404 (:status (request :get "/api/products/999999" nil))))
      (let [order (request :post "/api/orders" (order-body (get-in created [:body :id]) 1))]
        (is (= 201 (:status order)))
        (is (= "4242" (get-in order [:body :card_last4])))
        (is (= 200 (:status (request :get (str "/api/orders/" (get-in order [:body :id])) nil))))))))
