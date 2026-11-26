#!/usr/bin/env python3
"""Compare the jlink bundle with the same application on a supplied full JRE/JDK."""

import argparse
import datetime
import json
import os
from pathlib import Path
import platform
import shutil
import socket
import statistics
import subprocess
import tarfile
import time
import urllib.error
import urllib.request

# Reuse the image builder's command-output helper.
import jlink as builder

ROOT = Path(__file__).resolve().parent


def size(path):
    # Logical bytes, not filesystem blocks; symlinks count as links, not copies.
    return sum(p.lstat().st_size for p in path.rglob("*") if p.is_file() or p.is_symlink())


def memory(pid):
    result = {"rss_kib": int(builder.output(["ps", "-o", "rss=", "-p", str(pid)]).strip())}
    rollup = Path(f"/proc/{pid}/smaps_rollup")
    if rollup.exists():
        for line in rollup.read_text().splitlines():
            if line.startswith("Pss:"):
                result["pss_kib"] = int(line.split()[1])
    return result


def wait_for(condition, processes, timeout=60):
    deadline = time.monotonic() + timeout
    while not condition():
        if any(p.poll() is not None for p in processes):
            raise RuntimeError("a process exited early; see target/runtime-check/*.log")
        if time.monotonic() >= deadline:
            raise TimeoutError("readiness timed out; see target/runtime-check/*.log")
        time.sleep(0.1)


