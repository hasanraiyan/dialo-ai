import type {
  AccountProfile,
  ConversationDetail,
  CreditSummary,
  CreditTransaction,
  DeviceSession,
  ModelCatalogueItem,
  RequestUsage,
  SystemHealthItem,
  TracePlaceholder,
} from "@/lib/services/types";

export const MOCK_ACCOUNT_PROFILE: AccountProfile = Object.freeze({
  id: "usr_demo_01",
  displayName: "Amina Rahman",
  email: "amina.demo@dialo.example",
  role: "user",
  status: "active",
  cloudHistoryOptIn: false,
  createdAt: "2026-11-15T09:30:00Z",
});

const gemini: ModelCatalogueItem = {
  id: "gemini-2.5-flash",
  name: "Gemini 2.5 Flash",
  provider: "Google Gemini",
  capabilities: ["chat", "live_voice"],
  status: "active",
  creditsPerRequest: 2,
  prices: [
    { capability: "chat", credits: 2, unit: "1K tokens" },
    { capability: "live_voice", credits: 4, unit: "minute" },
  ],
};

const openAi: ModelCatalogueItem = {
  id: "gpt-4o-mini",
  name: "GPT-4o Mini",
  provider: "OpenAI",
  capabilities: ["chat"],
  status: "active",
  creditsPerRequest: 3,
  prices: [{ capability: "chat", credits: 3, unit: "1K tokens" }],
};

const imagen: ModelCatalogueItem = {
  id: "imagen-3-fast",
  name: "Imagen 3 Fast",
  provider: "Google Gemini",
  capabilities: ["image"],
  status: "degraded",
  creditsPerRequest: 10,
  prices: [{ capability: "image", credits: 10, unit: "image" }],
};

export const MOCK_MODEL_CATALOGUE: ReadonlyArray<ModelCatalogueItem> = [
  gemini,
  openAi,
  imagen,
  {
    id: "gemini-2.5-pro-preview",
    name: "Gemini 2.5 Pro (Beta Hold)",
    provider: "Google Gemini",
    capabilities: ["chat"],
    status: "disabled",
    creditsPerRequest: 12,
    prices: [{ capability: "chat", credits: 12, unit: "1K tokens" }],
  },
];

type UsageSeed = [
  model: ModelCatalogueItem,
  capability: RequestUsage["capability"],
  units: number,
  status?: RequestUsage["status"],
];

const usageSeeds: UsageSeed[] = [
  [imagen, "image", 2],
  [gemini, "chat", 3000],
  [gemini, "live_voice", 4],
  [openAi, "chat", 0, "failed"],
  [openAi, "chat", 6000],
  [imagen, "image", 1],
  [gemini, "chat", 4000],
  [gemini, "live_voice", 3],
  [openAi, "chat", 4000],
  [imagen, "image", 0, "cancelled"],
  [imagen, "image", 1],
  [gemini, "live_voice", 2],
  [gemini, "chat", 2000],
  [openAi, "chat", 4000],
];

const usageUnits: Record<RequestUsage["capability"], RequestUsage["unit"]> = {
  chat: "tokens",
  live_voice: "minutes",
  image: "images",
};

export const MOCK_USAGE: ReadonlyArray<RequestUsage> = usageSeeds.map(
  ([model, capability, units, status = "completed"], index) => {
    const price = model.prices.find((item) => item.capability === capability);
    const billingQuantity = price?.unit === "1K tokens" ? units / 1000 : units;
    return {
      id: `req_demo_${String(index + 1).padStart(2, "0")}`,
      modelId: model.id,
      modelName: model.name,
      provider: model.provider,
      capability,
      createdAt: new Date(Date.UTC(2026, 11, 3, 9 - index * 5, 40)).toISOString(),
      units,
      unit: usageUnits[capability],
      credits: status === "completed" ? billingQuantity * (price?.credits ?? 0) : 0,
      status,
    };
  }
);

const starterGrantCredits = 1000;
const reservedCredits = 24;
const usedCredits = MOCK_USAGE.reduce((total, record) => total + record.credits, 0);

