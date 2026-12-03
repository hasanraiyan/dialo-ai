export type AdminRole = "admin" | "super_admin";
export type AdminPreviewScenario = "fixtures" | "loading" | "empty" | "error";
export type AdminStatus = "active" | "suspended";
export type ProviderHealth = "healthy" | "degraded" | "disabled";
export type ModelCapability = "chat" | "live_voice" | "image";
export type ModelState = "active" | "degraded" | "disabled";
export type PriceUnit = "1K tokens" | "minute" | "image" | "request";

export interface AdminResult<T> {
  ok: true;
  data: T;
}

export interface AdminFailure {
  ok: false;
  error: { code: "NOT_FOUND" | "UNAVAILABLE" | "VALIDATION_ERROR" | "FORBIDDEN"; message: string };
}

export type AdminServiceResult<T> = AdminResult<T> | AdminFailure;

export interface AdminUser {
  id: string;
  name: string;
  email: string;
  plan: "Beta" | "Internal";
  status: AdminStatus;
  credits: number;
  requests: number;
  joinedAt: string;
}

export interface AdminProvider {
  id: string;
  name: string;
  summary: string;
  health: ProviderHealth;
  enabled: boolean;
  secretReference: string;
  modelIds: string[];
  requestsToday: number;
  spendToday: number;
}

export interface AdminModel {
  id: string;
  name: string;
  providerId: string;
  capabilities: ModelCapability[];
  status: ModelState;
  creditsPerRequest: number;
}

export interface AdminPrice {
  id: string;
  modelId: string;
  version: string;
  capability: ModelCapability;
  credits: number;
  unit: PriceUnit;
  status: "current" | "scheduled" | "archived";
  effectiveAt: string;
}

export interface AdminCreditAdjustment {
  id: string;
  accountId: string;
  accountName: string;
  amount: number;
  balanceAfter: number;
  reason: string;
  actor: string;
  createdAt: string;
}

export interface AdminUsage {
  id: string;
  providerId: string;
  modelId: string;
  capability: ModelCapability;
  status: "completed" | "failed" | "cancelled";
  requests: number;
  credits: number;
  spend: number;
  createdAt: string;
}

export interface AdminTrace {
  id: string;
  requestId: string;
  providerId: string;
  modelId: string;
  status: "completed" | "failed" | "cancelled";
  durationMs: number;
  region: string;
  createdAt: string;
}

export interface AdminSetting {
  defaultModelId: string;
  maxRequestsPerMinute: number;
  traceRetentionDays: number;
}

export interface AdminFeatureFlag {
  key: "usageAnalytics" | "providerFailover" | "newPricing";
  enabled: boolean;
  description: string;
}

export interface AdminAuditEntry {
  id: string;
  actor: string;
  action: string;
  target: string;
  reason: string;
  timestamp: string;
}

export interface AdminOverview {
  userCount: number;
  activeUsers: number;
  suspendedUsers: number;
  enabledProviders: number;
  activeModels: number;
  creditsAvailable: number;
  usageToday: number;
  spendToday: number;
  recentActions: AdminAuditEntry[];
  operationalHealth: Array<{ name: string; status: "healthy" | "degraded"; latencyMs: number; note: string }>;
}

export interface AdminQueryOptions {
  simulateEmpty?: boolean;
  simulateError?: boolean;
}

