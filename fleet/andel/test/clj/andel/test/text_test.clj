(ns andel.test.text-test
  (:require [clojure.spec.alpha :as s]
            [clojure.test.check.generators :as g]
            [clojure.test.check.properties :as prop]
            [clojure.test.check :as tc])
  (:import [andel.text Text TextViewExtKt]
           [andel.operation Operation Op Op$Retain Op$Replace]))

(defn codepoints-count [^String arg]
  (.codePointCount arg 0 (.length arg)))

(defn ops->operation [ops]
  (Operation. (mapv (fn [[code x]]
                      (case code
                        :retain (Op$Retain. x)
                        :insert (Op$Replace. "" x)
                        :delete (Op$Replace. (if (string? x) x (repeat x " ")) ""))) ops)))

(defn play [^Text t ops]
  (let [mut (.mutableView t)]
    (.edit mut (ops->operation ops))
    (.text mut)))

(defn op-frames-gen [size]
  (g/not-empty
   (g/vector
    (g/one-of [(g/tuple
                (g/return :retain) g/s-pos-int)
               (g/tuple
                (g/return :insert) g/string-alphanumeric)
               (g/tuple
                (g/return :delete) g/s-pos-int)])
    1 size)))

(defn random-ops [text frames]
  (loop [text text
         result []
         [[code arg :as op] & rest-ops] frames]
    (if (nil? op)
      (conj result [:retain (count text)])
      (let [arg (if (#{:retain :delete} code) (min arg (count text)) arg)]
        (case code
          :retain (if (empty? text)
                    result
                    (recur (subs text arg)
                      (conj result [:retain arg])
                      rest-ops))
          :insert (recur text
                    (conj result [:insert arg])
                    rest-ops)
          :delete (if (empty? text)
                    result
                    (recur (subs text arg)
                      (conj result [:delete (subs text 0 arg)])
                      rest-ops)))))))

(defn play-naive [text operation]
  (let [[idx text]
        (reduce (fn [[idx text] [code arg]]
                  (case code
                    :retain [(+ idx arg) text]
                    :delete [idx (str (subs text 0 idx) (subs text (+ idx (count arg))))]
                    :insert [(+ idx (count arg)) (str (subs text 0 idx)
                                                      arg
                                                      (subs text idx))]))
                [0 text] operation)]
    (assert (= idx (count text)))
    text))

(def operations-gen
  (g/fmap
   (fn [[text frames]]
     [text (random-ops text frames)])
   (g/tuple g/string-alphanumeric (op-frames-gen 50))))

(defn operations-seq-gen [size]
  (g/fmap
   (fn [[starting-text operations]]
     [starting-text
      (second
       (reduce
        (fn [[text r] frames]
          (let [ops (random-ops text frames)]
            [(play-naive text ops)
             (conj r ops)]))
        [starting-text []]
        operations))])
   (g/tuple g/string-alphanumeric (g/vector (op-frames-gen size) 1 size))))

(defn make-text [text]
  (andel.text.Text/fromString text))

(defn as-string [^Text text]
  (let [len (.getCharCount text)]
    (.string (.view text) 0 len)))

(defn play-test [make-text]
  (prop/for-all [[text operation] (g/no-shrink operations-gen)]
                (= (as-string (play (make-text text) operation))
                   (play-naive text operation))))

(defn substring-prop []
  (prop/for-all [[s from to] (g/fmap (fn [[s i j]]
                                       (let [len (count s)
                                             from (min i j (count s))
                                             to (min (count s) (max i j))]
                                         [s from to]))
                                     (g/tuple g/string-alphanumeric g/s-pos-int g/s-pos-int))]
                (let [^Text text (make-text s)]
                  (= (subs s from to)
                     (.string (.view text) from to)))))

(defn play-many-test [make-text]
  (prop/for-all [[text operations] (g/no-shrink (operations-seq-gen 10))]
                (let [t' (reduce play (make-text text) operations)
                      s' (reduce play-naive text operations)]
                  (= (as-string t') s'))))

(defn tree-is-persistent-prop [make-text]
  (prop/for-all [[text operations] (g/no-shrink (operations-seq-gen 10))]
                (let [ts (reduce (fn [[tree :as trees] operation]
                                   (cons (play tree operation) trees))
                                 (list (make-text text))
                                 operations)
                      naive-texts (reduce (fn [[text :as texts] operation]
                                            (cons (play-naive text operation) texts))
                                          (list text)
                                          operations)]
                  (= (map as-string ts) naive-texts))))

(defn test-substring []
  (tc/quick-check 100000 (substring-prop)))

(defn test-play []
  (tc/quick-check 30000 (play-test make-text)))

(defn test-play-many []
  (tc/quick-check 10000 (play-many-test make-text)))

(defn test-tree-is-persistent-using-persistent-play []
  (tc/quick-check 10000 (tree-is-persistent-prop make-text)))

