import { randomUUID } from "node:crypto";
import { expect, test, type APIRequestContext, type BrowserContext, type Page } from "@playwright/test";
import { ADMIN_DASHBOARD_NAV_ITEMS, PUBLIC_FOOTER_ITEMS, PUBLIC_NAV_ITEMS, USER_DASHBOARD_NAV_ITEMS } from "../lib/navigation";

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

async function perform(page: Page, action: string, reason: string, details?: () => Promise<void>) {
  const button = page.getByRole("button", { name: action, exact: true });
  await button.click();
  await expect(button).toBeDisabled();
  if (details) await details();
  await page.getByLabel("Reason", { exact: true }).fill(reason);
  await button.click();
  await confirm(page);
}

const viewportWidths = [320, 375, 768, 1024, 1440, 1920];

async function expectResponsive(page: Page) {
  for (const width of viewportWidths) {
    await page.setViewportSize({ width, height: 900 });
    const overflow = await page.evaluate(() => {
      const root = document.documentElement;
      return root.scrollWidth - root.clientWidth;
    });
    expect(overflow, `${new URL(page.url()).pathname} at ${width}px`).toBe(0);
  }
}

test("public pages fit all viewport widths and support keyboard navigation", async ({ page }) => {
  test.setTimeout(60_000);
  for (const { href } of [...PUBLIC_NAV_ITEMS, ...PUBLIC_FOOTER_ITEMS]) {
    await page.goto(href);
    await expect(page.getByRole("main").getByRole("heading", { level: 1 })).toBeVisible();
    await expectResponsive(page);
  }

  await page.setViewportSize({ width: 320, height: 700 });
  await page.goto("/");
  await page.keyboard.press("Tab");
  await expect(page.getByRole("link", { name: "Skip to content" })).toBeFocused();
  await page.keyboard.press("Enter");
  await expect(page.getByRole("main")).toBeFocused();

  const menu = page.getByRole("button", { name: "Open navigation menu" });
  await menu.focus();
  await page.keyboard.press("Enter");
  await expect(page.getByRole("dialog")).toBeVisible();
  await page.keyboard.press("Escape");
  await expect(menu).toBeFocused();
  await menu.click();
  await page.getByRole("navigation", { name: "Mobile navigation" }).getByRole("link", { name: "Features", exact: true }).click();
  await expect(page.getByRole("heading", { name: "Features", exact: true })).toBeVisible();
  await expect(page.getByRole("dialog")).toHaveCount(0);

  await page.setViewportSize({ width: 1440, height: 900 });
  await page.getByRole("navigation", { name: "Primary navigation" }).getByRole("link", { name: "Overview" }).click();
  await page.getByRole("main").getByRole("link", { name: "Check beta availability" }).click();
  await expect(page.getByRole("heading", { name: "Download and beta access" })).toBeVisible();
});

test("real dashboard and admin sections fit all viewport widths", async ({ page, request }) => {
  test.setTimeout(90_000);
  const subject = fixture("operator");
  const { profile } = await android(request, subject);
  expect((await request.post(loopback + "/_test/role/" + profile.id)).ok()).toBe(true);
  await google(page.context(), request, subject);
  await page.setViewportSize({ width: 320, height: 700 });
  await page.goto("/admin");
  const signIn = page.getByRole("button", { name: "Continue with Google" });
  await expect(signIn).toBeVisible();
  await expectResponsive(page);
  await signIn.click();

  const main = page.locator("#dashboard-main");
  await expect(main).toBeVisible();
  const paths = new Set([...ADMIN_DASHBOARD_NAV_ITEMS, ...USER_DASHBOARD_NAV_ITEMS].map(({ href }) => href));
  for (const path of paths) {
    await page.goto(path);
    await expect(main.getByRole("heading", { level: 1 })).toBeVisible();
    await expect(main.locator('[aria-busy="true"]')).toHaveCount(0);
    await expectResponsive(page);
  }

  await page.setViewportSize({ width: 768, height: 900 });
  await page.getByRole("button", { name: "Open Dialo Cloud navigation" }).click();
  await page.getByRole("dialog").getByRole("link", { name: "Device sessions", exact: true }).or(
    page.getByRole("dialog").getByRole("link", { name: "Sessions", exact: true }),
  ).click();
  await expect(main.getByRole("heading", { name: "Device sessions" })).toBeVisible();
  await expect(page.getByRole("dialog")).toHaveCount(0);
  const table = main.getByRole("region", { name: /scroll area/i });
  await table.focus();
  await expect(table).toBeFocused();
});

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
  await expectResponsive(page);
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

