import type {
  AccountProfile,
  CloudHistoryItem,
  CreditSummary,
  ModelCatalogueItem,
  SystemHealthItem,
} from "@/lib/services/types";

export const MOCK_ACCOUNT_PROFILE: AccountProfile = Object.freeze({
  id: "usr_demo_01",
  displayName: "Amina Rahman",
  email: "amina.demo@dialo.example",
  role: "user",
  cloudHistoryOptIn: false,
  createdAt: "2026-11-15T09:30:00Z",
});

export const MOCK_CREDIT_SUMMARY: CreditSummary = Object.freeze({
  availableCredits: 840,
  starterGrantCredits: 1000,
  usedCredits: 160,
  unitLabel: "Dialo Credits",
  resetPolicy: "One-time beta starter grant",
});

export const MOCK_CLOUD_HISTORY: ReadonlyArray<CloudHistoryItem> = Object.freeze([
  Object.freeze({
    id: "hist_01",
    title: "Summarize morning call follow-ups",
    modelId: "gemini-2.5-flash",
    createdAt: "2026-12-01T10:15:00Z",
    tokenCount: 412,
  }),
  Object.freeze({
    id: "hist_02",
    title: "Draft appointment confirmation SMS",
    modelId: "gpt-4o-mini",
    createdAt: "2026-12-02T14:40:00Z",
    tokenCount: 285,
  }),
  Object.freeze({
    id: "hist_03",
    title: "Generate contact avatar banner",
    modelId: "imagen-3-fast",
    createdAt: "2026-12-03T08:05:00Z",
    tokenCount: 120,
  }),
]);

export const MOCK_MODEL_CATALOGUE: ReadonlyArray<ModelCatalogueItem> =
  Object.freeze([
    Object.freeze({
      id: "gemini-2.5-flash",
      name: "Gemini 2.5 Flash",
      provider: "Google Gemini",
      capabilities: Object.freeze(["chat", "live_voice"] as const),
      status: "active",
      creditsPerRequest: 2,
    }),
    Object.freeze({
      id: "gpt-4o-mini",
      name: "GPT-4o Mini",
      provider: "OpenAI",
      capabilities: Object.freeze(["chat"] as const),
      status: "active",
      creditsPerRequest: 3,
    }),
    Object.freeze({
      id: "imagen-3-fast",
      name: "Imagen 3 Fast",
      provider: "Google Gemini",
      capabilities: Object.freeze(["image"] as const),
      status: "degraded",
      creditsPerRequest: 10,
    }),
    Object.freeze({
      id: "gemini-2.5-pro-preview",
      name: "Gemini 2.5 Pro (Beta Hold)",
      provider: "Google Gemini",
      capabilities: Object.freeze(["chat"] as const),
      status: "disabled",
      creditsPerRequest: 12,
    }),
  ]);

export const MOCK_SYSTEM_HEALTH: ReadonlyArray<SystemHealthItem> = Object.freeze(
  [
    Object.freeze({
      id: "sys_gateway",
      component: "Inference Relay Gateway",
      status: "healthy",
      latencyMs: 42,
      notes: "Mock fixture: nominal response time",
    }),
    Object.freeze({
      id: "sys_ledger",
      component: "Credit Ledger & Reservations",
      status: "healthy",
      latencyMs: 18,
      notes: "Mock fixture: idempotent settlement active",
    }),
    Object.freeze({
      id: "sys_image",
      component: "Image Generation Adapter",
      status: "degraded",
      latencyMs: 310,
      notes: "Mock fixture: elevated upstream latency",
    }),
    Object.freeze({
      id: "sys_legacy",
      component: "Legacy Webhook Bridge",
      status: "disabled",
      latencyMs: 0,
      notes: "Mock fixture: disabled in beta",
    }),
  ]
);
