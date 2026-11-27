package com.example.jpms.jetty;

import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.WebDriver;

import com.vaadin.testbench.AbstractBrowserTestBase;

/**
 * End-to-end TestBench test. Starts the packaged application exactly like
 * run.sh, as a named module from the module path, in a separate JVM, and
 * drives it with a real browser. Run with mvn verify. Browser:
 * -Dbrowser=chrome (default) or firefox, -Dheadless=false to watch.
 */
class ModulesViewIT extends AbstractBrowserTestBase {

    private static Process server;
    private static int port;
    private WebDriver driver;

    @BeforeAll
    static void startServer() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String modulePath = "target/modules" + File.pathSeparator
                + System.getProperty("app.jar");
        server = new ProcessBuilder(java, "-Dport=" + port, "-p", modulePath, "-m",
                "com.example.jpms.jetty/com.example.jpms.jetty.Main")
                .inheritIO().start();
        waitForServer();
    }

    private static void waitForServer() throws InterruptedException {
        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder(URI.create(url())).build();
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (System.nanoTime() < deadline) {
            if (!server.isAlive()) {
                throw new IllegalStateException("The application exited with code " + server.exitValue());
            }
            try {
                if (client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 200) {
                    return;
                }
            } catch (IOException notYetListening) {
                // retry
            }
            Thread.sleep(250);
        }
        throw new IllegalStateException("The application did not start in 60 seconds");
    }

    private static String url() {
        return "http://localhost:" + port + "/";
    }

    @AfterAll
    static void stopServer() {
        if (server != null) {
            server.destroy();
        }
    }

    @BeforeEach
    void openBrowser() {
        driver = Browsers.create();
        driver.get(url());
    }

    @AfterEach
    void closeBrowser() {
        driver.quit();
    }

    @Override
    public WebDriver getDriver() {
        return driver;
    }

    @Test
    void runsAsNamedModule() {
        String modules = $("ul").id("modules").getText();
        Assertions.assertTrue(modules.contains("ModulesView → com.example.jpms.jetty (explicit)"), modules);
        Assertions.assertTrue(modules.contains("Route → com.vaadin.flow.server"), modules);
    }

    @Test
    void serverRoundTrip() {
        $("button").id("round-trip").click();
        waitUntil(d -> "Clicked".equals($("p").id("result").getText()));
    }

    @Test
    void pushFromThread() {
        $("button").id("push").click();
        waitUntil(d -> "Pushed".equals($("p").id("result").getText()));
    }
}
