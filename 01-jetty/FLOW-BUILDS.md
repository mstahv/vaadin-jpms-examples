# Build the two Flow PRs and compare runtimes

This example on `main` uses locally installed Flow snapshots. The comparison starts with the explicit
JPMS modules from [Flow #27104](https://github.com/vaadin/flow/pull/27104), then applies the desktop-removal
changes from [#26837](https://github.com/vaadin/flow/pull/26837) on that same codebase.

The builds use separate versions so the second experiment does not replace the first in Maven's local
repository. Neither the upstream PR branches nor the published artifacts are modified.

| Variant | Source | Local Maven version |
|---|---|---|
| JPMS baseline | #27104 at `6475a250d038290f14550899cccdf7d4f5dd592a` | `25.4-jpms-SNAPSHOT` |
| JPMS + desktop removal | Same baseline, plus #26837 through `1b0c8d6baeda2a3d32f408707c84a76b137b3ba8` and the integration changes below | `25.4-jpms-no-desktop-SNAPSHOT` |

## 1. Install the JPMS baseline

Use JDK 25, Maven and Node.js on `PATH` for Flow's client build (Node 26 is suitable). Run this from a
working directory outside the examples repository. The source checkout directories below must not
already exist.

```sh
git clone --depth 1 --branch feature/jpms https://github.com/vaadin/flow.git flow-jpms
cd flow-jpms
# Pin the revision used for this comparison, even if the branch has advanced.
git fetch --depth 1 origin 6475a250d038290f14550899cccdf7d4f5dd592a
git switch --detach 6475a250d038290f14550899cccdf7d4f5dd592a

mvn -B -q versions:set -DnewVersion=25.4-jpms-SNAPSHOT \
  -DprocessAllModules=true -DgenerateBackupPoms=false
mvn -B -nsu -DskipTests -Dinvoker.skip=true -Dspotless.skip=true \
  -Dcheckstyle.skip=true -Djacoco.skip=true install \
  -pl flow-bom,flow-server,flow-push,flow-client,flow-data,flow-html-components,flow-react,flow-plugins/flow-maven-plugin -am
```

This builds the reactor subset needed by Jetty, including the frontend plugin and its prerequisites.
`-DskipTests` skips test execution; test sources still compile because Flow publishes test-support jars.
The baseline already uses released Atmosphere `3.0.5.slf4jvaadin2`; there is no need to build that fork.

In the examples repository's `01-jetty` directory:

```sh
mvn -B -nsu clean package
jbang RuntimeTools.java build
target/jlink/jetty/run.sh
```

Check http://localhost:8080 and both buttons, then stop the server. The UI should report **explicit**
Flow modules. Keep a copy of the bundle outside `01-jetty/target`, because the next Maven clean removes it:

```sh
mkdir -p ../target/jetty-pr-comparison
cp -a target/jlink ../target/jetty-pr-comparison/pr27104-zip6
```

## 2. Add the desktop-removal PR

The desktop PR was based on an older Flow revision. Applying its five commits required conflict
resolutions in `BeanPropertySet` and `DomListenerRegistration`: use the new `BeanProperty` introspection
while retaining the JPMS baseline's current event-data handling, including its non-ASCII property support.

It also needs this integration change in `flow-server/src/main/java/module-info.java`:

```diff
-    requires transitive java.desktop;
+    requires static transitive java.desktop;
```

The deprecated bean APIs and optional PWA drawing still refer to desktop types at compile time. Making
the requirement `static` permits the runtime to omit the module; retaining `transitive` preserves the
readability of those public API types when desktop is present. The standalone desktop PR does not
contain the JPMS descriptor, so cherry-picking it alone cannot make this requirement optional.

The [combined patch](patches/flow-no-desktop-on-jpms.patch) contains the five PR commits, those conflict
resolutions and the descriptor adjustment, against the exact baseline above. It excludes Maven version
changes. To reproduce the tested combination without manually resolving the conflicts, run in `flow-jpms`:

```sh
git worktree add --detach ../flow-no-desktop 6475a250d038290f14550899cccdf7d4f5dd592a
cd ../flow-no-desktop
git apply /absolute/path/to/vaadin-jpms-examples/01-jetty/patches/flow-no-desktop-on-jpms.patch

mvn -B -q versions:set -DnewVersion=25.4-jpms-no-desktop-SNAPSHOT \
  -DprocessAllModules=true -DgenerateBackupPoms=false
mvn -B -nsu -DskipTests -Dinvoker.skip=true -Dspotless.skip=true \
  -Dcheckstyle.skip=true -Djacoco.skip=true install \
  -pl flow-bom,flow-server,flow-push,flow-client,flow-data,flow-html-components,flow-react,flow-plugins/flow-maven-plugin -am
```

Back in `01-jetty`:

```sh
mvn -B -nsu -Dflow.version=25.4-jpms-no-desktop-SNAPSHOT clean package
jbang RuntimeTools.java build --without-desktop
target/jlink/jetty/run.sh
```

`--without-desktop` selects [`jlink-no-desktop.args`](jlink-no-desktop.args). The helper verifies that
`java.desktop`, `java.datatransfer` and `java.prefs` are absent and that the application module graph
resolves before it creates the archive. Static `jdeps` references to optional desktop APIs are recorded
separately in `build.json`; runtime reflection still needs the browser check.

The equivalent JDK command, after a clean application build, is:

```sh
jlink @jlink-no-desktop.args --strip-debug --no-header-files --no-man-pages \
  --compress=zip-6 --generate-cds-archive --output target/runtime
target/runtime/bin/java \
  --module-path target/modules:target/jpms-example-jetty-1.0-SNAPSHOT.jar \
  --module com.example.jpms.jetty/com.example.jpms.jetty.Main
```

You can also build the combined code with `jbang RuntimeTools.java build` to retain desktop as a control.
To compare uncompressed JDK resources, use `build zip-0` and `build zip-0 --without-desktop` respectively.
Keep the JDK build, compression level, CDS generation and application dependencies the same across each pair.

To return to the default JPMS baseline, run `mvn -B -nsu clean package` without a version override and
`jbang RuntimeTools.java build`. The POM on `main` continues to select `25.4-jpms-SNAPSHOT`.

## Verification and results

Checked on **2026-11-27**, Linux aarch64, Temurin **25+36**, Maven 3.10.0 and Chromium 159.0.8154.6.
Both Flow reactor builds passed with tests skipped. The JPMS baseline passed the browser checks on the
full JDK and its custom runtime, plus the classpath launch and the compiler encapsulation experiment.
The combined build passed the same module-identity, 20 server-round-trip and 20 long-polling push
checks with all three desktop modules absent, for both `zip-6` and `zip-0` images.
This is a smoke check of the small application, not a
replacement for the PRs' regression suites or coverage of every component and optional PWA feature.

As a negative control, building a desktop-free runtime for **#27104 alone** fails the application
module-resolution check with `Module java.desktop not found, required by com.vaadin.flow.server`.
The helper refuses to produce a distribution in that case. This verifies that the baseline cannot
simply be packaged with a shorter JDK module list without the framework changes.

All images use the same JDK, `--strip-debug`, no headers/man pages and generated CDS archives.
Every complete bundle includes the application jar, dependency jars, runtime and launcher. Archives
use gzip level 6. Unpacked figures are logical file sizes; MiB = 1,048,576 bytes.

| Flow code and runtime | JDK modules | Runtime | Complete bundle | tar.gz |
|---|---:|---:|---:|---:|
| #27104, `zip-6` | 23 | 100.47 MiB | 113.02 MiB | 67.13 MiB |
| Combined PRs, desktop retained, `zip-6` (control) | 23 | 100.47 MiB | 113.02 MiB | 67.14 MiB |
| Combined PRs, desktop omitted, `zip-6` | 20 | 85.63 MiB | 98.19 MiB | 56.17 MiB |
| #27104, `zip-0` | 23 | 149.48 MiB | 162.03 MiB | 59.71 MiB |
| Combined PRs, desktop omitted, `zip-0` | 20 | 125.29 MiB | 137.85 MiB | 50.91 MiB |

With the default `zip-6` setting, excluding desktop saves **14.84 MiB (14.8%) of runtime**, about
**13.1% of the complete unpacked bundle**, and **16.3% of the download**. The control with the combined
code but all 23 modules retained has almost the same size as the baseline: the substantial saving
comes from omitting `java.desktop`, `java.datatransfer` and `java.prefs`, not from the rewritten bean
introspection code making Flow's own jars dramatically smaller.

The `zip-0` pair saves 24.18 MiB in the complete installed bundle and produces the smaller download.
Compression trades installed size against transfer size, as in the earlier beta experiment. These are
**artifact-size measurements**; process memory was not remeasured for these PRs. The old beta2 RSS/PSS
tables in [JLINK.md](JLINK.md#results) should not be read as desktop-removal results.

[Raw byte counts, module lists, build arguments and dependency filenames](checks/results/2026-11-27-desktop-sizes.json)
are retained with the example. The working bundles are under `target/jetty-pr-comparison` at the
repository root. To regenerate a report from saved bundles, run from `01-jetty`:

```sh
jbang RuntimeTools.java sizes \
  ../target/jetty-pr-comparison/pr27104-zip6 \
  ../target/jetty-pr-comparison/combined-no-desktop-zip6
```

This writes `target/runtime-sizes.json` and `target/runtime-sizes.md` without starting application
servers or repeating the memory workload. Save any additional builds under their own directory names
before the next `build` command replaces `target/jlink`.
