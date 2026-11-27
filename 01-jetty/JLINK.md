# A small Java runtime for the Jetty example

We can use **jlink to bundle a tailored Java runtime** with this application and the locally built
JPMS Flow snapshots. The app and library jars remain on the module path next to that
runtime. The resulting directory starts without a separately installed JDK or JRE.

`main` uses **`25.4-jpms-SNAPSHOT`**, built from Flow's explicit-module PR. Follow
[FLOW-BUILDS.md](FLOW-BUILDS.md) to install it and to repeat the desktop-removal comparison.
Combining the two PRs and omitting desktop reduced the default runtime from **100.47 to 85.63 MiB**
and the full bundle from **113.02 to 98.19 MiB**, with browser and push checks passing.
The historical full-JRE size and memory tables below retain the original **published beta2** measurements;
they are not measurements of the snapshot build.

This is a useful intermediate step. Linking the **application and all libraries into `lib/modules`**
still needs every dependency to be explicit. Flow now has descriptors, but Atmosphere and flow-client
are still automatic modules in this example. The default bundle leaves all application and dependency
jars on the module path instead of generating replacement descriptors for them.

## Build and run

Start with the prerequisites in the [basic walkthrough](README.md).
Use a JDK with `java`, `jdeps` and `jlink`. A normal JDK with `jmods` works;
the Temurin 25 build used here also supports linking from its runtime image without `jmods`.

The actual runtime build is an ordinary JDK command. From `01-jetty`:

```sh
mvn clean package
jlink @jlink-modules.args --strip-debug --no-header-files --no-man-pages \
  --compress=zip-6 --generate-cds-archive --output target/runtime
target/runtime/bin/java \
  --module-path target/modules:target/jpms-example-jetty-1.0-SNAPSHOT.jar \
  --module com.example.jpms.jetty/com.example.jpms.jetty.Main
```

[`jlink-modules.args`](jlink-modules.args) contains `--add-modules` and the selected JDK roots. `jlink`
reads this argument-file format itself. The same JDK should run Maven, jlink and the application.
No helper is needed for this launch.

