(ns smoke
  "Java 17: round trips against zstd-jni, blocks and streams, on generated data.
   The full suite (test/compat.clj) needs aircompressor, which needs Java 22+."
  (:import [com.github.luben.zstd Zstd ZstdInputStream ZstdOutputStream]
           [org.replikativ.zstd ZstdJavaCompressor ZstdJavaDecompressor ZstdJavaInputStream ZstdJavaOutputStream]
           [java.io ByteArrayInputStream ByteArrayOutputStream]
           [java.util Arrays Random]))

(defn inputs []
  (let [r (Random. 3)
        words ["datom" "entity" "attribute" "value" "tx" "retract" "assert" "index" "eavt" "aevt"]
        text (fn [n] (let [sb (StringBuilder.)]
                       (while (< (.length sb) n)
                         (.append sb (words (.nextInt r (count words)))) (.append sb (if (zero? (.nextInt r 9)) "\n" " ")))
                       (.getBytes (subs (str sb) 0 n) "UTF-8")))
        rnd (fn [n] (let [b (byte-array n)] (.nextBytes r b) b))]
    (concat (for [n (range 0 300)] (rnd n))
            (for [n [1000 6000 70000 131073 1000000]] (text n))
            [(byte-array 1000000) (rnd 300000)])))

(defn -main [& _]
  (let [c (ZstdJavaCompressor.) d (ZstdJavaDecompressor.)
        bad (atom 0)
        check (fn [ok?] (when-not ok? (swap! bad inc)))]
    (doseq [^bytes b (inputs)
            :let [n (alength b)
                  out (byte-array (.maxCompressedLength c n))
                  m (.compress c b 0 n out 0 (alength out))
                  frame (Arrays/copyOf out m)]]
      (check (Arrays/equals b (Zstd/decompress frame n)))
      (check (Arrays/equals b (let [o (byte-array n)] (.decompress d frame 0 m o 0 n) o)))
      (check (Arrays/equals b (let [o (byte-array n) f (Zstd/compress b 3)] (.decompress d f 0 (alength f) o 0 n) o)))
      (check (Arrays/equals b (let [bo (ByteArrayOutputStream.)]
                                (with-open [o (ZstdJavaOutputStream. bo)] (.write o b))
                                (with-open [i (ZstdInputStream. (ByteArrayInputStream. (.toByteArray bo)))] (.readAllBytes i)))))
      (check (Arrays/equals b (let [bo (ByteArrayOutputStream.)]
                                (with-open [o (ZstdOutputStream. bo (int 3))]
                                  (loop [i 0] (when (< i n) (let [k (min 100 (- n i))] (.write o b i k) (.flush o) (recur (+ i k))))))
                                (with-open [i (ZstdJavaInputStream. (ByteArrayInputStream. (.toByteArray bo)))] (.readAllBytes i))))))
    (println "java" (System/getProperty "java.version") "smoke failures:" @bad)
    (System/exit (if (zero? @bad) 0 1))))