export interface AdminMockService {
  getOverview(options?: AdminQueryOptions): Promise<AdminServiceResult<AdminOverview>>;
  listUsers(options?: AdminQueryOptions): Promise<AdminServiceResult<AdminUser[]>>;
  listProviders(options?: AdminQueryOptions): Promise<AdminServiceResult<AdminProvider[]>>;
  listModels(options?: AdminQueryOptions): Promise<AdminServiceResult<AdminModel[]>>;
  listPrices(options?: AdminQueryOptions): Promise<AdminServiceResult<AdminPrice[]>>;
  listCreditAdjustments(options?: AdminQueryOptions): Promise<AdminServiceResult<AdminCreditAdjustment[]>>;
  listUsage(options?: AdminQueryOptions): Promise<AdminServiceResult<AdminUsage[]>>;
  listTraces(options?: AdminQueryOptions): Promise<AdminServiceResult<AdminTrace[]>>;
  getSettings(options?: AdminQueryOptions): Promise<AdminServiceResult<AdminSetting>>;
  listFeatureFlags(options?: AdminQueryOptions): Promise<AdminServiceResult<AdminFeatureFlag[]>>;
  listAudit(options?: AdminQueryOptions): Promise<AdminServiceResult<AdminAuditEntry[]>>;
  setUserStatus(id: string, status: AdminStatus, actor: AdminRole): Promise<AdminServiceResult<AdminUser>>;
  setProviderEnabled(id: string, enabled: boolean, actor: AdminRole): Promise<AdminServiceResult<AdminProvider>>;
  saveModel(model: AdminModel, actor: AdminRole): Promise<AdminServiceResult<AdminModel>>;
  setModelStatus(id: string, status: ModelState, actor: AdminRole): Promise<AdminServiceResult<AdminModel>>;
  savePrice(price: AdminPrice, actor: AdminRole): Promise<AdminServiceResult<AdminPrice>>;
  adjustCredits(accountId: string, amount: number, direction: "grant" | "deduct", reason: string, actor: AdminRole): Promise<AdminServiceResult<AdminCreditAdjustment>>;
  saveSettings(settings: AdminSetting, actor: AdminRole): Promise<AdminServiceResult<AdminSetting>>;
  setFeatureFlag(key: AdminFeatureFlag["key"], enabled: boolean, actor: AdminRole): Promise<AdminServiceResult<AdminFeatureFlag>>;
}

const USER_FIXTURES: AdminUser[] = [
  { id: "usr_demo_01", name: "Amina Rahman", email: "amina.demo@dialo.example", plan: "Beta", status: "active", credits: 840, requests: 126, joinedAt: "2026-11-15T09:30:00Z" },
  { id: "usr_demo_02", name: "Jonah Park", email: "jonah.demo@dialo.example", plan: "Beta", status: "active", credits: 622, requests: 92, joinedAt: "2026-11-16T12:10:00Z" },
  { id: "usr_demo_03", name: "Mira Chen", email: "mira.demo@dialo.example", plan: "Beta", status: "suspended", credits: 120, requests: 18, joinedAt: "2026-11-17T15:40:00Z" },
  { id: "usr_demo_04", name: "Theo Morgan", email: "theo.demo@dialo.example", plan: "Internal", status: "active", credits: 1000, requests: 243, joinedAt: "2026-11-18T08:25:00Z" },
  { id: "usr_demo_05", name: "Leila Haddad", email: "leila.demo@dialo.example", plan: "Beta", status: "active", credits: 790, requests: 66, joinedAt: "2026-11-19T13:05:00Z" },
  { id: "usr_demo_06", name: "Ravi Patel", email: "ravi.demo@dialo.example", plan: "Beta", status: "active", credits: 410, requests: 41, joinedAt: "2026-11-20T10:50:00Z" },
  { id: "usr_demo_07", name: "Nora Kim", email: "nora.demo@dialo.example", plan: "Beta", status: "active", credits: 950, requests: 14, joinedAt: "2026-11-21T16:20:00Z" },
  { id: "usr_demo_08", name: "Emil Fischer", email: "emil.demo@dialo.example", plan: "Beta", status: "suspended", credits: 0, requests: 3, joinedAt: "2026-11-22T11:35:00Z" },
  { id: "usr_demo_09", name: "Sofia Costa", email: "sofia.demo@dialo.example", plan: "Beta", status: "active", credits: 735, requests: 77, joinedAt: "2026-11-23T09:45:00Z" },
  { id: "usr_demo_10", name: "Kai Nakamura", email: "kai.demo@dialo.example", plan: "Beta", status: "active", credits: 560, requests: 58, joinedAt: "2026-11-24T14:15:00Z" },
];

const INITIAL_MODELS: AdminModel[] = [
  { id: "gemini-2.5-flash", name: "Gemini 2.5 Flash", providerId: "google", capabilities: ["chat", "live_voice"], status: "active", creditsPerRequest: 2 },
  { id: "gpt-4o-mini", name: "GPT-4o Mini", providerId: "openai", capabilities: ["chat"], status: "active", creditsPerRequest: 3 },
  { id: "imagen-3-fast", name: "Imagen 3 Fast", providerId: "google", capabilities: ["image"], status: "degraded", creditsPerRequest: 10 },
  { id: "gemini-2.5-pro-preview", name: "Gemini 2.5 Pro (Beta Hold)", providerId: "google", capabilities: ["chat"], status: "disabled", creditsPerRequest: 12 },
  { id: "claude-3-7-sonnet", name: "Claude 3.7 Sonnet", providerId: "anthropic", capabilities: ["chat"], status: "active", creditsPerRequest: 5 },
];

