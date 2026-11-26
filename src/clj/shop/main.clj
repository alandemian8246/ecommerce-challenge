(ns shop.main
  (:gen-class)
  (:require [shop.config :as config]
            [shop.system :as system]))

(defn -main [& _]
  (let [sys (system/start (config/load-config))]
    (.addShutdownHook (Runtime/getRuntime) (Thread. ^Runnable #(system/stop sys)))))
