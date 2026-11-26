(ns shop.ui.api)

(defn- query-string [params]
  (let [usp (js/URLSearchParams.)]
    (doseq [[k v] params
            :when (and (some? v) (not= "" v) (not= false v))]
      (.append usp (name k) (str v)))
    (let [s (.toString usp)]
      (if (seq s) (str "?" s) ""))))

(defn- parse-body [text]
  (when (seq text)
    (try
      (js->clj (js/JSON.parse text) :keywordize-keys true)
      (catch :default _ {:error text}))))

(defn request
  ([method path] (request method path {}))
  ([method path {:keys [json form-data params headers]}]
   (let [opts (cond-> {:method method
                       :headers (merge {"Accept" "application/json"} headers)}
                json (-> (assoc :body (js/JSON.stringify (clj->js json)))
                         (assoc-in [:headers "Content-Type"] "application/json"))
                form-data (assoc :body form-data))]
     (-> (js/fetch (str path (query-string params)) (clj->js opts))
         (.then (fn [resp]
                  (.then (.text resp)
                         (fn [text]
                           {:ok? (.-ok resp)
                            :status (.-status resp)
                            :body (parse-body text)}))))
         (.catch (fn [_]
                   {:ok? false
                    :status 0
                    :body {:error "Could not reach the server"}}))))))
