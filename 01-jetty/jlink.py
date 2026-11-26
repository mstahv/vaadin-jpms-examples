#!/usr/bin/env python3
"""Bundle the unchanged module-path application with a custom JDK runtime."""

import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tarfile


ROOT = Path(__file__).resolve().parent
APP_JAR = "jpms-example-jetty-1.0-SNAPSHOT.jar"
MAIN = "com.example.jpms.jetty/com.example.jpms.jetty.Main"


def output(command):
    return subprocess.check_output(command, text=True, stderr=subprocess.STDOUT)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", default=os.environ.get("JAVA_HOME"))
    parser.add_argument("--skip-build", action="store_true", help="reuse an existing Maven package")
    parser.add_argument("--compress", choices=("zip-0", "zip-6"), default="zip-6",
                        help="JDK resource compression, default zip-6; compare zip-0 separately")
    args = parser.parse_args()
    if not args.java_home:
        parser.error("set JAVA_HOME to a JDK or pass --java-home")
    jdk = Path(args.java_home).resolve()
    for tool in ("java", "jdeps", "jlink"):
        if not (jdk / "bin" / tool).is_file():
            parser.error(f"missing JDK tool: {jdk / 'bin' / tool}")
    # Injected JVM options would also affect jdeps, jlink and the measurement.
    for name in ("JDK_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS"):
        if os.environ.get(name):
            parser.error(f"unset {name} for a reproducible build")
    os.chdir(ROOT)
    if not args.skip_build:
        env = dict(os.environ, JAVA_HOME=str(jdk), PATH=str(jdk / "bin") + os.pathsep + os.environ["PATH"])
        subprocess.run(["mvn", "-B", "clean", "package"], env=env, check=True)
    app = ROOT / "target" / APP_JAR
    jars = sorted((ROOT / "target/modules").glob("*.jar"))
    if not app.is_file() or not jars:
        parser.error("application jars are missing; run without --skip-build")

    destination = ROOT / "target/jlink"
    if destination.exists():
        shutil.rmtree(destination)
    destination.mkdir()
    version = output([str(jdk / "bin/java"), "-version"])
    major = re.search(r'version "(\d+)', version).group(1)
    # Analyze every jar, including automatic modules, rather than only the
    # application's direct imports. Keep unresolved optional dependencies visible.
    analysis = output([str(jdk / "bin/jdeps"), "--multi-release", major,
                       "--ignore-missing-deps", "--recursive", "-s",
                       "--module-path", str(ROOT / "target/modules"),
                       *map(str, jars), str(app)])
    (destination / "jdeps.txt").write_text(analysis)
    modules = set(re.findall(r"-> ((?:java|jdk)\.[\w.]+)", analysis))
    if "java.base" not in modules:
        raise RuntimeError("jdeps did not report Java modules; inspect target/jlink/jdeps.txt")
    available = {line.split("@")[0] for line in output([str(jdk / "bin/java"), "--list-modules"]).splitlines()}
    # Reflection and service loading are not fully described by static analysis.
    # Retain locales, charsets, ZIP/JNDI providers, management and compatibility
    # APIs. The EC provider is a separate module on the JDK versions tested here.
    extras = {"jdk.localedata", "jdk.charsets", "jdk.zipfs", "jdk.unsupported",
              "jdk.management", "jdk.naming.dns", "jdk.naming.rmi", "jdk.crypto.ec"} & available
    roots = sorted(modules | extras)
    bundle = destination / "jetty"
    bundle.mkdir()
    command = [str(jdk / "bin/jlink"), "--add-modules", ",".join(roots),
               "--strip-debug", "--no-header-files", "--no-man-pages",
               f"--compress={args.compress}", "--generate-cds-archive",
               "--output", str(bundle / "runtime")]
    subprocess.run(command, check=True)
    shutil.copy2(app, bundle / "app.jar")
    shutil.copytree(ROOT / "target/modules", bundle / "modules")
    launcher = bundle / "run.sh"
    launcher.write_text('#!/usr/bin/env sh\nset -eu\n'
                        'cd "$(dirname "$0")"\n'
                        'exec ./runtime/bin/java "$@" --module-path modules:app.jar \\\n'
                        f'  --module {MAIN}\n')
    launcher.chmod(0o755)
    runtime_modules = output([str(bundle / "runtime/bin/java"), "--list-modules"])
    (destination / "build.json").write_text(json.dumps({
        "java_version": version, "jdk": str(jdk), "jdeps_modules": sorted(modules),
        "extra_modules": sorted(extras), "jlink_command": command,
        "runtime_modules": runtime_modules.splitlines(),
        "unresolved_dependencies": [line for line in analysis.splitlines() if "not found" in line],
    }, indent=2) + "\n")
    with tarfile.open(destination / "jetty.tar.gz", "w:gz", compresslevel=6) as archive:
        archive.add(bundle, arcname="jetty")
    print(f"\nCreated {bundle} and {destination / 'jetty.tar.gz'}")
    print(f"Runtime: {len(runtime_modules.splitlines())} modules. Start with target/jlink/jetty/run.sh")
    print("This links JDK modules only; the application and dependencies remain unchanged jars.")


if __name__ == "__main__":
    main()
