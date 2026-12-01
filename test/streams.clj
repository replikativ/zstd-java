(ns streams
  "What konserve's compressor pays per blob: a fresh stream per blob (what it
   does today) against one-shot block calls and a reused context."
  (:import [com.github.luben.zstd Zstd ZstdCompressCtx ZstdDecompressCtx ZstdInputStream ZstdOutputStream]
           [org.replikativ.zstd ZstdJavaCompressor ZstdJavaDecompressor ZstdJavaInputStream ZstdJavaOutputStream]
           [java.io ByteArrayInputStream ByteArrayOutputStream]))

(defn -main [blob-dir]
  (let [raws (->> (file-seq (java.io.File. blob-dir)) (filter #(.endsWith (.getName ^java.io.File %) ".raw"))
                  (mapv #(java.nio.file.Files/readAllBytes (.toPath ^java.io.File %))))
        cctx (doto (ZstdCompressCtx.) (.setLevel 3)) dctx (ZstdDecompressCtx.)
        pc (ZstdJavaCompressor.) pd (ZstdJavaDecompressor.)
        frames (mapv #(Zstd/compress ^bytes % 3) raws)
        cases
        [["jni: new stream per blob" (fn [^bytes b] (let [bo (ByteArrayOutputStream.)] (with-open [o (ZstdOutputStream. bo (int 3))] (.write o b)) (.toByteArray bo)))
                                     (fn [^bytes c n] (with-open [i (ZstdInputStream. (ByteArrayInputStream. c))] (.readAllBytes i)))]
         ["jni: one-shot Zstd/compress" (fn [^bytes b] (Zstd/compress b 3)) (fn [^bytes c n] (Zstd/decompress c (int n)))]
         ["jni: reused context" (fn [^bytes b] (.compress cctx b)) (fn [^bytes c n] (.decompress dctx c (int n)))]
         ["port: new stream per blob" (fn [^bytes b] (let [bo (ByteArrayOutputStream.)] (with-open [o (ZstdJavaOutputStream. bo)] (.write o b)) (.toByteArray bo)))
                                      (fn [^bytes c n] (with-open [i (ZstdJavaInputStream. (ByteArrayInputStream. c))] (.readAllBytes i)))]
         ["port: block call" (fn [^bytes b] (let [out (byte-array (.maxCompressedLength pc (alength b)))] (.compress pc b 0 (alength b) out 0 (alength out))))
                             (fn [^bytes c n] (let [out (byte-array n)] (.decompress pd c 0 (alength c) out 0 n)))]]
        pass (fn [f xs] (let [t (System/nanoTime)] (doseq [x xs] (f x)) (- (System/nanoTime) t)))
        dpass (fn [d] (let [t (System/nanoTime)] (doseq [[c r] (map vector frames raws)] (d c (alength ^bytes r))) (- (System/nanoTime) t)))
        acc (atom {})]
    (dotimes [_ 3] (doseq [[_ c d] cases] (pass c raws) (dpass d)))
    (dotimes [_ 6] (doseq [[nm c d] (shuffle cases)]
                     (swap! acc update-in [nm :c] (fnil + 0) (pass c raws))
                     (swap! acc update-in [nm :d] (fnil + 0) (dpass d))))
    (doseq [[nm] cases :let [{:keys [c d]} (@acc nm) n (* 6 (count raws))]]
      (println (format "%-30s compress %6.1f us/blob   decompress %6.1f us/blob" nm (/ c 1e3 n) (/ d 1e3 n))))
    (System/exit 0)))
