import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { LiveAdmin, type RoleModelView } from "@/components/live/admin";

const session = vi.hoisted(() => ({ api: { request: vi.fn() }, profile: { role: "admin" } }));
vi.mock("@/components/live/session", () => ({ useSession: () => session }));

const roleModels: RoleModelView[] = [
  {
    id: "voice",
    role: "voice",
    provider_id: "voice",
    display_name: "Voice model",
    model_name: "gemini-3.8-live",
    provider_type: "gemini",
    capabilities: ["live", "live_audio_input", "live_audio_output"],
    base_url: "https://generativelanguage.googleapis.com",
    configured: true,
    api_key_configured: true,
    env_base_url: "DIALO_VOICE_BASE_URL",
    env_api_key: "DIALO_VOICE_API_KEY",
  },
  {
    id: "llm",
    role: "llm",
    provider_id: "llm",
    display_name: "LLM (DeepSeek via Superlinked Serverless)",
    model_name: "deepseek-ai/DeepSeek-V4.1-Flash-1017",
    provider_type: "openai-compatible",
    capabilities: ["chat", "chat_streaming", "chat_structured_output", "chat_tools"],
    base_url: "https://api.superlinked.com/v1",
    configured: true,
    api_key_configured: true,
    env_base_url: "DIALO_LLM_BASE_URL",
    env_api_key: "DIALO_LLM_API_KEY",
  },
  {
    id: "image-gen",
    role: "image-gen",
    provider_id: "image-gen",
    display_name: "Image Generation model",
    model_name: "black-forest-labs/flux.1.1-pro",
    provider_type: "openai-compatible",
    capabilities: ["image"],
    base_url: null,
    configured: false,
    api_key_configured: false,
    env_base_url: "DIALO_IMAGE_GEN_BASE_URL",
    env_api_key: "DIALO_IMAGE_GEN_API_KEY",
  },
  {
    id: "image-edit",
    role: "image-edit",
    provider_id: "image-edit",
    display_name: "Image Edit model",
    model_name: "black-forest-labs/flux.1.1-pro",
    provider_type: "openai-compatible",
    capabilities: ["image_edit"],
    base_url: "https://api.openai.com/v1",
    configured: true,
    api_key_configured: true,
    env_base_url: "DIALO_IMAGE_EDIT_BASE_URL",
    env_api_key: "DIALO_IMAGE_EDIT_API_KEY",
  },
];

beforeEach(() => {
  session.profile.role = "admin";
  session.api.request.mockReset().mockImplementation(async (url: string) => {
    if (url === "/admin/models") return roleModels;
    const match = roleModels.find((item) => url === `/admin/models/${item.id}`);
    if (match) return match;
    throw new Error("Unexpected route " + url);
  });
});

describe("live simplified 4-role model view", () => {
  it("renders the 4 hardcoded model roles with provider type and env var status", async () => {
    render(<LiveAdmin section="models" />);

    expect(await screen.findByRole("heading", { name: "Voice model" })).toBeVisible();
    expect(screen.getByRole("heading", { name: "LLM (DeepSeek via Superlinked Serverless)" })).toBeVisible();
    expect(screen.getByRole("heading", { name: "Image Generation model" })).toBeVisible();
    expect(screen.getByRole("heading", { name: "Image Edit model" })).toBeVisible();

    expect(screen.getByText(/DIALO_LLM_BASE_URL, DIALO_LLM_API_KEY/)).toBeVisible();
    expect(screen.getAllByText("Configured").length).toBe(3);
    expect(screen.getByText("Missing env vars")).toBeVisible();

    expect(screen.queryByRole("button", { name: "Add model" })).toBeNull();
    expect(screen.queryByRole("button", { name: "Add provider" })).toBeNull();
    expect(screen.queryByLabelText(/API key/i)).toBeNull();
  });

  it("inspects an individual role via GET /admin/models/{id}", async () => {
    const user = userEvent.setup();
    render(<LiveAdmin section="models" />);

    await screen.findByRole("heading", { name: "LLM (DeepSeek via Superlinked Serverless)" });
    const inspectButtons = screen.getAllByRole("button", { name: "Inspect role" });
    await user.click(inspectButtons[1]);

    const detail = await screen.findByRole("region", { name: "Role configuration details" });
    expect(detail).toHaveTextContent("deepseek-ai/DeepSeek-V4.1-Flash-1017");
    expect(detail).toHaveTextContent("DIALO_LLM_BASE_URL");
    expect(session.api.request).toHaveBeenCalledWith("/admin/models/llm", expect.anything());
  });
});