test("Super Admin onboards a provider, imports and prices a model, and rotates its key", async ({ page, request }) => {
  test.setTimeout(120_000);
  page.setDefaultTimeout(10_000);
  const subject = fixture("operator");
  const owner = await android(request, subject);
  expect((await request.post(loopback + "/_test/role/" + owner.profile.id)).ok()).toBe(true);
  const provider = `e2e-${randomUUID()}`;
  const model = provider + "-demo-chat";
  const manual = provider + "-manual";
  const key = "e2e-provider-key";
  const nextKey = "e2e-provider-next-key";
  const providerAPI = api + "/api/v1/admin/providers/" + provider;

  await google(page.context(), request, subject);
  await page.goto("/admin/providers");
  await page.getByRole("button", { name: "Continue with Google" }).click();
  await page.getByRole("button", { name: "Add provider" }).click();
  const createDialog = page.getByRole("dialog", { name: "New provider" });
  await createDialog.getByLabel("Provider ID", { exact: true }).fill(provider);
  await createDialog.getByLabel("Display name", { exact: true }).fill("Browser fixture provider");
  await createDialog.getByLabel("HTTPS API base URL", { exact: true }).fill("https://providers.example.test/v1/");
  await createDialog.getByLabel("Reason", { exact: true }).fill("Onboard browser fixture provider");
  const creation = page.waitForResponse((response) => response.url() === providerAPI && response.request().method() === "PUT");
  await createDialog.getByRole("button", { name: "Save provider", exact: true }).click();
  const created = await creation;
  expect(created.ok()).toBe(true);
  expect(created.request().headers()["x-dialo-csrf"]).toBe("1");
  expect(await created.json()).toMatchObject({ id: provider, enabled: false, display_name: "Browser fixture provider" });
  await expect(page.getByRole("button", { name: "Enable provider" })).toBeDisabled();

  await page.getByRole("button", { name: "Configure provider" }).click();
  const editDialog = page.getByRole("dialog", { name: "Provider configuration" });
  await editDialog.getByLabel("Display name", { exact: true }).fill("Browser managed provider");
  await editDialog.getByLabel("Reason", { exact: true }).fill("Review fixture endpoint settings");
  await editDialog.getByRole("button", { name: "Save provider", exact: true }).click();
  await expect(page.getByRole("heading", { name: "Browser managed provider" })).toBeVisible();

  await page.getByRole("tab", { name: "Credentials", exact: true }).click();
  const createdKey = page.waitForResponse((response) => response.url() === providerAPI + "/credentials" && response.request().method() === "POST");
  await page.getByRole("button", { name: "Add credential", exact: true }).click();
  const addKeyDialog = page.getByRole("dialog", { name: "Add credential" });
  await addKeyDialog.getByLabel("Credential label").fill("Primary fixture key");
  const password = addKeyDialog.getByLabel("Provider API key");
  await expect(password).toHaveAttribute("type", "password");
  await password.fill(key);
  await addKeyDialog.getByLabel("Reason", { exact: true }).fill("Install initial fixture key");
  await addKeyDialog.getByRole("button", { name: "Add credential", exact: true }).click();
  const keyResponse = await createdKey;
  expect(keyResponse.ok()).toBe(true);
  expect(await keyResponse.text()).not.toContain(key);
  await expect(page.getByText("Primary fixture key", { exact: true })).toBeVisible();
  await expect(page.getByLabel("Provider API key")).toHaveCount(0);

  await page.getByRole("button", { name: "Add credential", exact: true }).click();
  const spareKeyDialog = page.getByRole("dialog", { name: "Add credential" });
  await spareKeyDialog.getByLabel("Credential label").fill("Spare fixture key");
  await spareKeyDialog.getByLabel("Provider API key").fill("e2e-provider-spare-key");
  await spareKeyDialog.getByRole("checkbox", { name: "Activate immediately" }).uncheck();
  await spareKeyDialog.getByLabel("Reason", { exact: true }).fill("Register a disabled spare key");
  await spareKeyDialog.getByRole("button", { name: "Add credential", exact: true }).click();
  await expect(page.getByText("Spare fixture key", { exact: true })).toBeVisible();

  const spare = page.getByRole("listitem").filter({ hasText: "Spare fixture key" });
  await spare.getByRole("button", { name: "Actions for Spare fixture key" }).click();
  await page.getByRole("menuitem", { name: "Activate credential", exact: true }).click();
  const activateDialog = page.getByRole("dialog", { name: "Activate credential?" });
  await activateDialog.getByLabel("Reason", { exact: true }).fill("Exercise key activation");
  await activateDialog.getByRole("button", { name: "Activate credential", exact: true }).click();
  await expect(spare.getByText("Active", { exact: true })).toBeVisible();

  await spare.getByRole("button", { name: "Actions for Spare fixture key" }).click();
  await page.getByRole("menuitem", { name: "Disable credential", exact: true }).click();
  const disableCredDialog = page.getByRole("dialog", { name: "Disable credential?" });
  await disableCredDialog.getByLabel("Reason", { exact: true }).fill("Exercise key disabling");
  await disableCredDialog.getByRole("button", { name: "Disable credential", exact: true }).click();
  await expect(spare.getByText("Disabled", { exact: true })).toBeVisible();

  await spare.getByRole("button", { name: "Actions for Spare fixture key" }).click();
  await page.getByRole("menuitem", { name: "Revoke credential", exact: true }).click();
  const revokeDialog = page.getByRole("dialog", { name: "Revoke credential?" });
  await revokeDialog.getByLabel("Reason", { exact: true }).fill("Retire spare key");
  await revokeDialog.getByRole("button", { name: "Revoke credential", exact: true }).click();
  await expect(spare.getByText("Revoked", { exact: true })).toBeVisible();

  await page.getByRole("tab", { name: "Discovery", exact: true }).click();
  await page.getByRole("button", { name: "Test connection" }).click();
  await expect(page.getByText(/Connection verified/)).toBeVisible();
  await page.getByRole("button", { name: "Fetch models" }).click();
  await page.getByRole("checkbox", { name: /demo-chat/ }).check();
  await page.getByRole("button", { name: "Import selected (1)", exact: true }).click();
  const importDialog = page.getByRole("dialog", { name: "Import selected (1)" });
  await expect(importDialog.getByLabel("Public model ID for demo-chat")).toHaveValue(model);
  await importDialog.getByLabel("Reason", { exact: true }).fill("Import fixture model as a draft");
  await importDialog.getByRole("button", { name: "Import selected (1)", exact: true }).click();
  await expect(page.getByText(`Imported ${model}.`, { exact: false })).toBeVisible();
  expect((await request.get(v1 + "/models/" + model)).status()).toBe(404);

  const settingsLoaded = page.waitForResponse((response) => response.url() === api + "/api/v1/admin/settings" && response.request().method() === "GET");
  await page.getByRole("link", { name: "Settings & flags", exact: true }).click();
  expect((await settingsLoaded).ok()).toBe(true);
  await page.getByLabel("Global USD cap", { exact: true }).fill("10");
  await page.getByLabel(`USD cap for Browser managed provider (${provider})`, { exact: true }).fill("1");
  const concurrent = await request.get(v1 + "/admin/settings", { headers: owner.headers });
  expect(concurrent.ok()).toBe(true);
  const currentPolicy = await concurrent.json();
  expect((await request.patch(v1 + "/admin/settings", { headers: owner.headers, data: {
    version: currentPolicy.version, reason: "Set a concurrent fixture quota",
    settings: { ...currentPolicy.settings, model_requests_per_minute: 599 },
  } })).ok()).toBe(true);
  await perform(page, "Save runtime settings", "Authorize isolated fixture spend");
  await expect(page.getByRole("alert").filter({ hasText: "Another administrator changed this policy." })).toBeVisible();
  await page.getByRole("button", { name: "Review my edits" }).click();
  await expect(page.getByLabel("Requests per model per minute")).toHaveValue("599");
  await expect(page.getByLabel(`USD cap for Browser managed provider (${provider})`, { exact: true })).toHaveValue("1");
  const capSaved = page.waitForResponse((response) => response.url() === api + "/api/v1/admin/settings" && response.request().method() === "PATCH");
  await perform(page, "Save runtime settings", "Authorize isolated fixture spend");
  expect((await capSaved).ok()).toBe(true);
  const policyAudit = page.getByRole("region", { name: "Billing policy audit history" });
  const change = policyAudit.getByRole("row").filter({ hasText: provider });
  await expect(change.getByText("Authorize isolated fixture spend")).toBeVisible();
  await expectResponsive(page);

  await page.goto("/admin/providers");
  const providerRow = page.getByRole("row").filter({ hasText: provider });
  await providerRow.getByRole("button", { name: "Open provider" }).click();
  await page.getByRole("button", { name: "Enable provider", exact: true }).click();
  const enableDialog = page.getByRole("dialog", { name: "Enable provider?" });
  await enableDialog.getByLabel("Reason", { exact: true }).fill("Enable verified fixture provider");
  await enableDialog.getByRole("button", { name: "Enable provider", exact: true }).click();
  await expect(page.getByRole("button", { name: "Disable provider" })).toBeVisible();

  await page.goto("/admin/models");
  await page.getByRole("button", { name: "Add model" }).click();
  const editor = page.getByRole("region", { name: "Model configuration" });
  await editor.getByLabel("Model ID", { exact: true }).fill(manual);
  await editor.getByLabel("Provider ID", { exact: true }).fill(provider);
  await editor.getByLabel("Upstream model ID", { exact: true }).fill("fixture/manual-only");
  await editor.getByLabel("Display name", { exact: true }).fill("Manual fixture model");
  await editor.getByRole("checkbox", { name: "Text chat", exact: true }).check();
  await perform(page, "Save model", "Create a manual fixture draft");
  await expect(editor.getByRole("heading", { name: "Manual fixture model" })).toBeVisible();
  expect((await request.get(v1 + "/models/" + manual)).status()).toBe(404);

  const openModel = async () => {
    await page.getByLabel("Public model ID", { exact: true }).fill(model);
    await page.getByRole("button", { name: "Open model", exact: true }).click();
    await expect(editor.getByText(model, { exact: true })).toBeVisible();
  };
  await openModel();
  await editor.getByRole("checkbox", { name: "Text chat", exact: true }).check();
  await editor.getByRole("checkbox", { name: "Streaming chat", exact: true }).check();
  await editor.getByLabel("max input tokens", { exact: true }).fill("4096");
  await editor.getByLabel("max output tokens", { exact: true }).fill("256");
  await perform(page, "Save model", "Configure limits and supported chat capabilities");
  await page.getByRole("button", { name: "Manage pricing", exact: true }).click();
  for (const unit of ["input token", "output token"]) {
    await page.getByRole("checkbox", { name: unit, exact: true }).check();
    const rates = page.getByRole("group", { name: unit + " rates", exact: true });
    await rates.getByLabel("credits per unit", { exact: true }).fill("0.001");
    await rates.getByLabel("provider cost usd", { exact: true }).fill("0.000001");
    await rates.getByLabel("markup multiplier", { exact: true }).fill("1");
  }
  await perform(page, "Publish pricing version", "Publish fixture token rates");
  await expect(page.getByRole("row").filter({ hasText: /0\.001.*input token/ })).toBeVisible();

  await editor.getByRole("checkbox", { name: "Enable model", exact: true }).check();
  await perform(page, "Save model", "Enable fixture model without publishing it");
  await expect(editor.getByRole("button", { name: "Disable model" })).toBeVisible();
  expect((await request.get(v1 + "/models/" + model)).status()).toBe(404);
  await perform(page, "Run test inference", "Authorize a bounded pre-publication chat", async () => {
    await page.getByLabel("Test prompt").fill("One fixture turn, please.");
  });
  const result = page.getByRole("status").filter({ hasText: "Inference ID" });
  await expect(result.getByText("ok", { exact: true })).toBeVisible();

  await editor.getByRole("checkbox", { name: "Publish to user catalogue", exact: true }).check();
  await perform(page, "Save model", "Publish fixture model to catalogue");
  await expect.poll(async () => (await request.get(v1 + "/models/" + model)).status()).toBe(200);
  expect(await (await request.get(v1 + "/models")).json()).toEqual(expect.arrayContaining([
    expect.objectContaining({ id: model, provider_id: provider }),
  ]));
  const chat = () => request.post(loopback + "/v1/chat/completions", { headers: owner.headers, data: {
    model, messages: [{ role: "user", content: "Use the managed provider" }], max_completion_tokens: 20,
  } });
  const balance = async () => BigInt((await (await request.get(v1 + "/wallet", { headers: owner.headers })).json()).available_microcredits);
  const before = await balance();
  const initial = await chat();
  expect(initial.ok()).toBe(true);
  expect(await initial.json()).toMatchObject({ choices: [{ message: { content: "Hello from the fixture." } }] });
  expect(await balance()).toBeLessThan(before);
  const inferenceId = initial.headers()["x-dialo-inference-id"];
  const usage = await request.get(v1 + "/admin/usage?request_id=" + inferenceId, { headers: owner.headers });
  expect(await usage.json()).toEqual([expect.objectContaining({ id: inferenceId, provider_id: provider, model_id: model, state: "settled" })]);
  const trace = await request.get(v1 + "/traces/" + initial.headers()["x-dialo-trace-id"], { headers: owner.headers });
  expect(trace.ok()).toBe(true);
  expect(await trace.text()).not.toContain(key);

  await page.goto("/admin/providers");
  await providerRow.getByRole("button", { name: "Open provider" }).click();
  await page.getByRole("tab", { name: "Credentials", exact: true }).click();
  const rotatedKey = page.waitForResponse((response) => response.url().endsWith("/rotate") && response.request().method() === "POST");
  await page.getByRole("button", { name: "Actions for Primary fixture key" }).click();
  await page.getByRole("menuitem", { name: "Rotate credential", exact: true }).click();
  const rotateDialog = page.getByRole("dialog", { name: "Rotate credential" });
  await rotateDialog.getByLabel("Provider API key").fill(nextKey);
  await rotateDialog.getByLabel("Reason", { exact: true }).fill("Rotate browser fixture key");
  await rotateDialog.getByRole("button", { name: "Rotate credential", exact: true }).click();
  const rotation = await rotatedKey;
  expect(rotation.ok()).toBe(true);
  expect(await rotation.text()).not.toContain(nextKey);
  expect((await request.post(loopback + "/_test/provider-rotation")).ok()).toBe(true);
  expect((await chat()).ok()).toBe(true);
  await page.getByRole("tab", { name: "Overview", exact: true }).click();
  await page.getByRole("button", { name: "Disable provider", exact: true }).click();
  const disableProviderDialog = page.getByRole("dialog", { name: "Disable provider?" });
  await disableProviderDialog.getByLabel("Reason", { exact: true }).fill("Block new requests for fixture provider");
  await disableProviderDialog.getByRole("button", { name: "Disable provider", exact: true }).click();
  await expect(page.getByRole("button", { name: "Enable provider" })).toBeVisible();
  expect((await request.get(v1 + "/models/" + model)).status()).toBe(404);
  expect((await chat()).ok()).toBe(false);
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(page.getByRole("heading", { name: "Browser managed provider" })).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);

  await page.goto("/admin/audit");
  const auditRow = page.getByRole("row").filter({ hasText: owner.profile.id }).filter({ hasText: "Rotate browser fixture key" });
  await expect(auditRow).toBeVisible();
  await expect(auditRow).not.toContainText(nextKey);
  expect(await page.evaluate(() => Object.values(localStorage).concat(Object.values(sessionStorage)).join(" "))).not.toContain(nextKey);
});
