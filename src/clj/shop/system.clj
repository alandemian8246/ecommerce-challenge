(ns shop.system
  (:require [clojure.tools.logging :as log]
            [ring.adapter.jetty :as jetty]
            [shop.db :as db]
            [shop.http.app :as app]
            [shop.payment :as payment])
  (:import (java.io Closeable)
           (org.eclipse.jetty.server Server)))

(defn start [config]
  (let [ds (db/start-pool (:db config))]
    (try
      (db/await-ready! ds (:db-startup config))
      (db/migrate! ds)
      (let [deps {:ds ds :payment (payment/fake-gateway) :config config}
            server (jetty/run-jetty (app/app deps) {:port (get-in config [:http :port]) :join? false})]
        (log/infof "Listening on port %d" (get-in config [:http :port]))
        {:ds ds :server server})
      (catch Throwable t
        (.close ^Closeable ds)
        (throw t)))))

(defn stop [{:keys [ds server]}]
  (when server (.stop ^Server server))
  (when ds (.close ^Closeable ds)))