For a ready-to-copy distribution, the optional Java helper runs through [JBang](https://www.jbang.dev/).
After the Maven build above, stop the server and run:

```sh
jbang RuntimeTools.java build
target/jlink/jetty/run.sh
# Open http://localhost:8080; stop with Ctrl+C.

# JVM options go after the launcher name:
target/jlink/jetty/run.sh -Dport=8081 -Xmx256m
```

[`RuntimeTools.java`](RuntimeTools.java) reuses the existing Maven artifacts, checks them with `jdeps`,
runs the same jlink command with its own JDK, and copies the jars alongside the runtime. It uses the
standard macOS/Linux `tar` and `gzip` utilities for the archive and produces:

```text
target/jlink/
  jetty/
    run.sh       starts this runtime and the named application module
    runtime/     Java executable, VM, JDK modules, configuration and legal notices
    app.jar      the application, including its production frontend
    modules/     the same dependency jars used by the regular Jetty example
  jetty.tar.gz   everything in jetty/, ready to copy to another machine
  jdeps.txt      static dependency analysis, including unresolved references
  build.json    Java version, selected modules and exact jlink options
```

Extract the archive on a machine with a compatible **OS, CPU architecture and native system libraries**, then
run `jetty/run.sh`. It can be started from any working directory. This is not a cross-platform archive;
build a separate distribution for each deployment platform. Rebuild it when updating Java as well as
when updating the application, because the runtime is now part of your deliverable.

The helper always reuses the existing build. It does not select a different Flow version or rebuild
the snapshots. JBang uses a JDK 21 or
newer; `jbang --java 25 RuntimeTools.java build` selects Java 25. Check `build.json` for the actual
JDK path and vendor/build before choosing a matching baseline JRE.
The target machine needs neither Maven nor JBang. A clean Maven build removes previous images and measurements.

For the combined desktop-removal snapshot, use `jbang RuntimeTools.java build --without-desktop`
after building the application with the version override in [FLOW-BUILDS.md](FLOW-BUILDS.md).
This mode permits only the recorded optional desktop references from `jdeps`, rejects an image that
still includes the desktop modules, and checks module resolution. It does not silently remove required
modules from the baseline build. `jbang RuntimeTools.java sizes ...` compares saved bundle sizes without
running the memory workload.

## How are the Java modules chosen?

The argument file records the Java modules selected for this example. The helper runs `jdeps` on every
dependency jar and the application jar, and verifies that the runtime contains the reported `java.*`
and `jdk.*` dependencies. Update the argument file if dependencies change; jlink includes their transitive
dependencies. The selection also retains
locale data, extended character sets, ZIP filesystem and JNDI providers, EC cryptography, management
and compatibility APIs. This is a conservative set for this example, not a proof of the smallest
possible runtime. The tested image has **23 JDK modules**.

Static analysis cannot discover every reflective call or dynamically loaded service. Some jars also
reference integrations absent from this small application; `jdeps --ignore-missing-deps` permits the
analysis to finish, and `jdeps.txt` keeps those gaps visible. The browser check is therefore an essential
part of the experiment. Adding database drivers, authentication, other components or other services
requires checking the runtime again.

The command deliberately avoids broad `--bind-services`, which can pull JDK development tools back in
through service providers. It uses `--strip-debug`, `--no-header-files`, `--no-man-pages` and
`--compress=zip-6` by default, and generates a CDS archive. CDS (Class Data Sharing) lets the JVM map preprocessed
core classes from an archive. The comparison below enables it on both runtimes.

Use `jbang RuntimeTools.java build zip-0` to compare an image without internal resource
compression. This replaces `target/jlink`; save any previous measurement results before rerunning
`jbang RuntimeTools.java check`, which also replaces its previous output. Both modes still produce an outer
gzip-compressed distribution archive. Smaller installed files and smaller downloads are separate goals.

`java.desktop`, `java.prefs` and `java.datatransfer` are present in the default runtime. The JPMS PR
alone still requires desktop APIs. The [separate comparison](FLOW-BUILDS.md) applies the desktop-removal
PR and verifies a runtime that leaves them out.

## Framework changes that make this more useful

[Flow #26837: run without `java.desktop`](https://github.com/vaadin/flow/pull/26837) removes unavoidable
`java.beans` dependencies from bean introspection and isolates AWT-based PWA icon drawing. Its reported
Vidocq experiment reduced the runtime image from 71 MB to 56 MB. That is an upstream size result, not a
memory measurement of this Jetty application. The PR also proposes discovering bean properties in source
field order, so generated Grid columns can follow the model's declaration order rather than alphabetical
order—an additional developer-experience improvement and an intentional behavior change.

[Flow #27104: explicit JPMS modules](https://github.com/vaadin/flow/pull/27104) declares Flow's module
dependencies and services, fixes resource lookup through the application's class loader, and adopts the
named Atmosphere release. Application developers should need fewer manual `requires`/`--add-modules`
entries and fewer resource/service-loading workarounds. That is a practical DX benefit even when the
process-memory difference is small. Module-path development mode remains outside the PR's working scope.

Both PRs were open when checked on 2026-11-26 (#26837 was a draft). The historical beta2 measurements
below do not include their changes; the snapshot comparison is recorded separately in [FLOW-BUILDS.md](FLOW-BUILDS.md).
Static analysis can still see optional or deprecated desktop references, including in other libraries,
so removing the argument-file entry alone is not sufficient evidence that the application works.
Removing unused runtime modules can reduce the distribution further; the RSS/PSS effect must be measured
because Java does not load every class in an included module into resident memory.

## Repeat the size and memory check

Supply a **full JRE of the same vendor and exact Java build** as the JDK used for jlink. A full JDK can
also be used, but then label the baseline as a JDK: comparing against development tools overstates the
saving relative to a deployment with only a JRE. The helper rejects differing Java version strings.

The measurement needs Node.js 20+ and Playwright. Install the browser tooling **after** building the
image, since `mvn clean` removes `target`. From `01-jetty`:

```sh
npm install --prefix target/browser --no-save playwright@1.65.1
target/browser/node_modules/.bin/playwright install chromium

jbang RuntimeTools.java check --baseline-java-home /absolute/path/to/full-jre
```

On Linux, Chromium may also need system dependencies installed with Playwright's `install-deps chromium`.
For an existing installation, use `--browser-module /path/to/node_modules/playwright` and optionally
`--chromium /path/to/chrome`. No browser is included in the application distribution.

The check creates the baseline bundle by copying the **same app.jar, dependency jars and launcher**
alongside the supplied runtime. It compresses both complete bundles using gzip level 6. Unpacked size
is the sum of file lengths, counting symbolic links as links, rather than filesystem allocation from
`du`. Neither distribution contains Maven, Node.js, browser tooling, sources or build caches.

For memory it starts five fresh JVMs per runtime, alternating their order. Each JVM gets:

```text
-Xms32m -Xmx256m -XX:+UseG1GC -XX:ActiveProcessorCount=2 -Xshare:on
```

One Chromium session loads the view, checks the module identities, and performs **20 server round trips
and 20 background-thread push updates**. The page stays open. After a 10-second settling period, the
harness samples the Java process once per second for five seconds. It takes each run's median, then
reports the median and range of those five run medians. It does not force a garbage collection.
Browser errors or failed assertions abort the check, and child processes are stopped on exit.

- **RSS** is the Java process's resident memory, including resident shared pages.
- **PSS**, available here on Linux via `/proc/PID/smaps_rollup`, apportions shared pages among their
  users, including other JVMs such as the JBang helper. macOS gets the RSS result only.
- These are process-footprint samples after a small warmed workload, **not heap usage, peak memory,
  load capacity or a startup benchmark**. Only the application JVM's PID is sampled; the browser and
  JBang helper are excluded. Both applications run on the
  module path; this measures runtime packaging, not classpath versus JPMS.

Full output goes to `target/runtime-check/results.md` and `results.json`, with server and browser logs
alongside them. `--runs N` changes the number of fresh JVMs per runtime. Keep other load low when
comparing results. Memory can vary with GC timing, JIT activity, CPU count and the host's shared pages.

## Results

The recorded results below use Linux aarch64, Temurin **25+36**, Vaadin platform **25.4.0-beta2** and
its default Flow/Atmosphere dependencies, checked on **2026-11-26** with Playwright 1.65.1 and
Chromium 158.0.8127.18 (an existing browser selected with `--chromium`). The full-JRE baseline is
[Adoptium's OpenJDK25U-jre_aarch64_linux_hotspot_25_36.tar.gz](https://github.com/adoptium/temurin25-binaries/releases/tag/jdk-25%2B36),
verified against its published SHA-256:
`939a1517971985363b2b57b8c6008f4bd48b91f565366d6eb3bae3aa503a05e2`.

These are the original five-run measurements, retained unchanged. The helper has since been replaced
with the JBang implementation above, using the same JVM settings and browser workload. Archive metadata
can differ with the local tar implementation; new runs write new results instead of rewriting this record.

The default `zip-6` run gave the following results. MiB = 1,048,576 bytes. Memory figures are medians
of five run medians, with their minimum and maximum in parentheses.

| Distribution | Runtime | Complete bundle | tar.gz download | Java RSS | Java PSS |
|---|---:|---:|---:|---:|---:|
| Full JRE, 48 modules | 188.5 MiB | 201.0 MiB | 69.4 MiB | 163.0 (141.8–171.4) MiB | 161.5 (140.3–169.9) MiB |
| jlink, 23 modules, `zip-6` | 100.5 MiB | 112.9 MiB | 67.1 MiB | 168.8 (150.7–180.0) MiB | 167.2 (149.1–178.5) MiB |

The unpacked bundle is **44% smaller**, while the download is only **3% smaller**. The warm-process
memory measurements do **not** show a reliable saving: their ranges overlap, and the jlink median is
slightly higher in this run. A smaller installed runtime is not evidence of a smaller working set.
See the [raw sizes and all samples](checks/results/2026-11-26-zip6.json).

Repeating the whole check with `--compress zip-0`, including five new baseline runs, gave:

| Distribution | Runtime | Complete bundle | tar.gz download | Java RSS | Java PSS |
|---|---:|---:|---:|---:|---:|
| Full JRE, repeated baseline | 188.5 MiB | 201.0 MiB | 69.4 MiB | 169.0 (148.2–185.1) MiB | 167.4 (146.7–183.6) MiB |
| jlink, 23 modules, `zip-0` | 149.5 MiB | 162.0 MiB | 59.6 MiB | 181.9 (155.5–189.2) MiB | 180.4 (154.0–187.7) MiB |

Here the installed bundle is **19% smaller** than the full-JRE bundle, and the download is **14% smaller**.
Leaving the JDK resources uncompressed gives the outer gzip compressor more opportunity to compress
across resources. It saves more download bytes than `zip-6`, at the cost of a larger installed image.
The memory ranges overlap again, with a higher jlink median. This control does not establish that
internal compression caused the memory difference in the first check. Neither configuration demonstrates
a memory reduction in this small workload. See the [second set of raw measurements](checks/results/2026-11-26-zip0.json).

Choose `zip-6` for the smaller installed footprint, or try `zip-0` when transfer size matters more.
The default remains `zip-6`. Both variants passed all ten browser sessions in their respective checks
(five baseline and five jlink), including module identities, server round trips and long-polling push.
The default archive was also extracted outside the repository into a path containing a space and
started with `JAVA_HOME` unset and no Java on `PATH`; the browser checks passed there too.

The size comparison includes all jars and the runtime, including legal notices and CDS archives.
It reflects **module selection, compression and removal of debug/tooling files together**; it does not
attribute every saved byte to JPMS alone. In particular, this full JRE ships four CDS archive variants,
while jlink generated two; both sets are counted, and both runs use CDS. The jlink image keeps the
browser features tested here working,
but does not address the separate class-loader issues in the Vidocq and Quarkus experiments.

For the underlying tools, see the JDK documentation for
[jlink](https://docs.oracle.com/en/java/javase/25/docs/specs/man/jlink.html) and
[jdeps](https://docs.oracle.com/en/java/javase/25/docs/specs/man/jdeps.html).
