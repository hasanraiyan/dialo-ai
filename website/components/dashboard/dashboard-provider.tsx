"use client";

import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useState,
  type ReactNode,
} from "react";

import {
  createMockServices,
  type QueryOptions,
  type ServiceResult,
  type WebsiteServices,
} from "@/lib/services";

export type DashboardScenario = "fixtures" | "loading" | "empty" | "error";

interface DashboardContextValue {
  services: WebsiteServices;
  scenario: DashboardScenario;
  setScenario: (scenario: DashboardScenario) => void;
  resetScenario: () => void;
  revision: number;
  refresh: () => void;
}

const DashboardContext = createContext<DashboardContextValue | null>(null);

export function DashboardProvider({
  children,
  services: injectedServices,
}: {
  children: ReactNode;
  services?: WebsiteServices;
}) {
  const [services] = useState(() => injectedServices ?? createMockServices());
  const [scenario, setScenario] = useState<DashboardScenario>("fixtures");
  const [revision, setRevision] = useState(0);
  const refresh = useCallback(() => setRevision((value) => value + 1), []);
  const resetScenario = useCallback(() => setScenario("fixtures"), []);

  return (
    <DashboardContext.Provider
      value={{ services, scenario, setScenario, resetScenario, revision, refresh }}
    >
      {children}
    </DashboardContext.Provider>
  );
}

export function useDashboard() {
  const context = useContext(DashboardContext);
  if (!context) throw new Error("DashboardProvider is required.");
  return context;
}

type DashboardLoader<T> = (
  services: WebsiteServices,
  options: QueryOptions,
) => Promise<ServiceResult<T>>;

export type DashboardQuery<T> = (
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "ready"; data: T }
) & { retry: () => void };

export function useDashboardQuery<T>(load: DashboardLoader<T>): DashboardQuery<T> {
  const { services, scenario, revision, resetScenario, refresh } = useDashboard();
  const request = useMemo(
    () => ({ services, scenario, revision, load }),
    [services, scenario, revision, load],
  );
  const [response, setResponse] = useState<{
    request: typeof request;
    result: ServiceResult<T>;
  } | null>(null);

  useEffect(() => {
    if (request.scenario === "loading") return;

    let active = true;
    void Promise.resolve()
      .then(() => request.load(request.services, {
        simulateEmpty: request.scenario === "empty",
        simulateError: request.scenario === "error",
      }))
      .then((result) => {
        if (active) setResponse({ request, result });
      })
      .catch(() => {
        if (!active) return;
        setResponse({
          request,
          result: {
            ok: false,
            error: { code: "UNAVAILABLE", message: "Unable to load preview data." },
          },
        });
      });
    return () => { active = false; };
  }, [request]);

  const retry = () => { resetScenario(); refresh(); };
  if (request !== response?.request) return { status: "loading", retry };
  if (!response.result.ok) {
    return { status: "error", message: response.result.error.message, retry };
  }
  return { status: "ready", data: response.result.data, retry };
}
