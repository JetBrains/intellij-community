(ns andel.test.intervals-test
  (:require [clojure.test.check.generators :as g]
            [clojure.test.check.properties :as prop]
            [clojure.test.check.rose-tree :as rose]
            [clojure.set :as set]
            [clojure.test.check :as tc]
            [clojure.test :refer :all])
  (:import [andel.intervals Interval]
           [andel.intervals.impl IntervalsImpl Impl]))

(defn tree->intervals [^IntervalsImpl tree]
  (let [it (.queryForward tree 0 Impl/MAX_VALUE)]
    (loop [r []]
      (if (.next it)
        (recur (conj r {:id (.id it)
                        :from (.from it)
                        :greedy-left? (.greedyLeft it)
                        :greedy-right? (.greedyRight it)
                        :to (.to it)
                        :data (.data it)}))
        r))))

(defn ->interval [{:keys [id from to data greedy-left? greedy-right?]}]
  (Interval. id from to (boolean greedy-left?) (boolean greedy-right?) data))

(def empty-tree (Impl/emptyImpl 4 false))

(defn naive-type-in [intervals [offset length]]
  (if (< 0 length)
    (into []
          (map (fn [{:keys [from to greedy-left? greedy-right?] :as interval}]
                 (cond
                   (and greedy-left?
                        (= offset from))
                   (assoc interval :to (+ to length))

                   (and greedy-right?
                        (= offset to))
                   (assoc interval :to (+ to length))

                   (and (< from offset)
                        (< offset to))
                   (assoc interval :to (+ to length))

                   (<= offset from)
                   (assoc interval
                          :to (+ to length)
                          :from (+ from length))

                   :else
                   interval)))
          intervals)
    (let [length (- length)]
      (into []
            (comp (remove
                   (fn [{:keys [from to greedy-left? greedy-right?]}]
                     (and (< offset from) (< to (+ offset length)))))
                  (map (fn [interval]
                         (let [update-point (fn [point] (if (< offset point)
                                                         (max offset (- point length))
                                                         point))]
                           (-> interval
                               (update :from update-point)
                               (update :to update-point)))))
                  (remove (fn [marker]
                            (and (= (:from marker) (:to marker))
                                 (not (and (:greedy-left? marker)
                                           (:greedy-right? marker)))))))
            intervals))))

(defn intervals-bulk-gen
  ([] (intervals-bulk-gen 1))
  ([next-id & {:keys [allow-empty? greedy-left-override greedy-right-override]}]
   (g/bind
    (g/fmap (fn [size] (range next-id (+ next-id size))) (if allow-empty? g/pos-int g/s-pos-int))
    (fn [ids]
      (let [cnt (count ids)]
        (g/let [froms (g/vector (g/large-integer* {:min 0 :max 10000}) cnt)
                lens (g/vector (g/large-integer* {:min 0 :max 100}) cnt)
                g-l? (g/vector g/boolean cnt)
                g-r? (g/vector g/boolean cnt)]
          (mapv (fn [from len g-l? g-r? id]
                  {:id id
                   :from from
                   :to (+ from len)
                   :greedy-left? (if (some? greedy-left-override)
                                   greedy-left-override
                                   (or (= len 0) g-l?))
                   :greedy-right? (if (some? greedy-right-override)
                                    greedy-right-override
                                    (or (= len 0) g-r?))
                   :data :data})
                (sort froms) lens g-l? g-r? ids)))))))

(defn insert-step-gen [{:keys [ids next-id] :as state}]
  (g/fmap
   (fn [new-intervals]
     [(assoc state
             :ids (set/union ids (into #{} (map :id) new-intervals))
             :next-id (+ next-id (count new-intervals)))
      [:insert new-intervals]])
   (intervals-bulk-gen next-id)))

(defn delete-step-gen [{:keys [ids] :as state}]
  (g/fmap
   (fn [ids-to-delete]
     [(assoc state :ids (set/difference ids ids-to-delete))
      [:delete ids-to-delete]])
   (g/not-empty (g/set (g/elements ids)))))

(defn type-in-step-gen [state]
  (g/fmap
   (fn [typings] [state [:type-in typings]])
   (g/tuple (g/large-integer* {:min 0 :max 10000})
            (g/such-that (fn [i] (not= 0 i)) g/int))))

(defn recursive-intervals [s-gen]
  (g/bind s-gen
          (fn [{:keys [ids generated] :as state}]
            (g/sized
             (fn [size]
               (if (= 0 size)
                 (g/return state)
                 (let [next-gen (g/frequency (concat [[1 (insert-step-gen state)]]
                                                     (when (seq ids)
                                                       [[1 (delete-step-gen state)]
                                                        [3 (type-in-step-gen state)]])))]
                   (g/resize (dec size) (recursive-intervals next-gen)))))))))

(def tree-actions-generator
  (let [op-gen (fn [state]
                 (g/frequency (concat [[1 (insert-step-gen state)]]
                                      (when (seq (:ids state))

                                        [[2 (delete-step-gen state)]
                                         [4 (type-in-step-gen state)]]))))]
    (clojure.test.check.generators.Generator.
     (fn [rnd size]
       (loop [state {:ids #{} :next-id 0}
              r []
              size size]
         (if (= 0 size)
           (rose/shrink (fn [& roses] (into [] (map second) roses)) r)
           (let [next-rose (g/call-gen (op-gen state) rnd size)
                 [state']  (rose/root next-rose)]
             (recur state' (conj r next-rose) (dec size)))))))))

(defn naive-play-op [intervals-vec [op arg]]
  (case op
    :insert (sort-by :from (concat intervals-vec arg))
    :delete (into [] (remove (fn [i] (contains? arg (:id i)))) intervals-vec)
    :type-in (naive-type-in intervals-vec arg)))

(defn play-op [^IntervalsImpl tree [op arg]]
  (case op
    :insert (.addIntervals tree (into [] (map ->interval) arg))
    :delete (.removeByIds tree arg)
    :type-in (let [[from len] arg]
               (if (< 0 len)
                 (.expand tree from len)
                 (.collapse tree from (- len))))))

(defn naive-and-tree-are-same [naive ^IntervalsImpl tree]
  (let [actual (tree->intervals tree)]
    (and (every? (fn [{:keys [id] :as expected}]
                   (= (.findById tree id) (->interval expected))) naive)
         (= actual (sort-by :from actual)))))

(def intervals-prop
  (prop/for-all [ops tree-actions-generator]
                (let [naive (reduce naive-play-op [] ops)
                      tree  (reduce play-op empty-tree ops)]
                  (naive-and-tree-are-same naive tree))))



(defn intersects? [^long from1 ^long to1 ^long from2 ^long to2]
  (if (<= from1 from2)
    (< from2 to1)
    (< from1 to2)))

(defn play-query [model {:keys [from to]}]
  (vec (filter (fn [m] (intersects? (:from m) (:to m) from to)) model)))

(defn query-gen [max-val]
  (g/fmap (fn [[x y]]
            {:from (min x y)
             :to   (max x y)})
          (g/tuple (g/large-integer* {:min 0 :max max-val})
                   (g/large-integer* {:min 0 :max max-val}))))


(def bulk-and-queries-gen
  (g/bind (intervals-bulk-gen)
          (fn [bulk] (g/tuple (g/return bulk)
                             (g/vector (query-gen (->> bulk
                                                       (map :to)
                                                       (apply max 0))))))))

(defn intervals-test []
  (tc/quick-check 5000
                  intervals-prop
                  :max-size 100
                  :seed 1606834279089))
