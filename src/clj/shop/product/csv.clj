(ns shop.product.csv
  (:require [clojure.data.csv :as csv]
            [clojure.string :as str]
            [shop.product.validation :as v]))

(def required-columns ["name" "sku" "price" "stock" "weight_kg"])

(defn- normalize-header [h]
  (-> h
      (str/replace #"^﻿" "")
      str/trim
      str/lower-case
      (str/replace #"\s+" "_")))

(defn read-rows [reader {:keys [max-rows]}]
  (let [[header & records] (csv/read-csv reader)
        columns (mapv normalize-header header)
        missing (remove (set columns) required-columns)
        records (take (inc max-rows) records)]
    (cond
      (empty? header)
      {:error "The file is empty"}

      (seq missing)
      {:error (str "Missing required column(s): " (str/join ", " missing))}

      (> (count records) max-rows)
      {:error (str "Too many rows, the limit is " max-rows)}

      :else
      {:rows (vec (map-indexed (fn [i record]
                                 {:row (+ i 2)
                                  :values (zipmap (map keyword columns) record)})
                               records))})))

(defn- blank-row? [values]
  (every? str/blank? (vals values)))

(defn- accept [acc row product]
  (let [sku (:sku product)
        previous (get-in acc [:by-sku sku])]
    (cond-> (assoc-in acc [:by-sku sku] {:row row :product product})
      previous (update :superseded conj {:row (:row previous)
                                         :sku sku
                                         :superseded-by-row row
                                         :identical? (= (:product previous) product)}))))

(defn plan [rows]
  (let [result (reduce
                (fn [acc {:keys [row values]}]
                  (if (blank-row? values)
                    (update acc :blank conj row)
                    (let [{:keys [product errors]} (v/validate values)]
                      (if errors
                        (update acc :invalid conj {:row row
                                                   :sku (v/clean-text (:sku values))
                                                   :name (v/clean-text (:name values))
                                                   :errors errors})
                        (accept acc row product)))))
                {:blank [] :invalid [] :superseded [] :by-sku {}}
                rows)]
    {:accepted (sort-by :row (vals (:by-sku result)))
     :invalid (:invalid result)
     :superseded (vec (sort-by :row (:superseded result)))
     :blank (:blank result)}))
