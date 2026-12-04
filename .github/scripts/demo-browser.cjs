const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const { chromium } = require("playwright");

async function verifyDemo() {
  const password = readFileSync(".env", "utf8").match(/^BOOTSTRAP_ADMIN_PASSWORD=(.+)$/m)?.[1];
  assert.ok(password, "Generate the demo credentials first");
  const browser = await chromium.launch({ executablePath: process.env.CHROME_BIN });
  try {
    const page = await browser.newPage();
    page.setDefaultTimeout(30000);
    await page.goto("http://127.0.0.1:15173");
    await page.getByLabel("Email address").fill("admin@bank.internal");
    await page.getByLabel("Password").fill(password.trim());
    await page.getByRole("button", { name: "Open workspace" }).click();
    const navigation = page.getByRole("navigation", { name: "Main navigation" });
    await navigation.getByRole("link", { name: "Simulator", exact: true }).click();

    const approveCase = page.locator(".known-list > div").filter({ hasText: "LOW_RISK" });
    const responsePromise = page.waitForResponse(response =>
      response.url().endsWith("/api/v1/simulator/known-cases/approve/run") &&
      response.request().method() === "POST"
    );
    await approveCase.getByRole("button", { name: "Run", exact: true }).click();
    const response = await responsePromise;
    assert.equal(response.status(), 200);
    const { comparison, result } = await response.json();
    assert.equal(comparison, "PASS");
    assert.equal(result.decision, "APPROVE");
    assert.ok(result.transactionId);
    await approveCase.getByText(/Observed: HTTP 200.*APPROVE/).waitFor();
    await navigation.getByRole("link", { name: "Transactions", exact: true }).click();
    await page.getByRole("link", { name: result.transactionId, exact: true }).click();
    await page.getByText("LOW_RISK", { exact: true }).first().waitFor();
    console.log("ADMIN signed in, submitted a synthetic payment and opened the persisted transaction", result.transactionId);
  } finally {
    await browser.close();
  }
}

verifyDemo().catch(error => {
  console.error(error.message);
  process.exitCode = 1;
});
