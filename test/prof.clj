(ns prof
  (:import [com.github.luben.zstd Zstd] [org.replikativ.zstd ZstdJavaDecompressor] [java.util Arrays]))
(defn -main [blob-dir which secs]
  (let [inputs (->> (file-seq (java.io.File. blob-dir)) (filter #(.endsWith (.getName ^java.io.File %) ".raw"))
                    (mapv #(java.nio.file.Files/readAllBytes (.toPath ^java.io.File %))))
        frames (mapv #(Zstd/compress ^bytes % 3) inputs)
        dst (mapv #(byte-array (alength ^bytes %)) inputs)
        ours (ZstdJavaDecompressor.) air (io.airlift.compress.v3.zstd.ZstdJavaDecompressor.)
        f (if (= which "port")
            (fn [^bytes c ^bytes o] (.decompress ours c 0 (alength c) o 0 (alength o)))
            (fn [^bytes c ^bytes o] (.decompress air c 0 (alength c) o 0 (alength o))))
        end (+ (System/currentTimeMillis) (* 1000 (Long/parseLong secs)))]
    (loop [n 0] (if (< (System/currentTimeMillis) end) (do (dorun (map f frames dst)) (recur (inc n))) (println which "passes" n)))
    (System/exit 0)))
