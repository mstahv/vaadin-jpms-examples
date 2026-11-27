# Your first Vaadin application on the module path

This example runs a small Vaadin view in embedded Jetty. The application is a **named Java module**:
Java reads its `module-info.java` declaration and enforces the boundaries it describes. You can click
a button, receive a push update, and see which modules the JVM actually loaded.

It is the standalone adaptation of
[Flow's `flow-tests/test-jpms` example on `feature/jpms`](https://github.com/vaadin/flow/tree/77e7f7b09da7016deabccf359a579c64fb5430dd/flow-tests/test-jpms),
under the repository's [Apache 2.0 license](../LICENSE). On `main`, the application uses the locally
built **`25.4-jpms-SNAPSHOT` Flow artifacts with explicit module descriptors**. Install those first;
the application then builds independently of Flow's reactor and the other examples. The
`test/vaadin-25.4.0-beta3` branch contains the alternative experiment with published automatic modules.

## 1. Build and open the application

You need a **JDK 21 or newer**, **Maven 3.9 or newer**, a browser, and internet access for the first build.
The instructions use Bash on macOS or Linux. Use JDK 25 for the local Flow build and runtime comparison.
The [Flow build instructions](FLOW-BUILDS.md) record the PR revisions and commands used for this example.
Vaadin's frontend plugin downloads Node.js if needed; you do not have to run npm yourself.

First install the Flow snapshots as described in [FLOW-BUILDS.md](FLOW-BUILDS.md). Then, starting at
the root of this repository:

```sh
java -version
mvn -version
cd 01-jetty
./run.sh
```

Both version commands should report a suitable JDK; set `JAVA_HOME` and put its `bin` directory on
`PATH` if they disagree. The first build can take several minutes while Maven and the frontend build
download dependencies. The script builds the production frontend, packages the Java code, copies the
dependency jars, and starts the server. It keeps running until you press **Ctrl+C**.

Open **http://localhost:8080**. You should see these entries, prefixed by the corresponding class name:

```text
com.example.jpms.jetty (explicit)
com.vaadin.flow.server (explicit)
com.vaadin.flow.component.html (explicit)
com.vaadin.flow.component.react (explicit)
tools.jackson.databind (explicit)
```

Click **Server round trip**: the result becomes `Clicked`. Click **Push from a thread**: it becomes
`Pushed`. Push uses long polling, so this example does not need a WebSocket server configuration.
These clicks verify that the browser and Java server communicate; the module list verifies the JPMS setup.

If port 8080 is busy, stop the other example or use the manual launch below with `-Dport=8081`, then
open http://localhost:8081. The full build log is available by running `mvn clean package` without `-q`.

## 2. What actually starts the named module?

Stop the server with Ctrl+C. All commands below run **inside `01-jetty`**.
The script is just a build followed by this launch; you can run the steps separately:

```sh
mvn clean package
java --module-path target/modules:target/jpms-example-jetty-1.0-SNAPSHOT.jar \
  --module com.example.jpms.jetty/com.example.jpms.jetty.Main
```

`target/modules` contains the dependency jars. The other path is our application jar.
`--module-path` (short form `-p`) tells Java where to find modules. `--module` (`-m`) names the module
to start and, after the slash, its main class. Maven downloads and packages the dependencies;
**Java's module system decides which modules are resolved and which packages code may access**.
A Maven dependency alone does not grant an explicit module access to another module's classes.

To change the port, put `-Dport=8081` immediately after `java`. To see Java's module resolution,
add `--show-module-resolution` before `--module-path`. Neither change needs a rebuild.
Use `mvn clean package` after source or dependency changes: `clean` also prevents older dependency jars
from being left beside their replacements in `target/modules`.

## 3. Read the four small Java files

| File | Job |
|---|---|
| [`module-info.java`](src/main/java/module-info.java) | Names the module, declares what it reads, and grants Flow reflective access to the application's package. |
| [`Main.java`](src/main/java/com/example/jpms/jetty/Main.java) | Starts Jetty and enables discovery of the servlet initializer and Vaadin classes in the jars. |
| [`ModulesView.java`](src/main/java/com/example/jpms/jetty/ModulesView.java) | Defines the route, displays module information, and handles the two buttons. |
| [`AppShell.java`](src/main/java/com/example/jpms/jetty/AppShell.java) | Enables long-polling push. |

The important lines in the descriptor are:

```java
module com.example.jpms.jetty {
    requires com.vaadin.flow.server;
    requires com.vaadin.flow.component.html;
    requires com.vaadin.flow.component.react;

    requires org.eclipse.jetty.server;
    requires org.eclipse.jetty.ee11.webapp;
    requires org.eclipse.jetty.ee11.annotations;

    opens com.example.jpms.jetty to com.vaadin.flow.server;
}
```

- **`requires`** says that this module reads another module. Names here are Java module names,
  not Maven artifact IDs. The view uses Flow, HTML components, React and Jackson classes; the launcher
  uses Jetty. `java.base`, which contains classes such as `String`, is required implicitly.
- **Flow's transitive requirements** make Jackson and jsoup readable to this application and resolve
  them at runtime. The application no longer has to list those requirements itself, as it did with
  the published beta jars. Merely copying a jar into `target/modules` does not declare that dependency.
- **`opens ... to com.vaadin.flow.server`** lets Flow use reflection in this application's package,
  for example to create the view. It grants that access to Flow without opening the package to everyone.
- There is **no `exports`**. Other modules cannot use this application's public classes as an API.
  A class being `public` is not enough to make it accessible across module boundaries. `exports`
  would expose a package for ordinary Java access; `opens` serves a different purpose, reflection.

The view deliberately refers to React and Jackson classes only to display their module identities.
It does not contain a React widget. The HTML buttons keep the UI itself small.

## 4. See the boundary reject an accidental dependency

Here is a concrete benefit: another piece of Java code cannot quietly start depending on our internal
view class just because its jar is available. This experiment writes only into `target`, which the next
clean build removes. Stop the server first and keep the built jars from step 1 or 2.

```sh
mkdir -p target/probe
cat > target/probe/Probe.java <<'EOF'
import com.example.jpms.jetty.ModulesView;

class Probe {
    public static void main(String[] args) {
        System.out.println(ModulesView.class.getName());
    }
}
EOF

javac --module-path target/modules:target/jpms-example-jetty-1.0-SNAPSHOT.jar \
  --add-modules com.example.jpms.jetty \
  -d target/probe target/probe/Probe.java
```

**This compilation is supposed to fail.** The diagnostic says that `com.example.jpms.jetty` is not
visible because the module does not export it. `--add-modules` makes the application module available
to the probe, so the error demonstrates its boundary, not a missing jar. Flow can still instantiate
the view through the targeted `opens` declaration.

Now compile the exact same probe with the jars on the **class path**:

```sh
javac -cp 'target/modules/*:target/jpms-example-jetty-1.0-SNAPSHOT.jar' \
  -d target/probe target/probe/Probe.java
```

This succeeds. On the class path, the application jar's module descriptor is ignored and its public
view class is accessible. The difference gives a team a way to enforce which packages form its API,
instead of relying only on a naming convention such as `internal`.

## 5. Run the same application on the class path

With the module-path server stopped, launch the same built jars this way:

```sh
java -cp 'target/modules/*:target/jpms-example-jetty-1.0-SNAPSHOT.jar' \
  com.example.jpms.jetty.Main
```

Open http://localhost:8080 in a **fresh browser tab**. All five listed classes now say `unnamed module`,
and the explanatory text changes. Both buttons still work. JPMS is about Java dependencies and access
boundaries, so it need not change the application's visible features. Stop this server with Ctrl+C and
use the module-path command in step 2 to return to the original setup.

## 6. Bundle a Java runtime with jlink

You can also run this application with a trimmed Java runtime. Use the JDK's own `jlink` tool,
from inside `01-jetty`:

```sh
mvn clean package
jlink @jlink-modules.args --strip-debug --no-header-files --no-man-pages \
  --compress=zip-6 --generate-cds-archive --output target/runtime
target/runtime/bin/java \
  --module-path target/modules:target/jpms-example-jetty-1.0-SNAPSHOT.jar \
  --module com.example.jpms.jetty/com.example.jpms.jetty.Main
```

Open http://localhost:8080 and try both buttons as before. The argument file lists the JDK modules
to include. Java, jlink and Maven should use the same JDK. Build for the target OS and CPU architecture.

This is **a jlink-built JDK runtime plus the existing module-path jars**. Flow is explicit here, but
some dependencies remain automatic; the application jars stay outside the runtime image.
See the [jlink walkthrough and measurements](JLINK.md) for the
packaging details, full-JRE comparison, memory check and the limits of this approach. Its optional
[JBang](https://www.jbang.dev/) helper assembles a distribution with its runtime and repeats the measurements:

```sh
jbang RuntimeTools.java build
target/jlink/jetty/run.sh
```

This branch exercises [explicit Flow modules and runtime fixes (#27104)](https://github.com/vaadin/flow/pull/27104).
The [desktop-removal comparison](FLOW-BUILDS.md) adds
[#26837](https://github.com/vaadin/flow/pull/26837) on top, keeping the two artifact sets separate.
Together these changes simplify application configuration and allow smaller runtime distributions.

## 7. Run the tests

```sh
mvn verify
```

`mvn test` runs `ModulesViewTest`, a browserless test of the view. `mvn verify` also runs
`ModulesViewIT`: it starts the packaged application like `run.sh`, as a named module from the module
path, in its own JVM, and uses TestBench to check the module list, the server round trip and push.
Choose the browser with `-Dbrowser=chrome` (default) or `-Dbrowser=firefox`, and add `-Dheadless=false`
to watch. TestBench needs a Vaadin license.

The tests themselves are compiled and run on the **class path**: `pom.xml` sets `useModulePath` to
`false` for `maven-compiler-plugin`'s test compilation, Surefire and Failsafe. On the module path,
browserless-test's testers would split packages with the component jars, because they live in the
components' own packages (`com.vaadin.flow.component.textfield.TextFieldTester` and so on). The
application runs on the module path in the end-to-end test, so this setting doesn't hide module
problems at run time.

## What do we gain, and what remains unfinished?

**Useful today:** this application has an explicit dependency declaration, a private implementation
package, and a narrow reflective opening for Flow. Missing required modules fail at module resolution
before the server starts. The compiler catches access to non-exported packages, as the probe shows.
These checks become more useful when an application is divided into multiple modules with deliberate APIs;
this small example demonstrates the mechanism with one application module.

**Useful framework support:** Flow's explicit descriptors supply the dependency graph and service
declarations that the automatic beta modules lack. These Flow modules are deliberately open for
framework reflection; that is different from the application's narrowly targeted `opens`. A stable
`Automatic-Module-Name` alone supplies neither explicit requirements nor such access declarations.

**Separate questions:** runtime size and process memory are measured in the [jlink experiment](JLINK.md).
Module boundaries alone do not promise faster startup, lower memory use, or a security sandbox.
Automatic modules cannot be used directly as inputs to `jlink`; the experiment links only JDK modules
and keeps the library jars alongside them. This Jetty launch also does not exercise the separate class-loader
and module-layer arrangements that expose failures in Vidocq and Quarkus. Successful clicks here do not
mean that Quarkus's jlink image works. See the [Quarkus example](../04-quarkus/README.md).
PR #27104 already selects the named Atmosphere release; no beta-only override profile is needed here.

For the underlying Java rules, see the JDK documentation for
[module declarations](https://docs.oracle.com/javase/specs/jls/se25/html/jls-7.html#jls-7.7),
[automatic module names](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/module/ModuleFinder.html#of(java.nio.file.Path...)),
and the [Java launcher](https://docs.oracle.com/en/java/javase/25/docs/specs/man/java.html).
