//JAVA 21+
//DEPS tools.jackson.core:jackson-databind:3.1.8

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.file.*;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** JBang packaging and measurement helper; run from 01-jetty. */
public class RuntimeTools {
    static final Path ROOT = Path.of("").toAbsolutePath();
    static final Path JDK = Path.of(System.getProperty("java.home"));
    static final Path LINK = ROOT.resolve("target/jlink");
    static final Path BUNDLE = LINK.resolve("jetty");
    static final ObjectMapper JSON = new ObjectMapper();
    static final List<Process> CHILDREN = new CopyOnWriteArrayList<>();
    static final List<String> FLAGS = List.of("-Xms32m", "-Xmx256m", "-XX:+UseG1GC",
            "-XX:ActiveProcessorCount=2", "-Xshare:on");

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || args[0].equals("--help")) {
            System.out.println("""
                    Run from 01-jetty, after mvn clean package:
                      jbang RuntimeTools.java build [zip-6|zip-0] [--without-desktop]
                      jbang RuntimeTools.java check --baseline-java-home /path/to/jre
                        [--runs 5] [--browser-module /path/to/node_modules/playwright]
                        [--chromium /path/to/chrome]
                      jbang RuntimeTools.java sizes /path/to/saved-jlink-directory [...]
                    Build uses the JDK running JBang. The application needs no JBang at runtime.
                    """);
            return;
        }
        if (!Files.isRegularFile(ROOT.resolve("jlink-modules.args")))
            throw new IllegalArgumentException("Run this helper from 01-jetty");
        for (String name : List.of("JDK_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS"))
            if (!System.getenv().getOrDefault(name, "").isBlank())
                throw new IllegalArgumentException("Unset " + name + " for repeatable measurements");
        Runtime.getRuntime().addShutdownHook(new Thread(() -> CHILDREN.reversed().forEach(RuntimeTools::stop)));
        switch (args[0]) {
            case "build" -> {
                String compression = "zip-6";
                boolean withoutDesktop = false;
                for (int i = 1; i < args.length; i++) {
                    if (args[i].equals("--without-desktop")) withoutDesktop = true;
                    else if (Set.of("zip-0", "zip-6").contains(args[i])) compression = args[i];
                    else throw new IllegalArgumentException("build [zip-6|zip-0] [--without-desktop]");
                }
                build(compression, withoutDesktop);
            }
            case "check" -> check(options(args));
            case "sizes" -> sizes(Arrays.copyOfRange(args, 1, args.length));
            default -> throw new IllegalArgumentException("Unknown command: " + args[0]);
        }
    }

    static void build(String compression, boolean withoutDesktop) throws Exception {
        if (!Set.of("zip-0", "zip-6").contains(compression))
            throw new IllegalArgumentException("Compression must be zip-0 or zip-6");
        Path app = ROOT.resolve("target/jpms-example-jetty-1.0-SNAPSHOT.jar");
        if (!Files.isRegularFile(app)) throw new IllegalStateException("Run mvn clean package first");
        List<Path> jars;
        try (Stream<Path> paths = Files.list(ROOT.resolve("target/modules"))) {
            jars = paths.filter(p -> p.toString().endsWith(".jar")).sorted().toList();
        }
        reset(LINK);
        Files.createDirectories(BUNDLE);
        List<String> analysisCommand = new ArrayList<>(List.of(JDK.resolve("bin/jdeps").toString(),
                "--multi-release", Integer.toString(Runtime.version().feature()), "--ignore-missing-deps",
                "--recursive", "-s", "--module-path", "target/modules"));
        jars.forEach(p -> analysisCommand.add(p.toString()));
        analysisCommand.add(app.toString());
        String analysis = output(analysisCommand);
        Files.writeString(LINK.resolve("jdeps.txt"), analysis);
        String arguments = withoutDesktop ? "jlink-no-desktop.args" : "jlink-modules.args";
        List<String> command = List.of(JDK.resolve("bin/jlink").toString(), "@" + arguments,
                "--strip-debug", "--no-header-files", "--no-man-pages", "--compress=" + compression,
                "--generate-cds-archive", "--output", BUNDLE.resolve("runtime").toString());
        System.out.println(String.join(" ", command));
        System.out.print(output(command));
        List<String> modules = output(List.of(java(BUNDLE.resolve("runtime")), "--list-modules")).lines().toList();
        Set<String> available = new HashSet<>();
        modules.forEach(m -> available.add(m.split("@")[0]));
        Set<String> required = new TreeSet<>();
        Pattern.compile("-> ((?:java|jdk)\\.[\\w.]+)").matcher(analysis).results()
                .forEach(m -> required.add(m.group(1)));
        if (!required.contains("java.base")) throw new IllegalStateException("Check jdeps.txt: no JDK references found");
        Set<String> missing = new TreeSet<>(required);
        missing.removeAll(available);
        // jdeps still sees optional desktop APIs in Flow's deprecated methods
        // and in other libraries. Only this explicit experiment permits them.
        Set<String> optionalDesktop = new TreeSet<>();
        if (withoutDesktop) {
            Set<String> desktopStack = Set.of("java.desktop", "java.datatransfer", "java.prefs");
            if (available.stream().anyMatch(desktopStack::contains))
                throw new IllegalStateException("The runtime still includes desktop modules");
            optionalDesktop.addAll(missing);
            optionalDesktop.retainAll(desktopStack);
            missing.removeAll(desktopStack);
        }
        if (!missing.isEmpty()) throw new IllegalStateException("Update jlink-modules.args for: " + missing);
        Files.copy(app, BUNDLE.resolve("app.jar"));
        copy(ROOT.resolve("target/modules"), BUNDLE.resolve("modules"));
        Path launcher = BUNDLE.resolve("run.sh");
        Files.writeString(launcher, """
                #!/usr/bin/env sh
                set -eu
                cd "$(dirname "$0")"
                exec ./runtime/bin/java "$@" --module-path modules:app.jar \\
                  --module com.example.jpms.jetty/com.example.jpms.jetty.Main
                """);
        if (!launcher.toFile().setExecutable(true, false)) throw new IOException("Cannot make launcher executable");
        // Fail if a required module is absent, before producing a distribution.
        // Runtime reflection still needs the browser checks after this succeeds.
        output(List.of(java(BUNDLE.resolve("runtime")), "--dry-run", "--module-path",
                BUNDLE.resolve("modules") + ":" + BUNDLE.resolve("app.jar"), "--module",
                "com.example.jpms.jetty/com.example.jpms.jetty.Main"));
        writeJson(LINK.resolve("build.json"), Map.of(
                "java_version", output(List.of(java(JDK), "-version")), "jdk", JDK.toString(),
                "jdeps_modules", required, "module_arguments", Files.readString(ROOT.resolve(arguments)),
                "desktop_excluded", withoutDesktop, "optional_desktop_references", optionalDesktop,
                "jlink_command", command, "runtime_modules", modules,
                "unresolved_dependencies", analysis.lines().filter(l -> l.contains("not found")).toList()));
        archive(BUNDLE, LINK.resolve("jetty.tar.gz"));
        System.out.println("Created target/jlink/jetty.tar.gz; start target/jlink/jetty/run.sh (" + modules.size() + " JDK modules)");
    }

    static void check(Map<String, String> options) throws Exception {
        if (!options.containsKey("--baseline-java-home")) throw new IllegalArgumentException("Pass --baseline-java-home");
        Path baselineHome = Path.of(options.get("--baseline-java-home")).toRealPath();
        Path browserModule = Path.of(options.getOrDefault("--browser-module", "target/browser/node_modules/playwright")).toRealPath();
        int count = Integer.parseInt(options.getOrDefault("--runs", "5"));
        if (count < 1) throw new IllegalArgumentException("--runs must be positive");
        String version = output(List.of(java(BUNDLE.resolve("runtime")), "-version"));
        if (!version.equals(output(List.of(java(baselineHome), "-version"))))
            throw new IllegalArgumentException("Use the same vendor and exact Java build for both runtimes");
        Path destination = ROOT.resolve("target/runtime-check");
        if (baselineHome.startsWith(destination)) throw new IllegalArgumentException("Baseline must be outside target/runtime-check");
        reset(destination);
        Path baseline = destination.resolve("baseline/jetty");
        Files.createDirectories(baseline);
        for (String name : List.of("app.jar", "run.sh", "modules")) copy(BUNDLE.resolve(name), baseline.resolve(name));
        copy(baselineHome, baseline.resolve("runtime"));
        Map<String, Path> bundles = new LinkedHashMap<>();
        bundles.put("baseline", baseline);
        bundles.put("jlink", BUNDLE);
        Map<String, Map<String, Object>> sizes = new LinkedHashMap<>();
        for (var entry : bundles.entrySet()) {
            Path compressed = destination.resolve(entry.getKey() + ".tar.gz");
            archive(entry.getValue(), compressed);
            sizes.put(entry.getKey(), Map.of("runtime_bytes", size(entry.getValue().resolve("runtime")),
                    "bundle_bytes", size(entry.getValue()), "tar_gz_bytes", Files.size(compressed),
                    "modules", output(List.of(java(entry.getValue().resolve("runtime")), "--list-modules")).lines().toList()));
        }
        List<Map<String, Object>> runs = new ArrayList<>();
        Map<String, Object> results = new LinkedHashMap<>();
        results.put("system", System.getProperty("os.name") + " " + System.getProperty("os.version") + " " + System.getProperty("os.arch"));
        results.put("java_version", version);
        results.put("recorded_date", LocalDate.now(ZoneOffset.UTC).toString());
        results.put("build", readJson(LINK.resolve("build.json")));
        results.put("baseline_java_home", baselineHome.toString());
        results.put("jvm_flags", FLAGS);
        results.put("method", Map.of("runs_per_runtime", count, "settle_seconds", 10, "samples_per_run", 5,
                "sample_interval_seconds", 1, "round_trips", 20, "pushes", 20));
        results.put("playwright_version", readJson(browserModule.resolve("package.json")).get("version"));
        results.put("sizes", sizes);
        results.put("runs", runs);
        for (int iteration = 1; iteration <= count; iteration++) {
            for (String label : iteration % 2 == 1 ? List.of("baseline", "jlink") : List.of("jlink", "baseline")) {
                int port;
                try (ServerSocket socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
                String url = "http://127.0.0.1:" + port;
                Path ready = destination.resolve(label + "-" + iteration + ".ready.json");
                Process server = null, browser = null;
                try {
                    List<String> command = new ArrayList<>(List.of(bundles.get(label).resolve("run.sh").toString()));
                    command.addAll(FLAGS);
                    command.add("-Dport=" + port);
                    server = start(new ProcessBuilder(command).redirectErrorStream(true)
                            .redirectOutput(destination.resolve(label + "-" + iteration + ".server.log").toFile()));
                    await(() -> serving(url), server);
                    ProcessBuilder browserBuilder = new ProcessBuilder("node", ROOT.resolve("checks/browser.cjs").toString(),
                            browserModule.toString(), url, ready.toString()).redirectErrorStream(true)
                            .redirectOutput(destination.resolve(label + "-" + iteration + ".browser.log").toFile());
                    if (options.containsKey("--chromium")) browserBuilder.environment().put("CHROMIUM_EXECUTABLE", options.get("--chromium"));
                    browser = start(browserBuilder);
                    await(() -> Files.exists(ready), server, browser);
                    Thread.sleep(10_000);
                    List<Map<String, Long>> samples = new ArrayList<>();
                    for (int i = 0; i < 5; i++) {
                        if (!server.isAlive() || !browser.isAlive()) throw new IOException("Process exited during measurement; see logs");
                        samples.add(memory(server.pid()));
                        Thread.sleep(1_000);
                    }
                    browser.getOutputStream().close();
                    if (!browser.waitFor(15, TimeUnit.SECONDS) || browser.exitValue() != 0)
                        throw new IOException("Browser checks failed; see browser log");
                    Map<String, Double> medians = new LinkedHashMap<>();
                    samples.getFirst().keySet().forEach(key -> medians.put(key, median(samples.stream().map(s -> s.get(key).doubleValue()).toList())));
                    runs.add(Map.of("runtime", label, "iteration", iteration, "workload", readJson(ready), "samples", samples, "median", medians));
                    writeJson(destination.resolve("results.json"), results);
                    System.out.println(label + " " + iteration + "/" + count + ": " + medians);
                } finally { stop(browser); stop(server); }
            }
        }
        StringBuilder report = new StringBuilder("# Runtime check\n\n" + count + " fresh JVMs per runtime; 20 round trips and 20 pushes each.\n"
                + "One open session, 10s settling, 5 samples at 1s intervals. Java process only.\n"
                + "Memory: median and range of run medians. MiB = 1,048,576 bytes.\n\nJVM flags: `" + String.join(" ", FLAGS) + "`\n\n"
                + "| Runtime | Runtime MiB | Bundle MiB | tar.gz MiB | RSS median (range) MiB | PSS median (range) MiB |\n"
                + "|---|---:|---:|---:|---:|---:|\n");
        for (String label : bundles.keySet()) {
            Map<String, Object> s = sizes.get(label);
            report.append(String.format(Locale.ROOT, "| %s | %.1f | %.1f | %.1f | %s | %s |%n", label,
                    ((Number)s.get("runtime_bytes")).doubleValue() / 1048576, ((Number)s.get("bundle_bytes")).doubleValue() / 1048576,
                    ((Number)s.get("tar_gz_bytes")).doubleValue() / 1048576, summary(runs, label, "rss_kib"), summary(runs, label, "pss_kib")));
        }
        Files.writeString(destination.resolve("results.md"), report);
        System.out.println(report);
    }

    static Map<String, String> options(String[] args) {
        Map<String, String> options = new HashMap<>();
        for (int i = 1; i < args.length; i += 2) {
            if (!Set.of("--baseline-java-home", "--runs", "--browser-module", "--chromium").contains(args[i]) || i + 1 == args.length)
                throw new IllegalArgumentException("Unknown or incomplete option: " + args[i]);
            options.put(args[i], args[i + 1]);
        }
        return options;
    }

    static void sizes(String[] directories) throws Exception {
        if (directories.length == 0) throw new IllegalArgumentException("Pass saved jlink directories containing jetty/ and jetty.tar.gz");
        List<Map<String, Object>> rows = new ArrayList<>();
        StringBuilder report = new StringBuilder("# Saved runtime sizes\n\nMiB = 1,048,576 bytes. Logical file sizes, including symlinks as links.\n\n"
                + "| Variant | JDK modules | Runtime MiB | Complete bundle MiB | tar.gz MiB |\n"
                + "|---|---:|---:|---:|---:|\n");
        for (String directory : directories) {
            Path saved = Path.of(directory).toRealPath();
            Path bundle = saved.resolve("jetty");
            List<String> modules = output(List.of(java(bundle.resolve("runtime")), "--list-modules")).lines().toList();
            long runtime = size(bundle.resolve("runtime")), total = size(bundle), archive = Files.size(saved.resolve("jetty.tar.gz"));
            List<String> dependencies;
            try (Stream<Path> jars = Files.list(bundle.resolve("modules"))) {
                dependencies = jars.map(p -> p.getFileName().toString()).sorted().toList();
            }
            rows.add(Map.of("variant", saved.getFileName().toString(), "runtime_bytes", runtime,
                    "bundle_bytes", total, "tar_gz_bytes", archive, "runtime_modules", modules,
                    "build", readJson(saved.resolve("build.json")), "dependencies", dependencies));
            report.append(String.format(Locale.ROOT, "| %s | %d | %.2f | %.2f | %.2f |%n",
                    saved.getFileName(), modules.size(), runtime / 1048576.0, total / 1048576.0, archive / 1048576.0));
        }
        writeJson(ROOT.resolve("target/runtime-sizes.json"), Map.of("recorded_date", LocalDate.now(ZoneOffset.UTC).toString(),
                "system", System.getProperty("os.name") + " " + System.getProperty("os.arch"), "variants", rows));
        Files.writeString(ROOT.resolve("target/runtime-sizes.md"), report);
        System.out.println(report);
        System.out.println("Saved target/runtime-sizes.json and target/runtime-sizes.md");
    }

    static String java(Path home) { return home.resolve("bin/java").toString(); }
    static Process start(ProcessBuilder builder) throws IOException {
        Process process = builder.start(); CHILDREN.add(process); return process;
    }
    static String output(List<String> command) throws Exception {
        Process process = start(new ProcessBuilder(command).redirectErrorStream(true));
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        if (process.waitFor() != 0) throw new IOException(command + "\n" + output);
        return output;
    }
    static void stop(Process process) {
        if (process == null || !process.isAlive()) return;
        process.destroy();
        try {
            if (!process.waitFor(10, TimeUnit.SECONDS)) { process.descendants().forEach(ProcessHandle::destroyForcibly); process.destroyForcibly(); process.waitFor(); }
        } catch (InterruptedException e) { process.destroyForcibly(); Thread.currentThread().interrupt(); }
    }
    static void await(BooleanSupplier condition, Process... processes) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!condition.getAsBoolean()) {
            if (Arrays.stream(processes).anyMatch(p -> !p.isAlive()) || System.nanoTime() > deadline)
                throw new IOException("Readiness failed; see target/runtime-check/*.log");
            Thread.sleep(100);
        }
    }
    static boolean serving(String url) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
            connection.setConnectTimeout(1000); connection.setReadTimeout(1000);
            return connection.getResponseCode() == 200;
        } catch (IOException e) { return false; }
        finally { if (connection != null) connection.disconnect(); }
    }
    static Map<String, Long> memory(long pid) throws Exception {
        Map<String, Long> sample = new LinkedHashMap<>();
        sample.put("rss_kib", Long.parseLong(output(List.of("ps", "-o", "rss=", "-p", Long.toString(pid))).trim()));
        Path rollup = Path.of("/proc/" + pid + "/smaps_rollup");
        if (Files.exists(rollup)) for (String line : Files.readAllLines(rollup))
            if (line.startsWith("Pss:")) sample.put("pss_kib", Long.parseLong(line.trim().split("\\s+")[1]));
        return sample;
    }
    static double median(List<Double> values) {
        List<Double> sorted = values.stream().sorted().toList();
        return (sorted.get((sorted.size() - 1) / 2) + sorted.get(sorted.size() / 2)) / 2;
    }
    static String summary(List<Map<String, Object>> runs, String label, String key) {
        List<Double> values = runs.stream().filter(r -> r.get("runtime").equals(label))
                .map(r -> ((Map<?, ?>) r.get("median")).get(key)).filter(Objects::nonNull)
                .map(n -> ((Number)n).doubleValue() / 1024).sorted().toList();
        return values.isEmpty() ? "n/a" : String.format(Locale.ROOT, "%.1f (%.1f–%.1f)", median(values), values.getFirst(), values.getLast());
    }
    static void reset(Path path) throws IOException {
        if (Files.exists(path)) try (Stream<Path> paths = Files.walk(path)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
        }
        Files.createDirectories(path);
    }
    static void copy(Path source, Path target) throws IOException {
        try (Stream<Path> paths = Files.walk(source)) {
            for (Path p : paths.toList()) {
                Path dest = target.resolve(source.relativize(p));
                if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) Files.createDirectories(dest);
                else Files.copy(p, dest, LinkOption.NOFOLLOW_LINKS, StandardCopyOption.COPY_ATTRIBUTES);
            }
        }
    }
    static long size(Path path) throws IOException {
        long bytes = 0;
        try (Stream<Path> paths = Files.walk(path)) {
            for (Path p : paths.toList()) if (!Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS))
                bytes += (long)Files.getAttribute(p, "basic:size", LinkOption.NOFOLLOW_LINKS);
        }
        return bytes;
    }
    static void archive(Path bundle, Path destination) throws Exception {
        // Standard macOS/Linux tools; identical gzip level for both bundles.
        List<Process> processes = ProcessBuilder.startPipeline(List.of(
                new ProcessBuilder("tar", "-cf", "-", "-C", bundle.getParent().toString(), bundle.getFileName().toString()).redirectError(ProcessBuilder.Redirect.INHERIT),
                new ProcessBuilder("gzip", "-6", "-c").redirectError(ProcessBuilder.Redirect.INHERIT).redirectOutput(destination.toFile())));
        CHILDREN.addAll(processes);
        for (Process p : processes) if (p.waitFor() != 0) throw new IOException("Archive creation failed");
    }
    static Map<String, Object> readJson(Path path) throws IOException {
        return JSON.readValue(Files.readString(path), new TypeReference<Map<String, Object>>() {});
    }
    static void writeJson(Path path, Object value) throws IOException {
        Files.writeString(path, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(value) + "\n");
    }
}
