(ns shop.payment)

(defprotocol PaymentGateway
  (charge [gateway request]))

(def test-cards
  {"4242424242424242" :approved
   "4000000000000002" :card-declined
   "4000000000009995" :insufficient-funds})

(def ^:private decline-messages
  {:card-declined "The card was declined"
   :insufficient-funds "The card has insufficient funds"})

(defn luhn-valid? [digits]
  (let [sum (->> (reverse digits)
                 (map #(Character/digit ^char % 10))
                 (map-indexed (fn [i d]
                                (if (odd? i)
                                  (let [x (* 2 d)] (if (> x 9) (- x 9) x))
                                  d)))
                 (reduce +))]
    (zero? (mod sum 10))))

(defrecord FakePaymentGateway []
  PaymentGateway
  (charge [_ {:keys [card-number]}]
    (let [outcome (get test-cards card-number :approved)]
      (if (= :approved outcome)
        {:approved? true
         :reference (str "fake_" (random-uuid))}
        {:approved? false
         :code (name outcome)
         :message (decline-messages outcome)}))))

(defn fake-gateway []
  (->FakePaymentGateway))
