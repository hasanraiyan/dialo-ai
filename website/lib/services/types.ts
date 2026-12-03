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
  cloudHistoryOptIn: boolean;
  createdAt: string;
}

export interface CreditSummary {
  availableCredits: number;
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

export type ModelCapability = "chat" | "live_voice" | "image";
export type ModelStatus = "active" | "degraded" | "disabled";

export interface ModelCatalogueItem {
  id: string;
  name: string;
  provider: string;
  capabilities: ReadonlyArray<ModelCapability>;
  status: ModelStatus;
  creditsPerRequest: number;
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
}

export interface CatalogueService {
  listModels(
    options?: QueryOptions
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
