(ns build
  (:require [borkdude.gh-release-artifact :as gh]
            [clojure.tools.build.api :as b]
            [deps-deploy.deps-deploy :as dd])
  (:import (clojure.lang ExceptionInfo)))

(def org "replikativ")
(def lib 'org.replikativ/zstd-java)
(def current-commit (b/git-process {:git-args "rev-parse HEAD"}))

;; The commit count as the patch component, the replikativ convention the
;; CircleCI `tools/deploy` orb relies on. ZSTD_JAVA_VERSION overrides it.
(def version
  (or (System/getenv "ZSTD_JAVA_VERSION")
      (format "0.1.%s" (b/git-count-revs nil))))

;; javac output only; the jar is staged separately so nothing else lands on
;; the classpath `deps.edn` puts this directory on.
(def class-dir "target/classes")
(def jar-dir "target/jar")
(def release-dir "target/release")
(def basis (delay (b/create-basis {:project "deps.edn"})))
(def jar-file (format "%s/%s-%s.jar" release-dir (name lib) version))

(defn clean [_] (b/delete {:path "target"}))

(defn javac
  "--release 17, not -target: it also pins the class library, so the jar
   cannot link against an API the build JDK has and Java 17 lacks."
  [_]
  (b/javac {:src-dirs ["src/main/java"]
            :class-dir class-dir
            :basis @basis
            :javac-opts ["--release" "17" "-Xlint:-options"]}))

(defn jar [_]
  (javac nil)
  (b/delete {:path jar-dir})
  (b/delete {:path release-dir})
  (b/write-pom {:class-dir jar-dir
                :lib lib
                :version version
                :basis @basis
                :src-dirs ["src/main/java"]
                :scm {:url "https://github.com/replikativ/zstd-java"
                      :connection "scm:git:git://github.com/replikativ/zstd-java.git"
                      :developerConnection "scm:git:ssh://git@github.com/replikativ/zstd-java.git"
                      :tag current-commit}
                :pom-data
                [[:description "Pure-Java Zstandard without sun.misc.Unsafe or native code."]
                 [:url "https://github.com/replikativ/zstd-java"]
                 [:licenses
                  [:license
                   [:name "Apache License, Version 2.0"]
                   [:url "https://www.apache.org/licenses/LICENSE-2.0.txt"]
                   [:distribution "repo"]]]
                 [:developers
                  [:developer
                   [:name "Christian Weilbach"]]]]})
  (b/copy-dir {:src-dirs [class-dir] :target-dir jar-dir})
  ;; Apache-2.0: the licence and both notices travel with the artifact
  (b/copy-file {:src "LICENSE" :target (str jar-dir "/META-INF/LICENSE")})
  (b/copy-file {:src "NOTICE" :target (str jar-dir "/META-INF/NOTICE")})
  (b/copy-file {:src "NOTICE-aircompressor.md" :target (str jar-dir "/META-INF/NOTICE-aircompressor.md")})
  (b/jar {:class-dir jar-dir :jar-file jar-file})
  (println "built" jar-file))

(defn deploy
  "Push the jar to Clojars. CircleCI supplies CLOJARS_USERNAME and
   CLOJARS_PASSWORD from the clojars-deploy context."
  [_]
  (jar nil)
  (dd/deploy {:installer :remote
              :artifact jar-file
              :pom-file (b/pom-path {:lib lib :class-dir jar-dir})}))

(defn install
  "Install to ~/.m2, for depending on it by coordinate locally."
  [_]
  (jar nil)
  (b/install {:basis @basis :lib lib :version version :jar-file jar-file :class-dir jar-dir}))

;; GitHub release, called by the clj-tools orb's `tools/release` job. The
;; asset upload races the release creation, hence the backoff (as konserve).
(defn- fib [a b] (lazy-seq (cons a (fib b (+ a b)))))

(defn- retry-with-fib-backoff [retries exec-fn test-fn]
  (loop [idle-times (take retries (fib 1 2))]
    (let [result (exec-fn)]
      (if (test-fn result)
        (if-let [sleep-ms (first idle-times)]
          (do (println "Retrying in" sleep-ms "s")
              (Thread/sleep (* 1000 ^long sleep-ms))
              (recur (rest idle-times)))
          result)
        result))))

(defn- try-release []
  (try (gh/overwrite-asset {:org org :repo (name lib) :tag version :commit current-commit
                            :file jar-file :content-type "application/java-archive" :draft false})
       (catch ExceptionInfo e
         (assoc (ex-data e) :failure? true))))

(defn release
  "Attach the built jar to a GitHub release. Needs GITHUB_TOKEN."
  [_]
  (jar nil)
  (let [ret (retry-with-fib-backoff 10 try-release :failure?)]
    (if (:failure? ret)
      (do (println "GitHub release failed!") (System/exit 1))
      (println (:url ret)))))
