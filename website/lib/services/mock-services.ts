import {
  MOCK_ACCOUNT_PROFILE,
  MOCK_CLOUD_HISTORY,
  MOCK_CREDIT_SUMMARY,
  MOCK_MODEL_CATALOGUE,
  MOCK_SYSTEM_HEALTH,
} from "@/lib/services/mock-fixtures";
import type {
  AccountProfile,
  AccountService,
  AdminService,
  CatalogueService,
  CloudHistoryItem,
  CreditSummary,
  ModelCatalogueItem,
  QueryOptions,
  ServiceResult,
  SystemHealthItem,
} from "@/lib/services/types";

function simulatedError<T>(message: string): ServiceResult<T> {
  return {
    ok: false,
    error: {
      code: "UNAVAILABLE",
      message,
    },
  };
}

export class MockAccountService implements AccountService {
  private profile: AccountProfile = { ...MOCK_ACCOUNT_PROFILE };

  async getProfile(
    options?: QueryOptions
  ): Promise<ServiceResult<AccountProfile>> {
    if (options?.simulateError) {
      return simulatedError("Unable to load mock account profile.");
    }
    return { ok: true, data: { ...this.profile } };
  }

  async getCreditSummary(
    options?: QueryOptions
  ): Promise<ServiceResult<CreditSummary>> {
    if (options?.simulateError) {
      return simulatedError("Unable to load mock credit summary.");
    }
    return { ok: true, data: { ...MOCK_CREDIT_SUMMARY } };
  }

  async listCloudHistory(
    options?: QueryOptions
  ): Promise<ServiceResult<ReadonlyArray<CloudHistoryItem>>> {
    if (options?.simulateError) {
      return simulatedError("Unable to load mock cloud history.");
    }
    if (options?.simulateEmpty) {
      return { ok: true, data: [] };
    }
    return { ok: true, data: [...MOCK_CLOUD_HISTORY] };
  }

  async updateHistoryOptIn(
    optIn: boolean
  ): Promise<ServiceResult<AccountProfile>> {
    this.profile = { ...this.profile, cloudHistoryOptIn: optIn };
    return { ok: true, data: { ...this.profile } };
  }
}

export class MockCatalogueService implements CatalogueService {
  async listModels(
    options?: QueryOptions
  ): Promise<ServiceResult<ReadonlyArray<ModelCatalogueItem>>> {
    if (options?.simulateError) {
      return simulatedError("Unable to load mock model catalogue.");
    }
    if (options?.simulateEmpty) {
      return { ok: true, data: [] };
    }
    return {
      ok: true,
      data: MOCK_MODEL_CATALOGUE.filter((model) => model.status !== "disabled"),
    };
  }
}

export class MockAdminService implements AdminService {
  async listSystemHealth(
    options?: QueryOptions
  ): Promise<ServiceResult<ReadonlyArray<SystemHealthItem>>> {
    if (options?.simulateError) {
      return simulatedError("Unable to load mock system health.");
    }
    if (options?.simulateEmpty) {
      return { ok: true, data: [] };
    }
    return { ok: true, data: [...MOCK_SYSTEM_HEALTH] };
  }

  async listAllModels(
    options?: QueryOptions
  ): Promise<ServiceResult<ReadonlyArray<ModelCatalogueItem>>> {
    if (options?.simulateError) {
      return simulatedError("Unable to load mock admin model list.");
    }
    if (options?.simulateEmpty) {
      return { ok: true, data: [] };
    }
    return { ok: true, data: [...MOCK_MODEL_CATALOGUE] };
  }
}
