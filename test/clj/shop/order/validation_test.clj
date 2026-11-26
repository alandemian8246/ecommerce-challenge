(ns shop.order.validation-test
  (:require [clojure.test :refer [deftest is testing]]
            [shop.order.validation :as v]
            [shop.payment :as payment])
  (:import (java.time ZonedDateTime ZoneOffset)))

(def now (ZonedDateTime/of 2026 11 26 12 0 0 0 ZoneOffset/UTC))

(def body
  {:items [{:product_id 1 :quantity 2}]
   :customer {:name "Ada" :email "Ada@Example.com"}
   :payment {:card_number "4242 4242 4242 4242" :expiry "12/27" :cvc "123"}
   :expected_total "10.00"})

(deftest valid-request
  (is (= {:request {:items {1 2}
                    :customer {:name "Ada" :email "ada@example.com"}
                    :card-number "4242424242424242"
                    :expected-total 10.00M}}
         (v/validate body now))))

(deftest items
  (testing "duplicate lines are merged"
    (is (= {1 5 2 1}
           (get-in (v/validate (assoc body :items [{:product_id 1 :quantity 2}
                                                   {:product_id 2 :quantity 1}
                                                   {:product_id 1 :quantity 3}])
                               now)
                   [:request :items]))))
  (is (= {"items" "must not be empty"} (:errors (v/validate (assoc body :items []) now))))
  (is (contains? (:errors (v/validate (assoc body :items [{:product_id 1 :quantity 0}]) now))
                 "items[0].quantity"))
  (is (contains? (:errors (v/validate (assoc body :items [{:product_id "x" :quantity 1}]) now))
                 "items[0].product_id"))
  (is (contains? (:errors (v/validate (assoc body :items [{:product_id 1 :quantity 60}
                                                          {:product_id 1 :quantity 60}])
                                      now))
                 "items")))

(deftest payment-details
  (is (contains? (:errors (v/validate (assoc-in body [:payment :card_number] "4242424242424241") now))
                 "payment.card_number"))
  (is (contains? (:errors (v/validate (assoc-in body [:payment :expiry] "10/26") now))
                 "payment.expiry"))
  (is (nil? (:errors (v/validate (assoc-in body [:payment :expiry] "11/26") now))))
  (is (contains? (:errors (v/validate (assoc-in body [:payment :cvc] "12") now))
                 "payment.cvc")))

(deftest luhn
  (is (payment/luhn-valid? "4242424242424242"))
  (is (payment/luhn-valid? "4000000000000002"))
  (is (not (payment/luhn-valid? "4242424242424241"))))

(deftest fake-gateway
  (let [gw (payment/fake-gateway)]
    (is (:approved? (payment/charge gw {:card-number "4242424242424242" :amount 1M})))
    (is (= "card-declined" (:code (payment/charge gw {:card-number "4000000000000002" :amount 1M}))))))
