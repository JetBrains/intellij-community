(ns andel.test.cursor-test
  (:require [clojure.test.check.generators :as g]
            [clojure.test.check.properties :as prop]
            [clojure.test.check :as tc]
            [clojure.test :refer :all])
  (:import [andel.text CodepointCursor Text]))

(def single-operation-gen
  (g/one-of [(g/return :next)
             (g/return :prev)]))

(def multiple-operations-gen
  (g/not-empty (g/vector single-operation-gen)))

(def text-gen
  (g/fmap #(Text/makeTextPrecise %)
          (g/not-empty g/string-ascii)))

(def text-offset-pair-gen
  (g/bind text-gen
          (fn [t]
            (let [t-l (.charsCount t)]
              (g/fmap (fn [o] [t o])
                      (g/large-integer* {:min 0
                                         :max (max 0 (dec t-l))}))))))

(defn play-naive [[t offset] op]
  (let [text-length (.charsCount t)]
    (case op
      :next (if (< (inc offset) text-length)
              (let [c (-> (.zipper t)
                          (.scanToCharOffset (inc offset))
                          (.text 1)
                          (.codePointAt 0))]
                [c [t (inc offset)]])
              [nil [t offset]])
      :prev (if (<= 0 (dec offset))
              (let [c (-> (.zipper t)
                          (.scanToCharOffset (dec offset))
                          (.text 1)
                          (.codePointAt 0))]
                [c [t (dec offset)]])
              [nil [t offset]]))))

(defn play-cursor [cursor op]
  (case op
    :next (if-let [next-cursor (.goNext cursor)]
            [(.codepoint next-cursor) next-cursor]
            [nil cursor])
    :prev (if-let [prev-cursor (.goPrev cursor)]
            [(.codepoint prev-cursor) prev-cursor]
            [nil cursor])))

(def cursor-prop
  (prop/for-all
   [[t o] text-offset-pair-gen
    ops multiple-operations-gen]
   (let [cursor (CodepointCursor/atCharOffset t o)
         t-cursor (.copy cursor)
         [_ _ _ result] (reduce
                       (fn [[naive cursor t-cursor acc] op]
                         (let [[cn naive'] (play-naive naive op)
                               [cc cursor'] (play-cursor cursor op)
                               [ct t-cursor'] (play-cursor t-cursor op)]
                           [naive'
                            cursor'
                            t-cursor'
                            (and acc (= cc cn ct))]))
                       [[t o]
                        cursor
                        t-cursor
                        true]
                       ops)]
     result)))



(defn cursor-test []
  (tc/quick-check 10000 cursor-prop))