const INITIAL_PROVIDERS: AdminProvider[] = [
  { id: "google", name: "Google Gemini", summary: "Text, voice and image inference", health: "healthy", enabled: true, secretReference: "provider.google.api-key", modelIds: ["gemini-2.5-flash", "imagen-3-fast", "gemini-2.5-pro-preview"], requestsToday: 18342, spendToday: 142.36 },
  { id: "openai", name: "OpenAI", summary: "Chat completions", health: "healthy", enabled: true, secretReference: "provider.openai.api-key", modelIds: ["gpt-4o-mini"], requestsToday: 9270, spendToday: 86.14 },
  { id: "anthropic", name: "Anthropic", summary: "Long-context chat", health: "degraded", enabled: true, secretReference: "provider.anthropic.api-key", modelIds: ["claude-3-7-sonnet"], requestsToday: 4270, spendToday: 64.8 },
];

const INITIAL_PRICES: AdminPrice[] = [
  { id: "price-flash-v1", modelId: "gemini-2.5-flash", version: "v1.0", capability: "chat", credits: 2, unit: "1K tokens", status: "current", effectiveAt: "2026-11-15T00:00:00Z" },
  { id: "price-flash-voice-v1", modelId: "gemini-2.5-flash", version: "v1.0", capability: "live_voice", credits: 4, unit: "minute", status: "current", effectiveAt: "2026-11-15T00:00:00Z" },
  { id: "price-openai-v1", modelId: "gpt-4o-mini", version: "v1.0", capability: "chat", credits: 3, unit: "1K tokens", status: "current", effectiveAt: "2026-11-15T00:00:00Z" },
  { id: "price-imagen-v1", modelId: "imagen-3-fast", version: "v1.0", capability: "image", credits: 10, unit: "image", status: "current", effectiveAt: "2026-11-15T00:00:00Z" },
];

const INITIAL_USAGE: AdminUsage[] = [
  { id: "usage_01", providerId: "google", modelId: "gemini-2.5-flash", capability: "chat", status: "completed", requests: 422, credits: 8120, spend: 36.2, createdAt: "2026-12-03T09:40:00Z" },
  { id: "usage_02", providerId: "openai", modelId: "gpt-4o-mini", capability: "chat", status: "completed", requests: 318, credits: 6920, spend: 28.7, createdAt: "2026-12-03T09:10:00Z" },
  { id: "usage_03", providerId: "google", modelId: "imagen-3-fast", capability: "image", status: "failed", requests: 24, credits: 0, spend: 0, createdAt: "2026-12-03T08:50:00Z" },
  { id: "usage_04", providerId: "anthropic", modelId: "claude-3-7-sonnet", capability: "chat", status: "completed", requests: 186, credits: 4510, spend: 22.4, createdAt: "2026-12-02T18:20:00Z" },
  { id: "usage_05", providerId: "google", modelId: "gemini-2.5-flash", capability: "live_voice", status: "completed", requests: 92, credits: 1750, spend: 11.6, createdAt: "2026-12-02T16:20:00Z" },
  { id: "usage_06", providerId: "openai", modelId: "gpt-4o-mini", capability: "chat", status: "cancelled", requests: 9, credits: 0, spend: 0, createdAt: "2026-12-01T11:20:00Z" },
];

const INITIAL_TRACES: AdminTrace[] = Array.from({ length: 9 }, (_, index) => ({
  id: `trace_demo_${String(index + 1).padStart(2, "0")}`,
  requestId: `req_demo_${String(index + 1).padStart(2, "0")}`,
  providerId: index % 2 === 0 ? "google" : "openai",
  modelId: index % 2 === 0 ? "gemini-2.5-flash" : "gpt-4o-mini",
  status: index === 4 ? "failed" : "completed",
  durationMs: 180 + index * 47,
  region: index % 2 === 0 ? "us-central" : "eu-west",
  createdAt: new Date(Date.UTC(2026, 11, 3, 10 - index, 25)).toISOString(),
}));

const INITIAL_FLAGS: AdminFeatureFlag[] = [
  { key: "usageAnalytics", enabled: true, description: "Synthetic usage and spend dashboards" },
  { key: "providerFailover", enabled: false, description: "Provider failover preview" },
  { key: "newPricing", enabled: false, description: "Versioned pricing interface" },
];

