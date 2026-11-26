(ns shop.errors)

(defn- fail! [type message details]
  (throw (ex-info message (cond-> {:type type} details (assoc :details details)))))

(defn validation! [message details] (fail! :validation message details))

(defn not-found! [message] (fail! :not-found message nil))

(defn conflict!
  ([message] (fail! :conflict message nil))
  ([message details] (fail! :conflict message details)))

(defn payment-declined! [message details] (fail! :payment-declined message details))

(defn too-large! [message] (fail! :payload-too-large message nil))
