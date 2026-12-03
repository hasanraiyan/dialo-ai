export type AccountRole = "user" | "admin";

export type ServiceErrorCode =
  | "NOT_FOUND"
  | "UNAVAILABLE"
  | "VALIDATION_ERROR";

export type ServiceResult<T> =
  | { ok: true; data: T }
  | { ok: false; error: { code: ServiceErrorCode; message: string } };

export interface AccountProfile {
  id: string;
  displayName: string;
  email: string;
  role: AccountRole;
  status: "active";
  cloudHistoryOptIn: boolean;
  createdAt: string;
}

export interface CreditSummary {
  availableCredits: number;
  reservedCredits: number;
  starterGrantCredits: number;
  usedCredits: number;
  unitLabel: string;
  resetPolicy: string;
}

export interface CloudHistoryItem {
  id: string;
  title: string;
  modelId: string;
  createdAt: string;
  tokenCount: number;
}

export interface ConversationMessage {
  id: string;
  role: "user" | "assistant";
  text: string;
  createdAt: string;
}

export interface ConversationDetail extends CloudHistoryItem {
  messages: ReadonlyArray<ConversationMessage>;
}

export type ModelCapability = "chat" | "live_voice" | "image";
export type ModelStatus = "active" | "degraded" | "disabled";

export interface ModelPrice {
  capability: ModelCapability;
  credits: number;
  unit: "1K tokens" | "minute" | "image" | "request";
}

export interface ModelCatalogueItem {
  id: string;
  name: string;
  provider: string;
  capabilities: ReadonlyArray<ModelCapability>;
  status: ModelStatus;
  creditsPerRequest: number;
  prices: ReadonlyArray<ModelPrice>;
}

export interface RequestUsage {
  id: string;
  modelId: string;
  modelName: string;
  provider: string;
  capability: ModelCapability;
  createdAt: string;
  units: number;
  unit: "tokens" | "minutes" | "images";
  credits: number;
  status: "completed" | "failed" | "cancelled";
}

export interface CreditTransaction {
  id: string;
  type: "starter_grant" | "usage" | "adjustment";
  credits: number;
  balance: number;
  description: string;
  createdAt: string;
}

export interface DeviceSession {
  id: string;
  deviceLabel: string;
  createdAt: string;
  lastActiveAt: string;
  current: boolean;
  status: "active" | "revoked";
}

export interface AccountPreferences {
  cloudHistoryOptIn: boolean;
  traceContentOptIn: boolean;
}

export interface TracePlaceholder {
  id: string;
  requestId: string;
  label: string;
  createdAt: string;
}

export interface SystemHealthItem {
  id: string;
  component: string;
  status: "healthy" | "degraded" | "disabled";
  latencyMs: number;
  notes: string;
}

export interface QueryOptions {
  simulateEmpty?: boolean;
  simulateError?: boolean;
}

export interface AccountService {
  getProfile(options?: QueryOptions): Promise<ServiceResult<AccountProfile>>;
  getCreditSummary(options?: QueryOptions): Promise<ServiceResult<CreditSummary>>;
  listCloudHistory(
    options?: QueryOptions
  ): Promise<ServiceResult<ReadonlyArray<CloudHistoryItem>>>;
  updateHistoryOptIn(
    optIn: boolean
  ): Promise<ServiceResult<AccountProfile>>;
  getPreferences(options?: QueryOptions): Promise<ServiceResult<AccountPreferences>>;
  updateTraceConsent(optIn: boolean): Promise<ServiceResult<AccountPreferences>>;
  listUsage(options?: QueryOptions): Promise<ServiceResult<ReadonlyArray<RequestUsage>>>;
  listTransactions(options?: QueryOptions): Promise<ServiceResult<ReadonlyArray<CreditTransaction>>>;
  getConversation(id: string, options?: QueryOptions): Promise<ServiceResult<ConversationDetail>>;
  deleteConversation(accountId: string, id: string): Promise<ServiceResult<null>>;
  listSessions(options?: QueryOptions): Promise<ServiceResult<ReadonlyArray<DeviceSession>>>;
  revokeSession(accountId: string, id: string): Promise<ServiceResult<null>>;
  listTraces(options?: QueryOptions): Promise<ServiceResult<ReadonlyArray<TracePlaceholder>>>;
  previewAccountDeletion(accountId: string): Promise<ServiceResult<{ previewOnly: true }>>;
}

export interface CatalogueService {
  listModels(
    options?: QueryOptions & { includeDisabled?: boolean }
  ): Promise<ServiceResult<ReadonlyArray<ModelCatalogueItem>>>;
}

export interface AdminService {
  listSystemHealth(
    options?: QueryOptions
  ): Promise<ServiceResult<ReadonlyArray<SystemHealthItem>>>;
  listAllModels(
    options?: QueryOptions
  ): Promise<ServiceResult<ReadonlyArray<ModelCatalogueItem>>>;
}
