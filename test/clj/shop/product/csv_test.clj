(ns shop.product.csv-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [shop.product.csv :as csv]))

(defn- plan-file [path]
  (with-open [r (io/reader path)]
    (let [{:keys [rows]} (csv/read-rows r {:max-rows 1000})]
      (assoc (csv/plan rows) :row-count (count rows)))))

(defn- plan-string [s]
  (csv/read-rows (java.io.StringReader. s) {:max-rows 1000}))

(deftest header-validation
  (is (= {:error "The file is empty"} (plan-string "")))
  (is (= "Missing required column(s): price, stock, weight_kg"
         (:error (plan-string "name,sku\nA,B"))))
  (testing "BOM, whitespace and casing in headers are tolerated"
    (is (= 1 (count (:rows (plan-string "﻿Name , SKU,Price,Stock,Weight_KG\nA,B,1,1,1"))))))
  (testing "row limit"
    (is (= "Too many rows, the limit is 1"
           (:error (csv/read-rows (java.io.StringReader. "name,sku,price,stock,weight_kg\na,b,1,1,1\nc,d,1,1,1")
                                  {:max-rows 1}))))))

(deftest sample-file
  (let [{:keys [accepted invalid superseded blank row-count]} (plan-file "data/sample-products.csv")
        by-sku (into {} (map (juxt (comp :sku :product) :product)) accepted)
        invalid-skus (set (map :sku invalid))]
    (is (= 97 row-count))
    (testing "blank rows are skipped"
      (is (= [62 63] blank)))
    (testing "rows with unrecoverable data are rejected"
      (is (= #{"YM-015" "DL-007" "HD-099" "WS-001" "GK-088"} invalid-skus)))
    (testing "safe normalizations"
      (is (= 29.99M (:price (by-sku "WM-042"))))
      (is (= "Uncategorized" (:category (by-sku "GC-025"))))
      (is (= "Comma, In Product Name" (:name (by-sku "CI-001"))))
      (is (= "Quote \"Inside\" Name" (:name (by-sku "QI-001")))))
    (testing "duplicate SKUs: last row wins"
      (is (= 94.99M (:price (by-sku "RS-001"))))
      (is (= 59.99M (:price (by-sku "BS-021"))))
      (is (= [{:row 2 :sku "RS-001" :superseded-by-row 36 :identical? false}
              {:row 11 :sku "BS-021" :superseded-by-row 56 :identical? false}
              {:row 56 :sku "BS-021" :superseded-by-row 89 :identical? false}]
             superseded)))
    (testing "every non blank row is accounted for"
      (is (= (- row-count (count blank))
             (+ (count accepted) (count invalid) (count superseded)))))))
