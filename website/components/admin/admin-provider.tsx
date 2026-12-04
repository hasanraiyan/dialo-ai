"use client";

import * as React from "react";

import {
  createMockAdminService,
  type AdminMockService,
  type AdminPreviewScenario,
  type AdminRole,
  type AdminServiceResult,
} from "@/lib/admin-mock";

interface AdminContextValue {
  service: AdminMockService;
  scenario: AdminPreviewScenario;
  setScenario: (scenario: AdminPreviewScenario) => void;
  role: AdminRole;
  setRole: (role: AdminRole) => void;
  revision: number;
  notice: { message: string; kind: "success" | "error" } | null;
  clearNotice: () => void;
  mutate: <T,>(result: Promise<AdminServiceResult<T>>, successMessage: string) => Promise<AdminServiceResult<T>>;
}

const AdminContext = React.createContext<AdminContextValue | null>(null);

export function AdminProvider({ children }: { children: React.ReactNode }) {
  const [service] = React.useState(createMockAdminService);
  const [scenario, setScenario] = React.useState<AdminPreviewScenario>("fixtures");
  const [role, setRole] = React.useState<AdminRole>("admin");
  const [revision, setRevision] = React.useState(0);
  const [notice, setNotice] = React.useState<AdminContextValue["notice"]>(null);

  const mutate = React.useCallback<AdminContextValue["mutate"]>(async (result, successMessage) => {
    const response = await result;
    if (response.ok) {
      setRevision((value) => value + 1);
      setNotice({ message: successMessage, kind: "success" });
    } else {
      setNotice({ message: response.error.message, kind: "error" });
    }
    return response;
  }, []);

  const value = React.useMemo<AdminContextValue>(() => ({
    service,
    scenario,
    setScenario,
    role,
    setRole,
    revision,
    notice,
    clearNotice: () => setNotice(null),
    mutate,
  }), [service, scenario, role, revision, notice, mutate]);

  return <AdminContext.Provider value={value}>{children}</AdminContext.Provider>;
}

export function useAdmin() {
  const context = React.useContext(AdminContext);
  if (!context) throw new Error("useAdmin must be used within AdminProvider.");
  return context;
}
