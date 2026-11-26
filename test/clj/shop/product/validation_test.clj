(ns shop.product.validation-test
  (:require [clojure.test :refer [deftest is testing]]
            [shop.product.validation :as v]))

(def valid-row
  {:name " Running Shoes " :sku "rs-001" :description "Light" :category "Footwear"
   :price "89.99" :stock "150" :weight_kg "0.35"})

(deftest normalizes-valid-row
  (is (= {:product {:name "Running Shoes" :sku "RS-001" :description "Light" :category "Footwear"
                    :price 89.99M :stock 150 :weight-kg 0.350M}}
         (v/validate valid-row))))

(deftest price-parsing
  (testing "currency symbol is stripped"
    (is (= 29.99M (get-in (v/validate (assoc valid-row :price "$29.99")) [:product :price]))))
  (testing "thousands separators are stripped"
    (is (= 1299.99M (get-in (v/validate (assoc valid-row :price "1,299.99")) [:product :price]))))
  (testing "ambiguous decimal comma is rejected"
    (is (contains? (:errors (v/validate (assoc valid-row :price "29,99"))) :price)))
  (testing "non numeric is rejected"
    (is (= "must be a number, got \"free\"" (get-in (v/validate (assoc valid-row :price "free")) [:errors :price]))))
  (testing "zero is allowed"
    (is (= 0.00M (get-in (v/validate (assoc valid-row :price "0.00")) [:product :price]))))
  (testing "more than two decimals is rejected"
    (is (contains? (:errors (v/validate (assoc valid-row :price "1.999"))) :price)))
  (testing "json numbers are accepted"
    (is (= 89.99M (get-in (v/validate (assoc valid-row :price 89.99)) [:product :price])))))

(deftest stock-and-weight
  (is (= "must not be negative" (get-in (v/validate (assoc valid-row :stock "-5")) [:errors :stock])))
  (is (contains? (:errors (v/validate (assoc valid-row :stock "1.5"))) :stock))
  (is (= "is required" (get-in (v/validate (assoc valid-row :weight_kg "")) [:errors :weight_kg])))
  (is (= 0M (.stripTrailingZeros ^BigDecimal (get-in (v/validate (assoc valid-row :weight_kg "0")) [:product :weight-kg])))))

(deftest names-and-categories
  (is (= "is required" (get-in (v/validate (assoc valid-row :name "")) [:errors :name])))
  (is (= "is required" (get-in (v/validate (assoc valid-row :name "     ")) [:errors :name])))
  (is (= v/default-category (get-in (v/validate (assoc valid-row :category "")) [:product :category])))
  (testing "markup and sql are stored verbatim as data"
    (is (= "<script>alert('xss')</script>"
           (get-in (v/validate (assoc valid-row :name "<script>alert('xss')</script>")) [:product :name])))
    (is (= "Robert'); DROP TABLE products;--"
           (get-in (v/validate (assoc valid-row :name "Robert'); DROP TABLE products;--")) [:product :name])))))

(deftest sku-rules
  (is (= "is required" (get-in (v/validate (assoc valid-row :sku " ")) [:errors :sku])))
  (is (contains? (:errors (v/validate (assoc valid-row :sku "AB CD"))) :sku)))
