(ns shop.http.routes
  (:require [clojure.java.io :as io]
            [reitit.ring.malli :as ring.malli]
            [shop.errors :as errors]
            [shop.http.representation :as rep]
            [shop.order.service :as orders]
            [shop.product.repo :as product-repo]
            [shop.product.service :as products]
            [shop.product.validation :as v]))

(def ^:private search-params
  [:map
   [:q {:optional true} string?]
   [:category {:optional true} string?]
   [:in_stock {:optional true} boolean?]
   [:sort {:optional true} (into [:enum] (keys product-repo/sort-orders))]
   [:page {:optional true} [:int {:min 1}]]
   [:page_size {:optional true} [:int {:min 1 :max 100}]]])

(defn- ok [body] {:status 200 :body body})

(defn- product-routes [{:keys [ds]}]
  [["/products"
    {:get {:parameters {:query search-params}
           :handler (fn [{{:keys [query]} :parameters}]
                      (let [result (products/search ds {:q (v/clean-text (:q query))
                                                        :category (v/clean-text (:category query))
                                                        :in-stock? (:in_stock query)
                                                        :sort (:sort query)
                                                        :page (or (:page query) 1)
                                                        :page-size (or (:page_size query) 20)})]
                        (ok {:items (mapv rep/product (:items result))
                             :total (:total result)
                             :page (:page result)
                             :page_size (:page-size result)})))}
     :post {:handler (fn [{:keys [body-params]}]
                       {:status 201
                        :body (rep/product (products/create! ds body-params))})}}]
   ["/products/:id"
    {:parameters {:path [:map [:id pos-int?]]}
     :get {:handler (fn [{{{:keys [id]} :path} :parameters}]
                      (ok (rep/product (products/get-product ds id))))}
     :put {:handler (fn [{{{:keys [id]} :path} :parameters body :body-params}]
                      (ok (rep/product (products/update! ds id body))))}
     :delete {:handler (fn [{{{:keys [id]} :path} :parameters}]
                         (products/delete! ds id)
                         {:status 204})}}]
   ["/categories"
    {:get {:handler (fn [_] (ok (products/categories ds)))}}]])

(defn- import-routes [{:keys [ds config]}]
  [["/imports"
    {:post {:parameters {:multipart [:map [:file ring.malli/temp-file-part]]
                         :query [:map [:dry_run {:optional true} boolean?]]}
            :handler (fn [{{{:keys [file]} :multipart {:keys [dry_run]} :query} :parameters}]
                       (let [{:keys [tempfile size]} file
                             {:keys [max-bytes max-rows]} (:import config)]
                         (try
                           (when (> size max-bytes)
                             (errors/too-large! (str "The file is larger than " max-bytes " bytes")))
                           (with-open [reader (io/reader tempfile :encoding "UTF-8")]
                             (ok (rep/import-report
                                  (products/import-csv! ds reader {:dry-run? dry_run
                                                                   :max-rows max-rows}))))
                           (finally
                             (io/delete-file tempfile true)))))}}]])

(defn- order-routes [deps]
  (let [ds (:ds deps)]
    [["/orders"
      {:get {:parameters {:query [:map [:limit {:optional true} [:int {:min 1 :max 100}]]]}
             :handler (fn [{{:keys [query]} :parameters}]
                        (ok (mapv rep/order (orders/recent-orders ds (or (:limit query) 20)))))}
       :post {:handler (fn [{:keys [body-params headers]}]
                         (let [{:keys [order replayed?]} (orders/place-order!
                                                          deps
                                                          (v/clean-text (get headers "idempotency-key"))
                                                          body-params)]
                           {:status (if replayed? 200 201)
                            :headers {"Idempotent-Replayed" (str replayed?)}
                            :body (rep/order order)}))}}]
     ["/orders/:id"
      {:parameters {:path [:map [:id uuid?]]}
       :get {:handler (fn [{{{:keys [id]} :path} :parameters}]
                        (ok (rep/order (orders/get-order ds id))))}}]]))

(defn api-routes [deps]
  ["/api"
   (product-routes deps)
   (import-routes deps)
   (order-routes deps)])