def stop(process):
    if process is not None and process.poll() is None:
        process.terminate()
        try:
            process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline-java-home", type=Path, required=True, help="same vendor/version as the jlink JDK")
    parser.add_argument("--runs", type=int, default=5, help="fresh JVMs per runtime, default 5")
    parser.add_argument("--browser-module", type=Path, default=ROOT / "target/browser/node_modules/playwright")
    parser.add_argument("--chromium", help="optional existing Chromium executable")
    args = parser.parse_args()
    if args.runs < 1:
        parser.error("--runs must be positive")
    for name in ("JDK_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS"):
        if os.environ.get(name):
            parser.error(f"unset {name} to keep JVM settings identical")
    custom = ROOT / "target/jlink/jetty"
    baseline_home = args.baseline_java_home.resolve()
    if not (baseline_home / "bin/java").is_file():
        parser.error("--baseline-java-home must contain bin/java")
    if not (custom / "runtime/bin/java").is_file():
        parser.error("run python3 jlink.py first")
    versions = {"jlink": builder.output([str(custom / "runtime/bin/java"), "-version"]),
                "baseline": builder.output([str(baseline_home / "bin/java"), "-version"])}
    if versions["jlink"] != versions["baseline"]:
        parser.error("runtime versions differ; use the same vendor and Java build for this comparison")
    if not args.browser_module.is_dir():
        parser.error("install Playwright under target/browser or pass --browser-module")
    destination = ROOT / "target/runtime-check"
    if destination.exists():
        shutil.rmtree(destination)
    destination.mkdir()
    baseline = destination / "baseline"
    baseline.mkdir()
    for name in ("app.jar", "run.sh"):
        shutil.copy2(custom / name, baseline / name)
    shutil.copytree(custom / "modules", baseline / "modules")
    shutil.copytree(baseline_home, baseline / "runtime", symlinks=True)
    bundles = {"baseline": baseline, "jlink": custom}
    sizes = {}
    for label, bundle in bundles.items():
        archive_path = destination / f"{label}.tar.gz"
        with tarfile.open(archive_path, "w:gz", compresslevel=6) as archive:
            archive.add(bundle, arcname="jetty")
        sizes[label] = {"runtime_bytes": size(bundle / "runtime"), "bundle_bytes": size(bundle),
                        "tar_gz_bytes": archive_path.stat().st_size,
                        "modules": builder.output([str(bundle / "runtime/bin/java"), "--list-modules"]).splitlines()}
    # Fixed heap limits, collector, CPU count and CDS on both sides. No forced GC.
    flags = ["-Xms32m", "-Xmx256m", "-XX:+UseG1GC", "-XX:ActiveProcessorCount=2", "-Xshare:on"]
    results = {"system": platform.platform(), "java_version": versions["baseline"],
               "recorded_date": datetime.datetime.now(datetime.timezone.utc).date().isoformat(),
               "build": json.loads((ROOT / "target/jlink/build.json").read_text()),
               "baseline_java_home": str(baseline_home), "jvm_flags": flags,
               "method": {"runs_per_runtime": args.runs, "settle_seconds": 10,
                          "samples_per_run": 5, "sample_interval_seconds": 1,
                          "round_trips": 20, "pushes": 20},
               "playwright_version": json.loads((args.browser_module / "package.json").read_text())["version"],
               "sizes": sizes, "runs": []}
    for iteration in range(args.runs):
        # Alternate order to reduce systematic warm-cache/order effects.
        order = ("baseline", "jlink") if iteration % 2 == 0 else ("jlink", "baseline")
        for label in order:
            with socket.socket() as listener:
                listener.bind(("127.0.0.1", 0))
                port = listener.getsockname()[1]
            url = f"http://127.0.0.1:{port}"
            ready = destination / f"{label}-{iteration}.ready.json"
            server = browser = None
            bundle = bundles[label]
            with (destination / f"{label}-{iteration}.server.log").open("w") as server_log, \
                 (destination / f"{label}-{iteration}.browser.log").open("w") as browser_log:
                try:
                    server = subprocess.Popen([str(bundle / "run.sh"), *flags, f"-Dport={port}"],
                                              stdout=server_log, stderr=subprocess.STDOUT)

                    def serving():
                        try:
                            with urllib.request.urlopen(url, timeout=1) as response:
                                return response.status == 200
                        except (OSError, urllib.error.URLError):
                            return False

                    wait_for(serving, [server])
                    env = dict(os.environ)
                    if args.chromium:
                        env["CHROMIUM_EXECUTABLE"] = args.chromium
                    browser = subprocess.Popen(["node", str(ROOT / "checks/browser.cjs"),
                                                str(args.browser_module.resolve()), url, str(ready)],
                                               env=env, stdin=subprocess.PIPE,
                                               stdout=browser_log, stderr=subprocess.STDOUT)
                    wait_for(ready.exists, [server, browser])
                    # Keep one warmed session open, settle 10s, then sample 5s.
                    time.sleep(10)
                    samples = []
                    for _ in range(5):
                        if server.poll() is not None or browser.poll() is not None:
                            raise RuntimeError("process exited during measurement")
                        samples.append(memory(server.pid))
                        time.sleep(1)
                    browser.stdin.close()
                    if browser.wait(timeout=15) != 0:
                        raise RuntimeError("browser checks failed; see browser log")
                    record = {"runtime": label, "iteration": iteration + 1,
                              "workload": json.loads(ready.read_text()), "samples": samples,
                              "median": {key: statistics.median(s[key] for s in samples) for key in samples[0]}}
                    results["runs"].append(record)
                    (destination / "results.json").write_text(json.dumps(results, indent=2) + "\n")
                    print(f"{label} {iteration + 1}/{args.runs}: {record['median']}", flush=True)
                finally:
                    stop(browser)
                    stop(server)
    lines = ["# Runtime check", "", "MiB = 1,048,576 bytes. Memory is the Java process only.",
             f"{args.runs} fresh JVMs per runtime; 20 round trips and 20 pushes per JVM;",
             "one open session, 10s settling, 5 samples at 1s intervals. Medians of run medians and their ranges.",
             "", "JVM flags: `" + " ".join(flags) + "`", "",
             "| Runtime | Runtime MiB | Bundle MiB | tar.gz MiB | RSS median (range) MiB | PSS median (range) MiB |",
             "|---|---:|---:|---:|---:|---:|"]
    for label in bundles:
        runs = [r["median"] for r in results["runs"] if r["runtime"] == label]

        def summary(key):
            if key not in runs[0]:
                return "n/a"
            values = [r[key] / 1024 for r in runs]
            return f"{statistics.median(values):.1f} ({min(values):.1f}–{max(values):.1f})"

        s = sizes[label]
        lines.append(f"| {label} | {s['runtime_bytes'] / 2**20:.1f} | {s['bundle_bytes'] / 2**20:.1f} | "
                     f"{s['tar_gz_bytes'] / 2**20:.1f} | {summary('rss_kib')} | {summary('pss_kib')} |")
    report = "\n".join(lines) + "\n"
    (destination / "results.md").write_text(report)
    print(report)
    print(f"Raw samples, sizes and logs: {destination}")


if __name__ == "__main__":
    main()
