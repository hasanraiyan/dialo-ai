import { randomUUID } from "node:crypto";
import { expect, test, type APIRequestContext, type BrowserContext, type Page } from "@playwright/test";

const api = "https://api.dialo.localhost:3444";
const loopback = "https://127.0.0.1:3444";
const v1 = loopback + "/api/v1";
const fixture = (kind: "owner" | "operator" | "other") => `website-${kind}-${randomUUID()}`;

async function challenge(request: APIRequestContext, account: string, nonce: string, client: string) {
  const response = await request.post(loopback + "/_test/proof", { data: { subject: account, nonce, client } });
  expect(response.ok()).toBe(true);
  return (await response.json()).credential as string;
}

async function android(request: APIRequestContext, account: string) {
  const response = await request.post(v1 + "/auth/challenge", { data: { client: "android" } });
  expect(response.ok()).toBe(true);
  const id_token = await challenge(request, account, (await response.json()).nonce, "android");
  const login = await request.post(v1 + "/auth/google", { data: { client: "android", id_token, device_label: "Test device" } });
  expect(login.ok()).toBe(true);
  const session = await login.json();
  const headers = { Authorization: "Bearer " + session.access_token };
  const profile = await request.get(v1 + "/me", { headers });
  expect(profile.ok()).toBe(true);
  return { headers, profile: await profile.json() };
}

async function google(context: BrowserContext, request: APIRequestContext, account: string) {
  await context.route("https://accounts.google.com/gsi/client", (route) => route.fulfill({
    contentType: "application/javascript",
    body: `window.google = {accounts:{id:{
      initialize(config) { this.config = config; },
      renderButton(parent) {
        const button = document.createElement("button");
        button.textContent = "Continue with Google";
        button.onclick = () => window.fixtureProof(this.config.nonce).then(credential => this.config.callback({ credential }));
        parent.replaceChildren(button);
      }
    }}};`,
  }));
  await context.exposeFunction("fixtureProof", (nonce: string) => challenge(request, account, nonce, "web"));
}

async function confirm(page: Page) {
  await page.getByRole("alertdialog").getByRole("button", { name: "Confirm", exact: true }).click();
}