export const MOCK_CREDIT_SUMMARY: CreditSummary = Object.freeze({
  availableCredits: starterGrantCredits - usedCredits - reservedCredits,
  reservedCredits,
  starterGrantCredits,
  usedCredits,
  unitLabel: "Dialo Credits",
  resetPolicy: "One-time beta starter grant",
});

const starterGrant: CreditTransaction = {
  id: "txn_demo_grant",
  type: "starter_grant",
  credits: starterGrantCredits,
  balance: starterGrantCredits,
  description: "Beta starter grant",
  createdAt: MOCK_ACCOUNT_PROFILE.createdAt,
};

export const MOCK_TRANSACTIONS: ReadonlyArray<CreditTransaction> = [
  ...MOCK_USAGE.toReversed().reduce<CreditTransaction[]>((ledger, record) => {
    if (record.credits > 0) {
      ledger.push({
        id: record.id.replace("req_", "txn_"),
        type: "usage",
        credits: -record.credits,
        balance: (ledger.at(-1)?.balance ?? starterGrantCredits) - record.credits,
        description: `${record.modelName} usage`,
        createdAt: record.createdAt,
      });
    }
    return ledger;
  }, []).toReversed(),
  starterGrant,
];

const conversationSeeds = [
  { title: "Plan a weekend reading list", reply: "Start with a short novel, an essay collection, and one book outside your usual genre.", modelId: gemini.id, tokens: 412 },
  { title: "Outline a product update", reply: "Lead with the release date, summarize the main change, then give readers a link to the setup guide.", modelId: openAi.id, tokens: 285 },
  { title: "Compare study routines", reply: "Try a short daily recall session and finish the week by reviewing the topics you found hardest.", modelId: gemini.id, tokens: 340 },
  { title: "Draft a workshop agenda", reply: "Set aside ten minutes for introductions, thirty for the activity, and ten for questions.", modelId: openAi.id, tokens: 302 },
  { title: "Organize a design checklist", reply: "Review content hierarchy, keyboard interaction, loading states and contrast before handoff.", modelId: gemini.id, tokens: 422 },
  { title: "Brainstorm a garden layout", reply: "Group plants by water needs and keep a clear path between the raised beds.", modelId: gemini.id, tokens: 255 },
  { title: "Turn notes into a project brief", reply: "Define the goal, audience, scope, milestones and how the team will measure completion.", modelId: openAi.id, tokens: 496 },
  { title: "Choose a format for a team retrospective", reply: "Ask what helped, what slowed the team down, and which one change to try next.", modelId: gemini.id, tokens: 380 },
] as const;

export const MOCK_CLOUD_HISTORY: ReadonlyArray<ConversationDetail> = conversationSeeds.map(
  ({ title, reply, modelId, tokens }, index) => {
    const id = `hist_${String(index + 1).padStart(2, "0")}`;
    const createdAt = new Date(Date.UTC(2026, 11, 3, 8 - index * 7, 15)).toISOString();
    return {
      id,
      title,
      modelId,
      createdAt,
      tokenCount: tokens,
      messages: [
        { id: `${id}_user`, role: "user", text: `${title}.`, createdAt },
        { id: `${id}_assistant`, role: "assistant", text: reply, createdAt },
      ],
    };
  }
);

export const MOCK_DEVICE_SESSIONS: ReadonlyArray<DeviceSession> = [
  { id: "session_demo_01", deviceLabel: "Chrome on Windows", createdAt: "2026-12-02T11:15:00Z", lastActiveAt: "2026-12-03T09:42:00Z", current: true, status: "active" },
  { id: "session_demo_02", deviceLabel: "Dialo on Pixel 8", createdAt: "2026-11-30T08:25:00Z", lastActiveAt: "2026-12-03T08:20:00Z", current: false, status: "active" },
  { id: "session_demo_03", deviceLabel: "Chrome on macOS", createdAt: "2026-11-22T15:45:00Z", lastActiveAt: "2026-11-29T17:10:00Z", current: false, status: "revoked" },
];

export const MOCK_TRACE_PLACEHOLDERS: ReadonlyArray<TracePlaceholder> =
  MOCK_USAGE.slice(0, 3).map((record, index) => ({
    id: `trace_demo_${index + 1}`,
    requestId: record.id,
    label: `${record.modelName} request`,
    createdAt: record.createdAt,
  }));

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
