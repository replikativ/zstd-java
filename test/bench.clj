(ns bench
  "Throughput of this port against aircompressor's Unsafe original (same
   algorithm: isolates the VarHandle cost) and zstd-jni level 3 (the C library).
   Interleaved passes after a long warm-up, so JIT state and machine drift hit
   all three alike."
  (:import [com.github.luben.zstd Zstd]
           [org.replikativ.zstd ZstdJavaCompressor ZstdJavaDecompressor]
           [java.util Arrays]))

(def ours-c (ZstdJavaCompressor.)) (def ours-d (ZstdJavaDecompressor.))
(def air-c (io.airlift.compress.v3.zstd.ZstdJavaCompressor.)) (def air-d (io.airlift.compress.v3.zstd.ZstdJavaDecompressor.))

(defn codecs []
  {"port (VarHandle)" {:c (fn [^bytes b ^bytes out] (.compress ^ZstdJavaCompressor ours-c b 0 (alength b) out 0 (alength out)))
                       :d (fn [^bytes c ^bytes out] (.decompress ^ZstdJavaDecompressor ours-d c 0 (alength c) out 0 (alength out)))}
   "aircompressor (Unsafe)" {:c (fn [^bytes b ^bytes out] (.compress ^io.airlift.compress.v3.zstd.ZstdJavaCompressor air-c b 0 (alength b) out 0 (alength out)))
                             :d (fn [^bytes c ^bytes out] (.decompress ^io.airlift.compress.v3.zstd.ZstdJavaDecompressor air-d c 0 (alength c) out 0 (alength out)))}
   "zstd-jni level 3" {:c (fn [^bytes b ^bytes out] (int (Zstd/compressByteArray out 0 (alength out) b 0 (alength b) 3)))
                       :d (fn [^bytes c ^bytes out] (int (Zstd/decompressByteArray out 0 (alength out) c 0 (alength c))))}})

(defn files [dir pred]
  (->> (file-seq (java.io.File. dir)) (filter #(.isFile ^java.io.File %)) (filter #(pred (.getName ^java.io.File %)))
       (map (fn [^java.io.File f] (java.nio.file.Files/readAllBytes (.toPath f)))) vec))

(defn run-set [label inputs]
  (let [cs (codecs)
        total (reduce + (map alength inputs))
        outs (mapv #(byte-array (+ 1024 (* 2 (alength ^bytes %)))) inputs)
        ;; each codec decompresses frames it produced; sizes are recorded too
        frames (into {} (for [[nm {:keys [c]}] cs]
                          [nm (mapv (fn [b o] (Arrays/copyOf ^bytes o (int (c b o)))) inputs outs)]))
        dst (mapv #(byte-array (alength ^bytes %)) inputs)
        pass (fn [f xs ys] (let [t (System/nanoTime)] (dorun (map f xs ys)) (- (System/nanoTime) t)))
        acc (atom {})]
    (dotimes [_ 5] (doseq [[nm {:keys [c d]}] cs] (pass c inputs outs) (pass d (frames nm) dst)))
    (dotimes [_ 10]
      (doseq [[nm {:keys [c d]}] (shuffle (seq cs))]
        (swap! acc update-in [nm :c] (fnil + 0) (pass c inputs outs))
        (swap! acc update-in [nm :d] (fnil + 0) (pass d (frames nm) dst))))
    (println (format "== %s: %d inputs, %.1f MB" label (count inputs) (/ total 1e6)))
    (doseq [nm (keys cs)
            :let [{:keys [c d]} (@acc nm) mb (/ (* 10.0 total) 1e6)
                  sz (reduce + (map alength (frames nm)))]]
      (println (format "   %-24s compress %7.1f MB/s   decompress %7.1f MB/s   ratio %.2f"
                       nm (/ mb (/ c 1e9)) (/ mb (/ d 1e9)) (/ (double total) sz))))))

(defn -main [blob-dir corpus-dir]
  (run-set "datahike index nodes" (files blob-dir #(.endsWith ^String % ".raw")))
  (run-set "canterbury+calgary corpus" (files corpus-dir (constantly true)))
  (System/exit 0))
