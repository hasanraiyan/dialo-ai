import {
  MOCK_ACCOUNT_PROFILE,
  MOCK_CLOUD_HISTORY,
  MOCK_CREDIT_SUMMARY,
  MOCK_DEVICE_SESSIONS,
  MOCK_MODEL_CATALOGUE,
  MOCK_SYSTEM_HEALTH,
  MOCK_TRACE_PLACEHOLDERS,
  MOCK_TRANSACTIONS,
  MOCK_USAGE,
} from "@/lib/services/mock-fixtures";
import type {
  AccountProfile,
  AccountPreferences,
  AccountService,
  AdminService,
  CatalogueService,
  CloudHistoryItem,
  ConversationDetail,
  CreditSummary,
  ModelCatalogueItem,
  QueryOptions,
  ServiceErrorCode,
  ServiceResult,
  SystemHealthItem,
} from "@/lib/services/types";

function failure(code: ServiceErrorCode, message: string): ServiceResult<never> {
  return {
    ok: false,
    error: {
      code,
      message,
    },
  };
}

function list<T>(
  records: ReadonlyArray<T>,
  options: QueryOptions | undefined,
  errorMessage: string
): ServiceResult<ReadonlyArray<T>> {
  if (options?.simulateError) return failure("UNAVAILABLE", errorMessage);
  return { ok: true, data: options?.simulateEmpty ? [] : structuredClone(records) };
}

export class MockAccountService implements AccountService {
  private profile: AccountProfile = { ...MOCK_ACCOUNT_PROFILE };
  private traceContentOptIn = false;
  private conversations = [...MOCK_CLOUD_HISTORY];
  private sessions = structuredClone([...MOCK_DEVICE_SESSIONS]);

  async getProfile(
    options?: QueryOptions
  ): Promise<ServiceResult<AccountProfile>> {
    if (options?.simulateError) {
      return failure("UNAVAILABLE", "Unable to load mock account profile.");
    }
    return { ok: true, data: { ...this.profile } };
  }

  async getCreditSummary(
    options?: QueryOptions
  ): Promise<ServiceResult<CreditSummary>> {
    if (options?.simulateError) {
      return failure("UNAVAILABLE", "Unable to load mock credit summary.");
    }
    return { ok: true, data: { ...MOCK_CREDIT_SUMMARY } };
  }

  async listCloudHistory(
    options?: QueryOptions
  ): Promise<ServiceResult<ReadonlyArray<CloudHistoryItem>>> {
    const items = this.profile.cloudHistoryOptIn
      ? this.conversations.map(({ id, title, modelId, createdAt, tokenCount }) => ({
          id, title, modelId, createdAt, tokenCount,
        }))
      : [];
    return list(items, options, "Unable to load mock cloud history.");
  }

  async updateHistoryOptIn(
    optIn: boolean
  ): Promise<ServiceResult<AccountProfile>> {
    this.profile = { ...this.profile, cloudHistoryOptIn: optIn };
    return { ok: true, data: { ...this.profile } };
  }

  async getPreferences(options?: QueryOptions): Promise<ServiceResult<AccountPreferences>> {
    if (options?.simulateError) {
      return failure("UNAVAILABLE", "Unable to load mock preferences.");
    }
    return {
      ok: true,
      data: {
        cloudHistoryOptIn: this.profile.cloudHistoryOptIn,
        traceContentOptIn: this.traceContentOptIn,
      },
    };
  }

  async updateTraceConsent(optIn: boolean): Promise<ServiceResult<AccountPreferences>> {
    this.traceContentOptIn = optIn;
    return this.getPreferences();
  }

  async listUsage(options?: QueryOptions) {
    return list(MOCK_USAGE, options, "Unable to load mock usage.");
  }

  async listTransactions(options?: QueryOptions) {
    return list(MOCK_TRANSACTIONS, options, "Unable to load mock transactions.");
  }

  async getConversation(
    id: string,
    options?: QueryOptions
  ): Promise<ServiceResult<ConversationDetail>> {
    if (options?.simulateError) return failure("UNAVAILABLE", "Unable to load mock conversation.");
    const item = this.profile.cloudHistoryOptIn && !options?.simulateEmpty
      ? this.conversations.find((conversation) => conversation.id === id)
      : undefined;
    return item
      ? { ok: true, data: structuredClone(item) }
      : failure("NOT_FOUND", "Conversation is unavailable in this preview.");
  }

  async deleteConversation(accountId: string, id: string): Promise<ServiceResult<null>> {
    const index = accountId === this.profile.id && this.profile.cloudHistoryOptIn
      ? this.conversations.findIndex((conversation) => conversation.id === id)
      : -1;
    if (index === -1) {
      return failure("NOT_FOUND", "Conversation is unavailable in this preview.");
    }
    this.conversations.splice(index, 1);
    return { ok: true, data: null };
  }

  async listSessions(options?: QueryOptions) {
    return list(this.sessions, options, "Unable to load mock sessions.");
  }

  async revokeSession(accountId: string, id: string): Promise<ServiceResult<null>> {
    const session = accountId === this.profile.id
      ? this.sessions.find((item) => item.id === id)
      : undefined;
    if (!session) return failure("NOT_FOUND", "Session is unavailable in this preview.");
    if (session.current) {
      return failure("VALIDATION_ERROR", "The current preview session cannot be revoked here.");
    }
    session.status = "revoked";
    return { ok: true, data: null };
  }

  async listTraces(options?: QueryOptions) {
    return list(MOCK_TRACE_PLACEHOLDERS, options, "Unable to load mock trace placeholders.");
  }

  async previewAccountDeletion(accountId: string): Promise<ServiceResult<{ previewOnly: true }>> {
    if (accountId !== this.profile.id) {
      return failure("NOT_FOUND", "Account is unavailable in this preview.");
    }
    return { ok: true, data: { previewOnly: true } };
  }
}

export class MockCatalogueService implements CatalogueService {
  async listModels(
    options?: QueryOptions & { includeDisabled?: boolean }
  ): Promise<ServiceResult<ReadonlyArray<ModelCatalogueItem>>> {
    const models = options?.includeDisabled
      ? MOCK_MODEL_CATALOGUE
      : MOCK_MODEL_CATALOGUE.filter((model) => model.status !== "disabled");
    return list(models, options, "Unable to load mock model catalogue.");
  }
}

export class MockAdminService implements AdminService {
  async listSystemHealth(
    options?: QueryOptions
  ): Promise<ServiceResult<ReadonlyArray<SystemHealthItem>>> {
    return list(MOCK_SYSTEM_HEALTH, options, "Unable to load mock system health.");
  }

  async listAllModels(
    options?: QueryOptions
  ): Promise<ServiceResult<ReadonlyArray<ModelCatalogueItem>>> {
    return list(MOCK_MODEL_CATALOGUE, options, "Unable to load mock admin model list.");
  }
}
