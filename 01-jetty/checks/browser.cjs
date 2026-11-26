// A single browser session stays open while the Python harness samples the JVM.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const { chromium } = require(process.argv[2]);

(async () => {
    const browser = await chromium.launch({
        headless: true,
        ...(process.env.CHROMIUM_EXECUTABLE ? { executablePath: process.env.CHROMIUM_EXECUTABLE } : {})
    });
    process.once('SIGTERM', async () => { await browser.close(); process.exit(1); });
    try {
        const page = await browser.newPage();
        const errors = [];
        page.on('pageerror', error => errors.push(error.message));
        page.on('response', response => {
            if (response.status() >= 400) errors.push(`${response.status()} ${response.url()}`);
        });
        const response = await page.goto(process.argv[3], { waitUntil: 'domcontentloaded' });
        assert.equal(response.status(), 200);
        await page.locator('#round-trip').waitFor();
        assert.deepEqual(await page.locator('#modules li').allTextContents(), [
            'ModulesView → com.example.jpms.jetty (explicit)',
            'Route → com.vaadin.flow.server (automatic)',
            'Div → com.vaadin.flow.component.html (automatic)',
            'ReactAdapterComponent → com.vaadin.flow.component.react (automatic)',
            'JsonNode → tools.jackson.databind (explicit)'
        ]);
        for (let i = 0; i < 20; i++) {
            await page.locator('#round-trip').click();
            await page.waitForFunction(() => document.querySelector('#result')?.textContent === 'Clicked');
            await page.locator('#push').click();
            await page.waitForFunction(() => document.querySelector('#result')?.textContent === 'Pushed');
        }
        assert.deepEqual(errors, []);
        fs.writeFileSync(process.argv[4], JSON.stringify({ roundTrips: 20, pushes: 20,
            chromiumVersion: browser.version() }));
        // Closing stdin releases the browser after the last memory sample.
        await new Promise(resolve => { process.stdin.on('end', resolve); process.stdin.resume(); });
        assert.deepEqual(errors, []);
    } finally {
        await browser.close();
    }
})().catch(error => { console.error(error); process.exitCode = 1; });
