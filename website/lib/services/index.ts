import {
  MockAccountService,
  MockAdminService,
  MockCatalogueService,
} from "@/lib/services/mock-services";
import type {
  AccountService,
  AdminService,
  CatalogueService,
} from "@/lib/services/types";

export * from "@/lib/services/types";

export interface WebsiteServices {
  account: AccountService;
  catalogue: CatalogueService;
  admin: AdminService;
}

export function createMockServices(): WebsiteServices {
  return {
    account: new MockAccountService(),
    catalogue: new MockCatalogueService(),
    admin: new MockAdminService(),
  };
}

export const services: WebsiteServices = createMockServices();