const INITIAL_SETTINGS: AdminSetting = {
  defaultModelId: "gemini-2.5-flash",
  maxRequestsPerMinute: 60,
  traceRetentionDays: 14,
};

const INITIAL_AUDIT: AdminAuditEntry[] = [
  { id: "audit_01", actor: "Admin (Mock)", action: "provider.health.reviewed", target: "Anthropic", reason: "Routine operational review", timestamp: "2026-12-03T10:05:00Z" },
  { id: "audit_02", actor: "Super Admin (Mock)", action: "pricing.version.created", target: "Gemini 2.5 Flash · v1.0", reason: "Beta launch rates", timestamp: "2026-12-03T09:30:00Z" },
  { id: "audit_03", actor: "Admin (Mock)", action: "user.account.suspended", target: "Mira Chen", reason: "Support request review", timestamp: "2026-12-02T16:12:00Z" },
  { id: "audit_04", actor: "Admin (Mock)", action: "credit.adjustment.granted", target: "Amina Rahman", reason: "Beta onboarding courtesy grant", timestamp: "2026-12-02T13:45:00Z" },
  { id: "audit_05", actor: "Admin (Mock)", action: "model.status.changed", target: "Gemini 2.5 Pro (Beta Hold)", reason: "Beta launch readiness", timestamp: "2026-12-01T17:20:00Z" },
  { id: "audit_06", actor: "Admin (Mock)", action: "settings.updated", target: "Mock system settings", reason: "Preview configuration review", timestamp: "2026-12-01T11:05:00Z" },
];

const clone = <T,>(value: T): T => structuredClone(value);
const succeed = <T,>(data: T): AdminServiceResult<T> => ({ ok: true, data: clone(data) });
const fail = <T,>(code: AdminFailure["error"]["code"], message: string): AdminServiceResult<T> => ({
  ok: false,
  error: { code, message },
});
const actorLabel = (actor: AdminRole) => actor === "super_admin" ? "Super Admin (Mock)" : "Admin (Mock)";
const timestamp = () => new Date("2026-12-03T12:00:00.000Z").toISOString();
const validReason = (reason: string) => reason.trim().length >= 10 && /[a-z]{3}/i.test(reason);

