package com.example.jpms.jetty;

import org.openqa.selenium.WebDriver;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.firefox.FirefoxDriver;
import org.openqa.selenium.firefox.FirefoxOptions;

import com.vaadin.testbench.TestBench;

/** Creates the WebDriver; Selenium Manager downloads the driver if needed. */
final class Browsers {

    private Browsers() {
    }

    static WebDriver create() {
        boolean headless = !"false".equals(System.getProperty("headless"));
        String chromeBinary = System.getProperty("chrome.binary");
        WebDriver driver;
        if ("firefox".equals(System.getProperty("browser"))) {
            FirefoxOptions options = new FirefoxOptions();
            if (headless) {
                options.addArguments("-headless");
            }
            driver = new FirefoxDriver(options);
        } else {
            ChromeOptions options = new ChromeOptions();
            if (headless) {
                options.addArguments("--headless=new");
            }
            if (chromeBinary != null) {
                options.setBinary(chromeBinary);
            }
            driver = new ChromeDriver(options);
        }
        return TestBench.createDriver(driver);
    }
}