test("Android and web share identity and credits, and admin tracing requires consent and audit", async ({ browser, page, request }) => {
  test.setTimeout(75_000);
  const subject = fixture("owner");
  const operator = fixture("operator");
  const other = fixture("other");
  const native = await android(request, subject);
  const admin = await android(request, operator);
  const stranger = await android(request, other);
  expect((await request.post(loopback + "/_test/role/" + admin.profile.id)).ok()).toBe(true);
  const schema = await request.get(loopback + "/_test/openapi");
  expect((await schema.json()).paths["/api/v1/admin/users/{user_id}/traces/search"].post).toBeTruthy();
  const wallet = await request.get(v1 + "/wallet", { headers: native.headers });
  expect(await wallet.json()).toMatchObject({ available_microcredits: "15000000" });

  await google(page.context(), request, subject);
  await page.goto("/dashboard");
  await page.getByRole("button", { name: "Continue with Google" }).click();
  await expect(page.getByText("Available credits")).toBeVisible();
  await expect(page.getByText("15", { exact: true })).toBeVisible();
  await page.getByRole("link", { name: "Profile", exact: true }).click();
  await expect(page.getByText(native.profile.id)).toBeVisible();
  const cookie = (await page.context().cookies(api)).find(({ name }) => name === "__Host-dialo_refresh");
  expect(cookie).toMatchObject({ secure: true, httpOnly: true, sameSite: "Strict" });

  const secondTab = await page.context().newPage();
  await Promise.all([page.reload(), secondTab.goto("/dashboard/sessions")]);
  await expect(page.getByText(native.profile.id)).toBeVisible();
  await expect(secondTab.getByText("Current", { exact: true })).toBeVisible();

  const traceId = randomUUID();
  const spanId = randomUUID();
  await page.goto("/dashboard/preferences");
  await page.getByRole("button", { name: "Enable diagnostic content sharing" }).click();
  await confirm(page);
  await expect(page.getByRole("button", { name: "Disable diagnostic content sharing" })).toBeVisible();
  const created = await request.post(v1 + "/traces/ingest", { headers: native.headers, data: { spans: [{
    trace_id: traceId, span_id: spanId, name: "Local tool", status: "ok",
    started_at: new Date().toISOString(), content: "Authorized fixture text",
  }] } });
  expect(created.ok()).toBe(true);
  expect((await request.get(v1 + "/traces/" + traceId, { headers: stranger.headers })).status()).toBe(404);
  expect((await request.get(v1 + "/admin/audit", { headers: native.headers })).status()).toBe(403);

  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto("/dashboard/traces");
  await page.getByRole("row", { name: new RegExp(traceId) }).getByRole("button", { name: "Inspect" }).click();
  await page.getByRole("button", { name: "Local tool" }).click();
  await expect(page.getByText(/Diagnostic content is unavailable/)).toBeVisible();
  await expect(page.getByText("Authorized fixture text")).toHaveCount(0);
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);

  const adminContext = await browser.newContext({ ignoreHTTPSErrors: true, baseURL: "https://app.dialo.localhost:3443" });
  try {
    await google(adminContext, request, operator);
    const adminPage = await adminContext.newPage();
    await adminPage.goto("/admin/traces");
    await adminPage.getByRole("button", { name: "Continue with Google" }).click();
    await adminPage.getByLabel("Account ID").fill(native.profile.id);
    await adminPage.getByRole("button", { name: "Set search filters" }).click();
    const reasoned = async (action: string, reason: string) => {
      await adminPage.getByRole("button", { name: action, exact: true }).click();
      await adminPage.getByLabel("Reason", { exact: true }).fill(reason);
      await adminPage.getByRole("button", { name: action, exact: true }).click();
      await confirm(adminPage);
    };
    await reasoned("Search account traces", "Investigate fixture timing");
    await adminPage.getByRole("row", { name: new RegExp(traceId) }).getByRole("button", { name: "Inspect" }).click();
    await reasoned("Open trace metadata", "Inspect fixture timing");
    await adminPage.getByRole("button", { name: "Local tool" }).click();
    await reasoned("Request redacted diagnostic content", "Inspect consented fixture");
    await expect(adminPage.getByText("Authorized fixture text")).toBeVisible();
    await page.goto("/dashboard/preferences");
    await page.getByRole("button", { name: "Disable diagnostic content sharing" }).click();
    await confirm(page);
    await expect(page.getByRole("button", { name: "Enable diagnostic content sharing" })).toBeVisible();
    await adminPage.getByRole("button", { name: "Hide diagnostic content" }).click();
    await reasoned("Request redacted diagnostic content", "Recheck owner consent");
    await expect(adminPage.getByText("Authorized fixture text")).toHaveCount(0);
    await expect(adminPage.getByRole("status").filter({ hasText: "Diagnostic content is unavailable" })).toBeVisible();
    await adminPage.goto("/admin/audit");
    await expect(adminPage.getByRole("row").filter({ hasText: native.profile.id }).getByText("Inspect fixture timing")).toBeVisible();
  } finally {
    await adminContext.close();
  }
  await page.goto("/dashboard/account");
  await page.getByRole("button", { name: "Sign out" }).click();
  await confirm(page);
  await expect(page.getByRole("heading", { name: "Sign in to Dialo Cloud" })).toBeVisible();
  await expect(secondTab.getByRole("heading", { name: "Sign in to Dialo Cloud" })).toBeVisible();
  await secondTab.close();
  expect((await request.get(v1 + "/me", { headers: native.headers })).ok()).toBe(true);
});


