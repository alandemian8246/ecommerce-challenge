(ns shop.db
  (:require [clojure.tools.logging :as log]
            [migratus.core :as migratus]
            [next.jdbc :as jdbc]
            [next.jdbc.connection :as connection]
            [next.jdbc.result-set :as rs])
  (:import (com.zaxxer.hikari HikariDataSource)
           (java.sql SQLException Timestamp)))

(def opts {:builder-fn rs/as-unqualified-kebab-maps})

(defn start-pool [db-spec]
  (connection/->pool HikariDataSource db-spec))

(defn await-ready! [ds {:keys [attempts delay-ms]}]
  (loop [n 1]
    (let [ok? (try
                (jdbc/execute-one! ds ["SELECT 1"])
                true
                (catch Exception e
                  (when (>= n attempts) (throw e))
                  (log/warnf "Database not ready (attempt %d/%d): %s" n attempts (ex-message e))
                  false))]
      (when-not ok?
        (Thread/sleep (long delay-ms))
        (recur (inc n))))))

(defn migrate! [ds]
  (migratus/migrate {:store :database
                     :migration-dir "migrations"
                     :db {:datasource ds}}))

(defn unique-violation? [e]
  (loop [e e]
    (cond
      (nil? e) false
      (and (instance? SQLException e) (= "23505" (.getSQLState ^SQLException e))) true
      :else (recur (ex-cause e)))))

(defn ->iso [ts]
  (when ts
    (str (if (instance? Timestamp ts) (.toInstant ^Timestamp ts) ts))))
