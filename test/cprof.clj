(ns cprof
  (:import [org.replikativ.zstd ZstdJavaCompressor]))
(defn -main [blob-dir secs]
  (let [inputs (->> (file-seq (java.io.File. blob-dir)) (filter #(.endsWith (.getName ^java.io.File %) ".raw"))
                    (mapv #(java.nio.file.Files/readAllBytes (.toPath ^java.io.File %))))
        c (ZstdJavaCompressor.)
        outs (mapv #(byte-array (.maxCompressedLength c (alength ^bytes %))) inputs)
        end (+ (System/currentTimeMillis) (* 1000 (Long/parseLong secs)))]
    (loop [n 0] (if (< (System/currentTimeMillis) end)
                  (do (dorun (map (fn [^bytes b ^bytes o] (.compress c b 0 (alength b) o 0 (alength o))) inputs outs)) (recur (inc n)))
                  (println "passes" n)))
    (System/exit 0)))
