(ns shop.order.validation
  (:require [clojure.string :as str]
            [shop.payment :as payment]
            [shop.product.validation :as pv])
  (:import (java.time YearMonth)))

(def max-lines 50)
(def max-quantity 100)

(def ^:private email-pattern #"[^@\s]+@[^@\s]+\.[^@\s]+")

(defn- validate-items [items]
  (cond
    (not (sequential? items)) [nil {"items" "must be a list"}]
    (empty? items) [nil {"items" "must not be empty"}]
    (> (count items) max-lines) [nil {"items" (str "must contain at most " max-lines " lines")}]
    :else
    (let [checked (map-indexed
                   (fn [i item]
                     (let [id (pv/parse-int (:product_id item))
                           qty (pv/parse-int (:quantity item))]
                       (cond-> {:product-id id :quantity qty}
                         (not (and id (pos? id)))
                         (assoc :error [(str "items[" i "].product_id") "must be a positive integer"])
                         (not (and qty (<= 1 qty max-quantity)))
                         (assoc :error [(str "items[" i "].quantity")
                                        (str "must be between 1 and " max-quantity)]))))
                   items)
          errors (into {} (keep :error checked))
          merged (reduce (fn [acc {:keys [product-id quantity]}]
                           (update acc product-id (fnil + 0) quantity))
                         (sorted-map)
                         checked)]
      (cond
        (seq errors) [nil errors]
        (some #(> % max-quantity) (vals merged))
        [nil {"items" (str "total quantity per product must be at most " max-quantity)}]
        :else [merged nil]))))

(defn- parse-expiry [s now]
  (when-let [[_ mm yy] (some->> s pv/clean-text (re-matches #"(\d{2})\s*/\s*(\d{2}|\d{4})"))]
    (let [month (parse-long mm)
          year (parse-long yy)
          year (if (< year 100) (+ 2000 year) year)]
      (when (<= 1 month 12)
        (let [expiry (YearMonth/of (int year) (int month))]
          (when-not (.isBefore expiry (YearMonth/from now))
            expiry))))))

(defn validate [body now]
  (let [[items item-errors] (validate-items (:items body))
        name (pv/clean-text (get-in body [:customer :name]))
        email (some-> (pv/clean-text (get-in body [:customer :email])) str/lower-case)
        card (some-> (get-in body [:payment :card_number]) str (str/replace #"[\s-]" ""))
        expiry (parse-expiry (get-in body [:payment :expiry]) now)
        cvc (pv/clean-text (get-in body [:payment :cvc]))
        expected-raw (:expected_total body)
        expected (when (some? expected-raw) (pv/parse-decimal expected-raw))
        errors (cond-> (or item-errors {})
                 (nil? name) (assoc "customer.name" "is required")
                 (and name (> (count name) 100)) (assoc "customer.name" "must be at most 100 characters")
                 (not (and email (<= (count email) 254) (re-matches email-pattern email)))
                 (assoc "customer.email" "must be a valid email address")
                 (not (and card (re-matches #"\d{12,19}" card) (payment/luhn-valid? card)))
                 (assoc "payment.card_number" "must be a valid card number")
                 (nil? expiry) (assoc "payment.expiry" "must be a future date in MM/YY format")
                 (not (and cvc (re-matches #"\d{3,4}" cvc))) (assoc "payment.cvc" "must be 3 or 4 digits")
                 (and (some? expected-raw) (nil? expected)) (assoc "expected_total" "must be a number"))]
    (if (seq errors)
      {:errors errors}
      {:request {:items items
                 :customer {:name name :email email}
                 :card-number card
                 :expected-total expected}})))