test("account history, audited credit adjustment, revocation and fresh-proof deletion", async ({ browser, page, request }) => {
  test.setTimeout(90_000);
  const subject = fixture("owner");
  const operator = fixture("operator");
  const native = await android(request, subject);
  const admin = await android(request, operator);
  expect((await request.post(loopback + "/_test/role/" + admin.profile.id)).ok()).toBe(true);

  await google(page.context(), request, subject);
  await page.goto("/admin");
  await page.getByRole("button", { name: "Continue with Google" }).click();
  await expect(page.getByRole("heading", { name: "Admin access required" })).toBeVisible();
  await page.goto("/dashboard/preferences");
  await page.getByRole("button", { name: "Enable conversation history" }).click();
  await confirm(page);
  await expect(page.getByRole("button", { name: "Disable conversation history" })).toBeVisible();
  const saved = await request.post(v1 + "/conversations", { headers: native.headers, data: {
    title: "Cloud fixture history", messages: [{ role: "user", content: "A fixture history message" }],
  } });
  expect(saved.ok()).toBe(true);
  await page.goto("/dashboard/conversations");
  await page.getByRole("link", { name: "Cloud fixture history" }).click();
  await expect(page.getByText("A fixture history message")).toBeVisible();
  await page.getByRole("button", { name: "Delete conversation" }).click();
  await confirm(page);
  await expect(page.getByText("Conversation deleted.")).toBeVisible();

  const adminContext = await browser.newContext({ ignoreHTTPSErrors: true, baseURL: "https://app.dialo.localhost:3443" });
  try {
    await google(adminContext, request, operator);
    const adminPage = await adminContext.newPage();
    await adminPage.goto("/admin/credits");
    await adminPage.getByRole("button", { name: "Continue with Google" }).click();
    await adminPage.getByLabel("user id").fill(native.profile.id);
    await adminPage.getByRole("button", { name: "Filter" }).click();
    await adminPage.getByLabel("Signed amount in microcredits").fill("1000000");
    await adminPage.getByRole("button", { name: "Adjust credits", exact: true }).click();
    await expect(adminPage.getByRole("button", { name: "Adjust credits", exact: true })).toBeDisabled();
    await adminPage.getByLabel("Reason", { exact: true }).fill("Grant from isolated browser test");
    await adminPage.getByRole("button", { name: "Adjust credits", exact: true }).click();
    await confirm(adminPage);
    await expect(adminPage.getByText("Change recorded.")).toBeVisible();
    await adminPage.goto("/admin/audit");
    await expect(adminPage.getByRole("row").filter({ hasText: native.profile.id }).getByText("Grant from isolated browser test")).toBeVisible();
    const wallet = await request.get(v1 + "/wallet", { headers: native.headers });
    expect(await wallet.json()).toMatchObject({ available_microcredits: "16000000" });

    await adminPage.goto("/admin/users");
    await adminPage.getByLabel("Search accounts").fill(native.profile.id);
    await adminPage.getByRole("button", { name: "Filter" }).click();
    const accountRow = adminPage.getByRole("row").filter({ hasText: native.profile.id });
    await accountRow.getByRole("button", { name: "Manage" }).click();
    const changeRole = adminPage.getByRole("button", { name: "Change role", exact: true });
    await changeRole.click();
    await adminPage.getByLabel("Reason", { exact: true }).fill("Promote the isolated test account");
    await expect(changeRole).toBeDisabled();
    await adminPage.getByRole("combobox").selectOption("admin", { timeout: 5000 });
    await changeRole.click();
    const changed = adminPage.waitForResponse((response) =>
      response.request().method() === "PATCH" &&
      response.url() === api + "/api/v1/admin/users/" + native.profile.id + "/role");
    await confirm(adminPage);
    const response = await changed;
    expect(response.ok()).toBe(true);
    expect(response.request().postDataJSON()).toEqual({
      role: "admin", reason: "Promote the isolated test account",
    });
    await expect(accountRow.getByRole("cell", { name: "admin", exact: true })).toBeVisible();

  } finally {
    await adminContext.close();
  }

  await page.goto("/dashboard/sessions");
  const nativeRow = page.getByRole("row", { name: /Test device/ });
  await nativeRow.getByRole("button", { name: "Revoke session" }).click();
  await confirm(page);
  await expect(nativeRow.getByText("Revoked", { exact: true })).toBeVisible();
  expect((await request.get(v1 + "/me", { headers: native.headers })).status()).toBe(401);

  await page.goto("/dashboard/account");
  await page.getByRole("button", { name: "Delete Cloud account" }).click();
  await confirm(page);
  await expect(page.getByText("Verify the same Google account to complete deletion.")).toBeVisible();
  await page.getByRole("button", { name: "Continue with Google" }).click();
  await expect(page.getByRole("heading", { name: "Sign in to Dialo Cloud" })).toBeVisible();
});
