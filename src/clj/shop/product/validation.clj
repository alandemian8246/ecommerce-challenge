(ns shop.product.validation
  (:require [clojure.string :as str]))

(def limits
  {:name-max 200
   :description-max 2000
   :category-max 64
   :price-max 1000000M
   :stock-max 1000000
   :weight-max 10000M})

(def default-category "Uncategorized")

(def ^:private sku-pattern #"[A-Z0-9][A-Z0-9._-]{0,63}")
(def ^:private decimal-pattern #"\d+(\.\d+)?")
(def ^:private negative-decimal-pattern #"-\d+(\.\d+)?")
(def ^:private thousands-pattern #"\d{1,3}(,\d{3})+(\.\d+)?")

(defn clean-text [v]
  (when (some? v)
    (let [s (str/trim (str v))]
      (when-not (str/blank? s) s))))

(defn- strip-currency [s]
  (let [s (str/trim (str/replace-first s #"^\$" ""))]
    (if (re-matches thousands-pattern s)
      (str/replace s "," "")
      s)))

(defn parse-decimal [v]
  (cond
    (decimal? v) v
    (integer? v) (bigdec v)
    (float? v) (bigdec v)
    :else (when-let [s (clean-text v)]
            (let [s (strip-currency s)]
              (cond
                (re-matches decimal-pattern s) (bigdec s)
                (re-matches negative-decimal-pattern s) (bigdec s))))))

(defn parse-int [v]
  (cond
    (integer? v) (long v)
    (and (float? v) (== v (Math/rint v))) (long v)
    :else (when-let [s (clean-text v)]
            (when (re-matches #"-?\d{1,10}" s)
              (parse-long s)))))

(defn- check-text [errors k v {:keys [required? max]}]
  (cond
    (and required? (nil? v)) (assoc errors k "is required")
    (and v (> (count v) max)) (assoc errors k (str "must be at most " max " characters"))
    :else errors))

(defn- check-decimal [errors k raw parsed {:keys [max scale]}]
  (cond
    (nil? (clean-text raw)) (assoc errors k "is required")
    (nil? parsed) (assoc errors k (str "must be a number, got \"" (clean-text raw) "\""))
    (neg? parsed) (assoc errors k "must not be negative")
    (> (compare parsed max) 0) (assoc errors k (str "must be at most " max))
    (> (.scale ^BigDecimal (.stripTrailingZeros ^BigDecimal parsed)) scale)
    (assoc errors k (str "must have at most " scale " decimal places"))
    :else errors))

(defn- check-int [errors k raw parsed {:keys [max]}]
  (cond
    (nil? (clean-text raw)) (assoc errors k "is required")
    (nil? parsed) (assoc errors k (str "must be a whole number, got \"" (clean-text raw) "\""))
    (neg? parsed) (assoc errors k "must not be negative")
    (> parsed max) (assoc errors k (str "must be at most " max))
    :else errors))

(defn validate [raw]
  (let [name (clean-text (:name raw))
        sku (some-> (clean-text (:sku raw)) str/upper-case)
        description (or (clean-text (:description raw)) "")
        category (or (clean-text (:category raw)) default-category)
        price (parse-decimal (:price raw))
        stock (parse-int (:stock raw))
        weight (parse-decimal (:weight_kg raw))
        errors (-> {}
                   (check-text :name name {:required? true :max (:name-max limits)})
                   (check-text :description description {:max (:description-max limits)})
                   (check-text :category category {:max (:category-max limits)})
                   (cond-> (nil? sku) (assoc :sku "is required")
                           (and sku (not (re-matches sku-pattern sku)))
                           (assoc :sku "may only contain letters, digits, '.', '_' or '-' (max 64)"))
                   (check-decimal :price (:price raw) price {:max (:price-max limits) :scale 2})
                   (check-int :stock (:stock raw) stock {:max (:stock-max limits)})
                   (check-decimal :weight_kg (:weight_kg raw) weight {:max (:weight-max limits) :scale 3}))]
    (if (seq errors)
      {:errors errors}
      {:product {:name name
                 :sku sku
                 :description description
                 :category category
                 :price (.setScale ^BigDecimal price 2)
                 :stock stock
                 :weight-kg (.setScale ^BigDecimal weight 3)}})))
