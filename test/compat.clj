(ns compat
  "Correctness against zstd-jni (the reference C library): every input in both
   directions, at several levels, as blocks and as streams, and malformed input."
  (:require [clojure.pprint])
  (:import [com.github.luben.zstd Zstd ZstdCompressCtx ZstdInputStream ZstdOutputStream]
           [org.replikativ.zstd ZstdJavaCompressor ZstdJavaDecompressor ZstdJavaInputStream ZstdJavaOutputStream MalformedInputException]
           [java.io ByteArrayInputStream ByteArrayOutputStream]
           [java.util Arrays Random]))

(def ours-comp (ZstdJavaCompressor.))
(def ours-decomp (ZstdJavaDecompressor.))

(defn ours-compress ^bytes [^bytes b]
  (let [out (byte-array (.maxCompressedLength ours-comp (alength b)))
        n (.compress ours-comp b 0 (alength b) out 0 (alength out))]
    (Arrays/copyOf out n)))

(defn ours-decompress ^bytes [^bytes c n]
  (let [out (byte-array n)
        m (.decompress ours-decomp c 0 (alength c) out 0 n)]
    (when-not (= m n) (throw (ex-info "short" {:got m :want n})))
    out))

(def air-comp (io.airlift.compress.v3.zstd.ZstdJavaCompressor.))
(defn air-compress
  "aircompressor's original, the size reference. Not a byte-for-byte oracle any
   more: this port fixes bugs it shares with aircompressor (a stale Huffman
   table, symbol 0's code length), so libzstd decoding is the oracle."
  ^bytes [^bytes b]
  (let [out (byte-array (.maxCompressedLength air-comp (alength b)))
        n (.compress air-comp b 0 (alength b) out 0 (alength out))]
    (Arrays/copyOf out n)))

(defn jni-compress ^bytes [^bytes b level checksum?]
  (with-open [ctx (doto (ZstdCompressCtx.) (.setLevel (int level)) (.setChecksum (boolean checksum?)))]
    (.compress ctx b)))

(defn stream-ours->jni ^bytes [^bytes b]
  (let [bo (ByteArrayOutputStream.)]
    (with-open [o (ZstdJavaOutputStream. bo)] (.write o b))
    (with-open [i (ZstdInputStream. (ByteArrayInputStream. (.toByteArray bo)))] (.readAllBytes i))))

(defn stream-jni->ours ^bytes [^bytes b]
  (let [bo (ByteArrayOutputStream.)]
    (with-open [o (ZstdOutputStream. bo (int 3))] (.write o b))
    (with-open [i (ZstdJavaInputStream. (ByteArrayInputStream. (.toByteArray bo)))] (.readAllBytes i))))

(defn trickle
  "An InputStream that hands out 1..16 bytes per read, so the stream decoder
   meets block headers and blocks at every buffer boundary."
  ^java.io.InputStream [^bytes b seed]
  (let [r (Random. seed) pos (atom 0)]
    (proxy [java.io.InputStream] []
      (read
        ([] (if (< @pos (alength b)) (let [v (bit-and (aget b @pos) 0xff)] (swap! pos inc) v) -1))
        ([^bytes buf off len]
         (if (>= @pos (alength b)) -1
             (let [n (min len (inc (.nextInt r 16)) (- (alength b) @pos))]
               (System/arraycopy b @pos buf off n) (swap! pos + n) n)))))))

(defn stream-jni-flushed->ours
  "zstd-jni flushing after every ~100 bytes: many small blocks."
  ^bytes [^bytes b seed]
  (let [bo (ByteArrayOutputStream.)]
    (with-open [o (ZstdOutputStream. bo (int 3))]
      (loop [i 0] (when (< i (alength b)) (let [n (min 100 (- (alength b) i))] (.write o b i n) (.flush o) (recur (+ i n))))))
    (with-open [i (ZstdJavaInputStream. (trickle (.toByteArray bo) seed))] (.readAllBytes i))))

(defn files [dir]
  (->> (file-seq (java.io.File. dir)) (filter #(.isFile ^java.io.File %))
       (map (fn [^java.io.File f] [(.getPath f) (java.nio.file.Files/readAllBytes (.toPath f))]))))

(defn synthetic []
  (let [r (Random. 1)
        rnd (fn [n] (let [b (byte-array n)] (.nextBytes r b) b))]
    (concat (for [n (range 0 301)] [(str "rand-" n) (rnd n)])
            (for [n [131071 131072 131073 262144 1048576]] [(str "rand-" n) (rnd n)])
            (for [n [1 7 8 9 131072 1048576 4194304]] [(str "zeros-" n) (byte-array n)])
            [["pattern-1M" (byte-array (for [i (range 1048576)] (unchecked-byte (mod (* i 31) 251))))]])))

(def failures (atom []))
(def sizes (atom {:ours 0 :air 0 :smaller 0 :larger 0}))
(defn check [label pred] (when-not (try (pred) (catch Throwable t (swap! failures conj [label (str t)]) true))
                           (swap! failures conj [label :mismatch])))

(defn run-inputs [inputs]
  (doseq [[nm ^bytes b] inputs
          :let [n (alength b)]]
    (check [nm :ours->jni] #(Arrays/equals b (Zstd/decompress (ours-compress b) n)))
    (check [nm :ours->ours] #(Arrays/equals b (ours-decompress (ours-compress b) n)))
    (let [ours (alength (ours-compress b)) air (alength (air-compress b))]
      (swap! sizes (fn [m] (-> m (update :ours + ours) (update :air + air)
                               (update :smaller + (if (< ours air) 1 0)) (update :larger + (if (> ours air) 1 0)))))
      (check [nm :not-larger-than-aircompressor ours air] #(<= ours (+ air (max 16 (quot air 100))))))
    (check [nm :size] #(= n (.getDecompressedSize ours-decomp (ours-compress b) 0 (alength (ours-compress b)))))
    (doseq [level [1 3 9 19] checksum? [false true]
            :when (or (< n 4000000) (#{1 3} level))]
      (check [nm :jni->ours level checksum?] #(Arrays/equals b (ours-decompress (jni-compress b level checksum?) n))))
    (check [nm :stream-ours->jni] #(Arrays/equals b (stream-ours->jni b)))
    (check [nm :stream-jni->ours] #(Arrays/equals b (stream-jni->ours b)))
    (when (< n 2000000)
      (check [nm :stream-jni-flushed->ours] #(Arrays/equals b (stream-jni-flushed->ours b (hash nm)))))))

(defn fuzz [inputs n-mutants]
  ;; a mutated or truncated frame must be rejected with MalformedInputException,
  ;; decode to something, or fail closed; never anything else
  (let [r (Random. 2) outcomes (atom {})]
    (doseq [[_ ^bytes b] inputs
            :let [c (jni-compress b 3 false)]
            _ (range n-mutants)]
      (let [m (if (zero? (.nextInt r 4))
                (Arrays/copyOf c (.nextInt r (max 1 (alength c))))
                (let [m (aclone c) i (.nextInt r (alength m))] (aset m i (unchecked-byte (.nextInt r 256))) m))
            o (try (.decompress ours-decomp m 0 (alength m) (byte-array (+ 64 (alength b))) 0 (+ 64 (alength b))) :ok
                   (catch MalformedInputException _ :malformed)
                   (catch Throwable t (.getName (class t))))
            so (try (with-open [i (ZstdJavaInputStream. (ByteArrayInputStream. m))] (.readAllBytes i)) :stream-ok
                    (catch MalformedInputException _ :stream-malformed)
                    (catch java.io.IOException _ :stream-io)
                    (catch Throwable t (str "stream " (.getName (class t)))))]
        (swap! outcomes update o (fnil inc 0))
        (swap! outcomes update so (fnil inc 0))))
    @outcomes))

(defn concurrent-identical
  "Threads sharing one compressor, each through the inputs in its own order:
   every frame must equal what one thread gets, so no pooled context leaks state."
  [inputs threads]
  (let [inputs (vec (filter #(< (alength ^bytes (second %)) 2000000) inputs))
        expected (mapv (fn [[_ b]] (ours-compress b)) inputs)
        shared (ZstdJavaCompressor.)
        bad (atom 0)
        work (fn [seed]
               (let [r (Random. seed)]
                 (doseq [i (shuffle (range (count inputs)))]
                   (let [^bytes b (second (inputs i))
                         out (byte-array (.maxCompressedLength shared (alength b)))
                         n (.compress shared b 0 (alength b) out 0 (alength out))]
                     (when-not (Arrays/equals (Arrays/copyOf out n) ^bytes (expected i)) (swap! bad inc))))))
        fs (mapv #(future (work %)) (range threads))]
    (run! deref fs)
    @bad))

(defn generated
  "Text-like and datom-like inputs, for a run without corpora (CI)."
  []
  (let [r (Random. 4)
        words ["datom" "entity" "attribute" "value" "tx" "retract" "assert" "index" "eavt" "aevt" ":db/ident" ":person/name"]
        text (fn [n] (let [sb (StringBuilder.)]
                       (while (< (.length sb) n)
                         (.append sb (words (.nextInt r (count words))))
                         (.append sb (if (zero? (.nextInt r 7)) (str " " (.nextInt r 100000) "\n") " ")))
                       (.getBytes (subs (str sb) 0 n) "UTF-8")))]
    (for [n [100 1000 4000 6200 9000 16384 70000 131072 131073 500000 2000000]]
      [(str "text-" n) (text n)])))

(defn stale-huffman-input
  "Three 128 KiB blocks found by review: block 1 builds a Huffman table but is
   stored raw (it misses the minimum gain by a few bytes), block 2 commits with
   raw literals, block 3 reuses the table. aircompressor 3.16 (and zstd-java
   0.1.13) left the table of the uncommitted block as a candidate, so block 3
   referred to a table the decoder never received. Generated with mulberry32
   (seed 7), as the reviewer's JavaScript did, so the bytes are the same."
  ^bytes []
  (let [s (atom (int 7))
        imul (fn [a b] (unchecked-int (unchecked-multiply (long a) (long b))))
        u>>> (fn [x n] (unchecked-int (unsigned-bit-shift-right (bit-and (long x) 0xffffffff) n)))
        rand (fn []
               (let [s' (swap! s #(unchecked-int (+ (long %) 0x6d2b79f5)))
                     t (imul (bit-xor s' (u>>> s' 15)) (bit-or 1 s'))
                     t (bit-xor (unchecked-int (+ t (imul (bit-xor t (u>>> t 7)) (bit-or 61 t)))) t)]
                 (/ (double (bit-and (bit-xor t (u>>> t 14)) 0xffffffff)) 4294967296.0)))
        block 131072
        b (byte-array (* 3 block))]
    (dotimes [i block]
      (aset b i (unchecked-byte (if (< (rand) 0.15961) (long (Math/floor (* (rand) 16))) (long (Math/floor (* (rand) 256)))))))
    (dotimes [i 600]
      (aset b (+ (* 2 block) i) (unchecked-byte (long (Math/floor (* (Math/pow (rand) 3) 256))))))
    b))

(defn golden
  "zstd's own vectors (test/golden, BSD): valid frames decode as libzstd decodes
   them, invalid ones are rejected, and frames we write for the compression
   inputs decode with libzstd."
  []
  (let [read (fn [^java.io.File f] (java.nio.file.Files/readAllBytes (.toPath f)))
        dir (fn [d] (sort-by #(.getName ^java.io.File %) (filter #(.isFile ^java.io.File %) (.listFiles (java.io.File. (str "test/golden/" d))))))]
    (doseq [f (dir "decompression")
            :let [c (read f) want (Zstd/decompress c (int (* 4 1024 1024))) nm (.getName ^java.io.File f)]]
      (check [:golden nm :one-shot] #(Arrays/equals ^bytes want (ours-decompress c (alength ^bytes want))))
      (check [:golden nm :stream] #(Arrays/equals ^bytes want (with-open [i (ZstdJavaInputStream. (ByteArrayInputStream. c))] (.readAllBytes i)))))
    (doseq [f (dir "decompression-errors")
            :let [c (read f) nm (.getName ^java.io.File f)]]
      (check [:golden nm :one-shot-rejects]
             #(try (.decompress ours-decomp c 0 (alength c) (byte-array 1000000) 0 1000000) false
                   (catch MalformedInputException _ true)))
      (check [:golden nm :stream-rejects]
             #(try (with-open [i (ZstdJavaInputStream. (ByteArrayInputStream. c))] (.readAllBytes i)) false
                   (catch MalformedInputException _ true))))
    (doseq [f (dir "compression")
            :let [b (read f) nm (.getName ^java.io.File f)]]
      (check [:golden nm :ours->jni] #(Arrays/equals b (Zstd/decompress (ours-compress b) (alength b))))
      (check [:golden nm :stream-ours->jni] #(Arrays/equals b (stream-ours->jni b))))))

;; Directed state transitions (from the audit that followed the stale-table
;; bug): block 1 is tuned by bisection to sit at the commit/raw boundary, so a
;; Huffman table is built for it but the block may be stored raw; blocks 2..4
;; come from a menu of literal modes. Every frame must decode with libzstd.
;; Random inputs almost never land in that window, which is why this exists.

(def ^:private dblock 131072)

(defn- directed-block1 ^bytes [seed k]
  (let [r (Random. seed) b (byte-array dblock)
        perm (int-array (range dblock)) pr (Random. (+ (* seed 31) 7))
        v (Random. (+ (* seed 17) 3)) small (+ 8 (mod seed 24))]
    (dotimes [i dblock] (aset b i (unchecked-byte (.nextInt r 256))))
    (loop [i (dec dblock)]
      (when (pos? i)
        (let [j (.nextInt pr (inc i)) t (aget perm i)] (aset perm i (aget perm j)) (aset perm j t) (recur (dec i)))))
    (dotimes [i k] (aset b (aget perm i) (unchecked-byte (.nextInt v small))))
    b))

(defn- first-block-type
  "The type of the first block of a frame we wrote (0 raw, 1 RLE, 2 compressed)."
  [^bytes f]
  (let [fhd (bit-and (aget f 4) 0xff)
        single (pos? (bit-and fhd 0x20))
        p (+ 5 (if single 0 1) ([0 1 2 4] (bit-and fhd 3)) ([(if single 1 0) 2 4 8] (bit-shift-right fhd 6)))]
    (bit-and (bit-shift-right (bit-and (aget f p) 0xff) 1) 3)))

(defn- directed-next-block ^bytes [^Random r ^bytes b1 len]
  (let [b (byte-array len)]
    (case (.nextInt r 6)
      0 (dotimes [i len] (aset b i (unchecked-byte (.nextInt r 256))))
      1 (do (System/arraycopy b1 0 b 0 (min len (alength b1)))
            (dotimes [_ 20] (when (pos? len) (aset b (.nextInt r len) (unchecked-byte (.nextInt r 256))))))
      2 (Arrays/fill b (unchecked-byte (.nextInt r 256)))
      3 (do (System/arraycopy b1 0 b 0 (min len (alength b1)))
            (dotimes [_ (max 70 (quot len 200))] (aset b (.nextInt r len) (aget b1 (.nextInt r (alength b1))))))
      4 (dotimes [i len] (aset b i (aget b1 (.nextInt r (alength b1)))))
      (dotimes [i len] (aset b i (unchecked-byte (+ (int \a) (.nextInt r (if (.nextBoolean r) 3 26)))))))
    b))

(defn directed
  "Frames for `seeds` seeds through `compress`; returns the number that libzstd
   cannot decode to their input."
  [compress seeds]
  (let [fails (atom 0) frames (atom 0) filler (byte-array dblock)]
    (doseq [seed (range 1 (inc seeds))]
      (let [k* (loop [lo 0 hi dblock]
                 (if (< lo hi)
                   (let [mid (quot (+ lo hi) 2)
                         f (compress (byte-array (concat (directed-block1 seed mid) filler)))]
                     (if (= 2 (first-block-type f)) (recur lo mid) (recur (inc mid) hi)))
                   lo))
            r (Random. seed)]
        (doseq [dk (range -12 3)
                :let [b1 (directed-block1 seed (max 0 (+ k* dk)))]
                variant (range 12)]
          (let [bo (ByteArrayOutputStream.)
                nb (inc (mod variant 3))]
            (.write bo b1)
            (dotimes [j nb]
              (.write bo (directed-next-block r b1 (if (= j (dec nb)) (if (.nextBoolean r) (+ 100 (.nextInt r 1000)) dblock) dblock))))
            (let [in (.toByteArray bo) f (compress in)]
              (swap! frames inc)
              (when-not (try (Arrays/equals in (Zstd/decompress ^bytes f (alength in))) (catch Exception _ false))
                (swap! fails inc)))))))
    {:frames @frames :fails @fails}))

(defn- rejects?
  "Both decoders reject `frame` with MalformedInputException (and the message
   matches `re` when given)."
  ([^bytes frame] (rejects? frame nil))
  ([^bytes frame re]
   (let [ok? (fn [f] (try (f) false
                          (catch MalformedInputException e (or (nil? re) (boolean (re-find re (.getMessage e)))))))]
     (and (ok? #(.decompress (ZstdJavaDecompressor.) frame 0 (alength frame) (byte-array 2000000) 0 2000000))
          (ok? #(with-open [i (ZstdJavaInputStream. (trickle frame 1))] (.readAllBytes i)))))))

(defn decoder-rules
  "Frames libzstd rejects must be rejected here too, one-shot and streamed;
   skippable frames are skipped by both."
  []
  (let [text (.getBytes (apply str (repeat 500 "etaoin shrdlu ")) "UTF-8")
        frame (ours-compress text)
        cat (fn [& bs] (let [o (ByteArrayOutputStream.)] (doseq [^bytes b bs] (.write o b)) (.toByteArray o)))
        skippable (byte-array [0x50 0x2A 0x4D 0x18 3 0 0 0 1 2 3])]
    ;; a treeless block after a frame that loaded a table, in a frame that sent
    ;; none: aircompressor's stale-table frame, checksum removed
    (let [^bytes bad (let [f (air-compress (stale-huffman-input))] (aset f 4 (unchecked-byte (bit-and (aget f 4) (bit-not 4)))) (Arrays/copyOf f (- (alength f) 4)))]
      (check [:rules :huffman-table-per-frame] #(rejects? (cat frame bad) #"Dictionary is corrupted")))
    (check [:rules :trailing-byte] #(rejects? (cat frame (byte-array [2]))))
    ;; a 2 KiB raw block in a frame with a 1 KiB window: blocks are limited to
    ;; min(window, 128 KiB) (RFC 8878 3.1.1.2.4); libzstd 1.5.7 rejects it
    ;; ("Decompressed Block Size Exceeds Maximum"), zstd-jni's 1.5.6 does not yet
    (let [blk (+ 1 (bit-shift-left 2048 3))
          f (cat (byte-array [0x28 0xB5 0x2F 0xFD 0x00 0x00 (bit-and blk 0xff) (bit-and (bit-shift-right blk 8) 0xff) (bit-shift-right blk 16)]) (byte-array 2048))]
      (check [:rules :block-larger-than-window] #(rejects? f #"Block size")))
    ;; the content size field is outside the checksum
    (let [f (aclone frame) fhd (bit-and (aget f 4) 0xff)]
      (assert (= 0x20 (bit-and fhd 0x20)) "single segment frame expected")
      (aset f 5 (unchecked-byte (inc (aget f 5))))
      (check [:rules :content-size-mismatch] #(rejects? f)))
    (let [f (aclone frame)]
      (aset f 4 (unchecked-byte (bit-or (aget f 4) 8)))
      (check [:rules :reserved-bit] #(rejects? f #"Reserved")))
    (check [:rules :stream-skips-skippable-frames]
           #(Arrays/equals (cat text text)
                           (with-open [i (ZstdJavaInputStream. (trickle (cat skippable frame skippable frame skippable) 3))] (.readAllBytes i))))))

(defn -main [& dirs]
  (let [blobs (map (fn [[p b]] [p b]) (filter #(.endsWith ^String (first %) ".raw") (mapcat files (take-last 1 dirs))))
        corpora (mapcat files (butlast dirs))
        ;; no arguments: synthetic and generated inputs only, and they stand in for the blobs below
        blobs (if (seq dirs) blobs (generated))
        inputs (concat (synthetic) corpora blobs)]
    (println "inputs:" (count inputs) "bytes:" (reduce + (map (comp alength second) inputs)))
    (run-inputs inputs)
    (golden)
    (decoder-rules)
    (let [{:keys [frames fails]} (directed ours-compress 6)]
      (println "directed state transitions:" frames "frames," fails "undecodable")
      (check [:directed :ours] #(zero? fails)))
    (let [{:keys [fails]} (directed air-compress 2)]
      (println "directed, aircompressor 3.16 (2 seeds):" fails "undecodable"))
    (let [b (stale-huffman-input) n (alength b)]
      (check [:stale-huffman :aircompressor-still-broken]
             #(try (Zstd/decompress (air-compress b) n) false (catch Exception _ true)))
      (check [:stale-huffman :ours->jni] #(Arrays/equals b (Zstd/decompress (ours-compress b) n)))
      (check [:stale-huffman :ours->ours] #(Arrays/equals b (ours-decompress (ours-compress b) n))))
    (let [mismatches (concurrent-identical inputs 8)]
      (println "concurrent mismatches:" mismatches)
      (check [:concurrent] #(zero? mismatches)))
    (let [outcomes (fuzz (take 300 blobs) 20)]
      (println "fuzz outcomes:" outcomes)
      (check [:fuzz :only-ok-or-malformed]
             #(every? #{:ok :malformed :stream-ok :stream-malformed :stream-io} (keys outcomes))))
    (let [{:keys [ours air smaller larger]} @sizes]
      (println (format "compressed size vs aircompressor 3.16: %d vs %d bytes (%+.3f%%), %d inputs smaller, %d larger"
                       ours air (* 100.0 (/ (- ours air) (double (max 1 air)))) smaller larger)))
    (println "failures:" (count @failures))
    (doseq [f (take 20 @failures)] (println "  " f))
    (shutdown-agents)
    (System/exit (if (empty? @failures) 0 1))))

(defn fuzz-compare
  "The same mutants through this port and aircompressor's Unsafe original:
   where they differ, which one notices."
  [inputs n-mutants]
  (let [r (Random. 2) air (io.airlift.compress.v3.zstd.ZstdJavaDecompressor.) pairs (atom {}) examples (atom {})]
    (doseq [[nm ^bytes b] inputs
            :let [c (jni-compress b 3 false)]
            _ (range n-mutants)]
      (let [m (if (zero? (.nextInt r 4))
                (Arrays/copyOf c (.nextInt r (max 1 (alength c))))
                (let [m (aclone c) i (.nextInt r (alength m))] (aset m i (unchecked-byte (.nextInt r 256))) m))
            run (fn [f] (try (f) :ok
                             (catch MalformedInputException _ :malformed)
                             (catch io.airlift.compress.v3.MalformedInputException _ :malformed)
                             (catch Throwable t (.getSimpleName (class t)))))
            n (+ 64 (alength b))
            ours (run #(.decompress ours-decomp m 0 (alength m) (byte-array n) 0 n))
            theirs (run #(.decompress air m 0 (alength m) (byte-array n) 0 n))]
        (swap! pairs update [ours theirs] (fnil inc 0))
        (when (and (not= ours theirs) (< (count (@examples [ours theirs])) 2))
          (swap! examples update [ours theirs] (fnil conj []) [nm (alength m)]))))
    {:pairs @pairs :examples @examples}))

(defn fuzz-main [blob-dir]
  (let [blobs (filter #(.endsWith ^String (first %) ".raw") (files blob-dir))]
    (clojure.pprint/pprint (fuzz-compare (take 300 blobs) 20))
    (System/exit 0)))
