(ns shop.config)

(defn- env
  ([k] (System/getenv k))
  ([k default] (or (System/getenv k) default)))

(defn load-config []
  {:http {:port (parse-long (env "PORT" "3000"))}
   :db {:dbtype "postgresql"
        :host (env "DB_HOST" "localhost")
        :port (parse-long (env "DB_PORT" "5432"))
        :dbname (env "DB_NAME" "shop")
        :username (env "DB_USER" "shop")
        :password (env "DB_PASSWORD" "shop")
        :maximumPoolSize (parse-long (env "DB_POOL_SIZE" "10"))}
   :db-startup {:attempts 30 :delay-ms 1000}
   :import {:max-bytes (parse-long (env "IMPORT_MAX_BYTES" "5242880"))
            :max-rows (parse-long (env "IMPORT_MAX_ROWS" "50000"))}})