export function createMockAdminService(): AdminMockService {
  const users = clone(USER_FIXTURES);
  const providers = clone(INITIAL_PROVIDERS);
  let models = clone(INITIAL_MODELS);
  let prices = clone(INITIAL_PRICES);
  let adjustments: AdminCreditAdjustment[] = [];
  let settings = clone(INITIAL_SETTINGS);
  const flags = clone(INITIAL_FLAGS);
  let audit = clone(INITIAL_AUDIT);
  let sequence = 1;

  const recordAudit = (actor: AdminRole, action: string, target: string, reason: string) => {
    audit = [{
      id: `audit_local_${String(sequence++).padStart(3, "0")}`,
      actor: actorLabel(actor),
      action,
      target,
      reason: reason.trim(),
      timestamp: timestamp(),
    }, ...audit];
  };
  const query = <T,>(items: T, options?: AdminQueryOptions, emptyValue?: T): AdminServiceResult<T> => {
    if (options?.simulateError) return fail("UNAVAILABLE", "Unable to load isolated mock admin data.");
    if (options?.simulateEmpty && emptyValue !== undefined) return succeed(emptyValue);
    return succeed(items);
  };

  return {
    async getOverview(options) {
      if (options?.simulateError) return fail("UNAVAILABLE", "Unable to load mock operations overview.");
      if (options?.simulateEmpty) return fail("NOT_FOUND", "No operations overview fixtures are available.");
      const activeUsers = users.filter((user) => user.status === "active").length;
      const suspendedUsers = users.length - activeUsers;
      return succeed({
        userCount: users.length,
        activeUsers,
        suspendedUsers,
        enabledProviders: providers.filter((provider) => provider.enabled).length,
        activeModels: models.filter((model) => model.status === "active").length,
        creditsAvailable: users.reduce((total, user) => total + user.credits, 0),
        usageToday: INITIAL_USAGE.filter((item) => item.createdAt.startsWith("2026-12-03")).reduce((total, item) => total + item.requests, 0),
        spendToday: INITIAL_USAGE.filter((item) => item.createdAt.startsWith("2026-12-03")).reduce((total, item) => total + item.spend, 0),
        recentActions: audit.slice(0, 5),
        operationalHealth: [
          { name: "Inference relay", status: "healthy", latencyMs: 42, note: "Synthetic response time" },
          { name: "Credit ledger", status: "healthy", latencyMs: 18, note: "Mock reconciliation active" },
          { name: "Image adapter", status: "degraded", latencyMs: 860, note: "Synthetic elevated latency" },
        ],
      });
    },
    async listUsers(options) { return query(users, options, []); },
    async listProviders(options) { return query(providers, options, []); },
    async listModels(options) { return query(models, options, []); },
    async listPrices(options) { return query(prices, options, []); },
    async listCreditAdjustments(options) { return query(adjustments, options, []); },
    async listUsage(options) { return query(INITIAL_USAGE, options, []); },
    async listTraces(options) { return query(INITIAL_TRACES, options, []); },
    async getSettings(options) {
      if (options?.simulateError) return fail("UNAVAILABLE", "Unable to load mock settings.");
      return options?.simulateEmpty ? fail("NOT_FOUND", "No mock settings are configured.") : succeed(settings);
    },
    async listFeatureFlags(options) { return query(flags, options, []); },
    async listAudit(options) { return query(audit, options, []); },
    async setUserStatus(id, status, actor) {
      const user = users.find((item) => item.id === id);
      if (!user) return fail("NOT_FOUND", "Mock user was not found.");
      if (status !== "active" && status !== "suspended") return fail("VALIDATION_ERROR", "Choose a valid user status.");
      if (user.status === status) return succeed(user);
      user.status = status;
      recordAudit(actor, status === "suspended" ? "user.account.suspended" : "user.account.reactivated", user.name, `Mock account ${status}`);
      return succeed(user);
    },
    async setProviderEnabled(id, enabled, actor) {
      const provider = providers.find((item) => item.id === id);
      if (!provider) return fail("NOT_FOUND", "Mock provider was not found.");
      provider.enabled = enabled;
      provider.health = enabled && provider.health === "disabled" ? "healthy" : enabled ? provider.health : "disabled";
      recordAudit(actor, enabled ? "provider.enabled" : "provider.disabled", provider.name, `Mock provider ${enabled ? "enabled" : "disabled"}`);
      return succeed(provider);
    },
    async saveModel(model, actor) {
      const name = model.name.trim();
      const id = model.id.trim().toLowerCase();
      if (!/^[a-z0-9][a-z0-9-]{2,63}$/.test(id)) return fail("VALIDATION_ERROR", "Model ID must use 3–64 lowercase letters, numbers, or hyphens.");
      if (name.length < 3 || !providers.some((provider) => provider.id === model.providerId)) return fail("VALIDATION_ERROR", "Enter a model name and select an existing provider.");
      if (!model.capabilities.length || model.capabilities.some((capability) => !["chat", "live_voice", "image"].includes(capability))) return fail("VALIDATION_ERROR", "Choose at least one supported capability.");
      if (!Number.isFinite(model.creditsPerRequest) || model.creditsPerRequest <= 0 || model.creditsPerRequest > 10000) return fail("VALIDATION_ERROR", "Credits per request must be greater than zero and at most 10,000.");
      const next = { ...clone(model), id, name };
      for (const provider of providers) provider.modelIds = provider.modelIds.filter((modelId) => modelId !== id);
      providers.find((provider) => provider.id === next.providerId)?.modelIds.push(id);
      const index = models.findIndex((item) => item.id === id);
      if (index >= 0) models[index] = next;
      else models = [next, ...models];
      recordAudit(actor, index >= 0 ? "model.updated" : "model.created", name, `Model catalogue ${index >= 0 ? "updated" : "created"}`);
      return succeed(next);
    },
    async setModelStatus(id, status, actor) {
      const model = models.find((item) => item.id === id);
      if (!model) return fail("NOT_FOUND", "Mock model was not found.");
      model.status = status;
      recordAudit(actor, "model.status.changed", model.name, `Mock model status set to ${status}`);
      return succeed(model);
    },
    async savePrice(price, actor) {
      if (!models.some((model) => model.id === price.modelId)) return fail("VALIDATION_ERROR", "Select an existing catalogue model.");
      if (!/^v\d+\.\d+$/.test(price.version.trim())) return fail("VALIDATION_ERROR", "Use a version such as v1.0.");
      if (!Number.isFinite(price.credits) || price.credits <= 0 || price.credits > 10000) return fail("VALIDATION_ERROR", "Price must be greater than zero and at most 10,000 credits.");
      if (!["chat", "live_voice", "image"].includes(price.capability) || !["1K tokens", "minute", "image", "request"].includes(price.unit)) return fail("VALIDATION_ERROR", "Choose a supported capability and unit.");
      if (!models.find((model) => model.id === price.modelId)?.capabilities.includes(price.capability)) return fail("VALIDATION_ERROR", "The selected model does not support this capability.");
      if (!["current", "scheduled", "archived"].includes(price.status) || !Number.isFinite(Date.parse(price.effectiveAt))) return fail("VALIDATION_ERROR", "Choose a supported pricing status and a valid effective date.");
      if (prices.some((item) => item.modelId === price.modelId && item.version === price.version && item.id !== price.id)) return fail("VALIDATION_ERROR", "That pricing version already exists for this model.");
      const next = { ...clone(price), id: price.id || `price_local_${String(sequence).padStart(3, "0")}`, version: price.version.trim() };
      if (next.status === "current") {
        prices = prices.map((item) => item.modelId === next.modelId && item.capability === next.capability && item.id !== next.id && item.status === "current"
          ? { ...item, status: "archived" }
          : item);
      }
      const index = prices.findIndex((item) => item.id === next.id);
      if (index >= 0) prices[index] = next;
      else prices = [next, ...prices];
      recordAudit(actor, index >= 0 ? "pricing.version.updated" : "pricing.version.created", `${models.find((model) => model.id === next.modelId)?.name} · ${next.version}`, `Pricing ${next.status} version ${next.version}`);
      return succeed(next);
    },
    async adjustCredits(accountId, amount, direction, reason, actor) {
      const user = users.find((item) => item.id === accountId);
      if (!user) return fail("NOT_FOUND", "Choose an existing mock account.");
      if (!Number.isFinite(amount) || amount <= 0 || amount > 50000 || Math.round(amount * 1000) !== amount * 1000) return fail("VALIDATION_ERROR", "Enter a positive amount up to 50,000 credits, with at most three decimal places.");
      if (!validReason(reason)) return fail("VALIDATION_ERROR", "Add a meaningful reason of at least 10 characters.");
      const delta = direction === "grant" ? amount : -amount;
      if (user.credits + delta < 0) return fail("VALIDATION_ERROR", "The deduction cannot exceed the account's available credits.");
      user.credits += delta;
      const adjustment: AdminCreditAdjustment = {
        id: `credit_local_${String(sequence++).padStart(3, "0")}`,
        accountId: user.id,
        accountName: user.name,
        amount: delta,
        balanceAfter: user.credits,
        reason: reason.trim(),
        actor: actorLabel(actor),
        createdAt: timestamp(),
      };
      adjustments = [adjustment, ...adjustments];
      recordAudit(actor, `credit.adjustment.${direction === "grant" ? "granted" : "deducted"}`, user.name, reason);
      return succeed(adjustment);
    },
    async saveSettings(next, actor) {
      if (!models.some((model) => model.id === next.defaultModelId)) return fail("VALIDATION_ERROR", "Choose an existing default model.");
      if (!Number.isInteger(next.maxRequestsPerMinute) || next.maxRequestsPerMinute < 1 || next.maxRequestsPerMinute > 10000) return fail("VALIDATION_ERROR", "Requests per minute must be an integer from 1 to 10,000.");
      if (!Number.isInteger(next.traceRetentionDays) || next.traceRetentionDays < 1 || next.traceRetentionDays > 90) return fail("VALIDATION_ERROR", "Trace retention must be an integer from 1 to 90 days.");
      settings = clone(next);
      recordAudit(actor, "settings.updated", "Mock system settings", "Validated settings preview");
      return succeed(settings);
    },
    async setFeatureFlag(key, enabled, actor) {
      if (actor !== "super_admin") return fail("FORBIDDEN", "This mock feature-flag control is reserved for Super Admin preview.");
      const flag = flags.find((item) => item.key === key);
      if (!flag) return fail("NOT_FOUND", "Mock feature flag was not found.");
      flag.enabled = enabled;
      recordAudit(actor, "feature_flag.updated", key, `Mock feature flag ${enabled ? "enabled" : "disabled"}`);
      return succeed(flag);
    },
  };
}

export const getAdminScenarioOptions = (scenario: AdminPreviewScenario): AdminQueryOptions => ({
  simulateEmpty: scenario === "empty",
  simulateError: scenario === "error",
});
