(ns shop.http.app
  (:require [clojure.tools.logging :as log]
            [muuntaja.core :as m]
            [reitit.coercion.malli :as coercion.malli]
            [reitit.ring :as ring]
            [reitit.ring.coercion :as coercion]
            [reitit.ring.middleware.exception :as exception]
            [reitit.ring.middleware.multipart :as multipart]
            [reitit.ring.middleware.muuntaja :as muuntaja]
            [reitit.ring.middleware.parameters :as parameters]
            [shop.http.routes :as routes]))

(defn- error-body [message details]
  (cond-> {:error message}
    details (assoc :details details)))

(defn- respond-with [status]
  (fn [e _]
    {:status status
     :body (error-body (ex-message e) (:details (ex-data e)))}))

(defn- coercion-error [e _]
  {:status 400
   :body (error-body "Invalid request parameters"
                     (-> e ex-data :errors (->> (mapv #(select-keys % [:path :in :value])))))})

(def ^:private exception-middleware
  (exception/create-exception-middleware
   (merge exception/default-handlers
          {:validation (respond-with 422)
           :not-found (respond-with 404)
           :conflict (respond-with 409)
           :payment-declined (respond-with 402)
           :payload-too-large (respond-with 413)
           :reitit.coercion/request-coercion coercion-error
           :muuntaja/decode (fn [_ _] {:status 400 :body (error-body "Malformed request body" nil)})
           ::exception/default (fn [e request]
                                 (log/error e "Unhandled error" (:request-method request) (:uri request))
                                 {:status 500 :body (error-body "Internal server error" nil)})})))

(def ^:private security-headers
  {"X-Content-Type-Options" "nosniff"
   "X-Frame-Options" "DENY"
   "Referrer-Policy" "no-referrer"
   "Content-Security-Policy" "default-src 'self'; img-src 'self' data:; style-src 'self'; script-src 'self'; frame-ancestors 'none'"})

(defn- wrap-security-headers [handler]
  (fn [request]
    (some-> (handler request)
            (update :headers #(merge security-headers %)))))

(defn app [deps]
  (wrap-security-headers
   (ring/ring-handler
    (ring/router
     [["/health" {:get {:handler (fn [_] {:status 200 :body {:status "ok"}})}}]
      (routes/api-routes deps)]
     {:data {:coercion coercion.malli/coercion
             :muuntaja m/instance
             :middleware [parameters/parameters-middleware
                          muuntaja/format-negotiate-middleware
                          muuntaja/format-response-middleware
                          exception-middleware
                          muuntaja/format-request-middleware
                          coercion/coerce-response-middleware
                          coercion/coerce-request-middleware
                          multipart/multipart-middleware]}})
    (ring/routes
     (ring/create-resource-handler {:path "/" :root "public"})
     (ring/create-default-handler
      {:not-found (constantly {:status 404 :body "Not found"})})))))
