import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";

import Home, { metadata as homeMetadata } from "@/app/(public)/page";
import Cloud from "@/app/(public)/cloud/page";
import Docs from "@/app/(public)/docs/page";
import Download from "@/app/(public)/download/page";
import Features from "@/app/(public)/features/page";
import Privacy from "@/app/(public)/privacy/page";
import Support from "@/app/(public)/support/page";
import Terms from "@/app/(public)/terms/page";

describe("public website", () => {
  it.each([
    [Home, /android assistant and sim dialer/i],
    [Cloud, "Cloud and BYOK"],
    [Docs, "Documentation"],
    [Download, "Download and beta access"],
    [Features, "Features"],
    [Privacy, "Privacy policy draft"],
    [Support, "Support"],
    [Terms, "Terms draft"],
  ] as const)("renders a page heading", (Page, heading) => {
    render(<Page />);
    expect(screen.getByRole("heading", { level: 1, name: heading })).toBeVisible();
  });

  it("routes the primary CTA to truthful beta availability", () => {
    const { unmount } = render(<Home />);
    expect(screen.getByRole("link", { name: "Check beta availability" })).toHaveAttribute("href", "/download");
    unmount();

    render(<Download />);
    expect(screen.getByText(/download link is pending verification/i)).toBeVisible();
    expect(screen.getByText(/preregistration is currently closed/i)).toBeVisible();
    expect(screen.getAllByRole("link")).toHaveLength(1);
  });

  it.each([Privacy, Terms])("marks legal copy for owner review", (Page) => {
    render(<Page />);
    expect(screen.getByText("Draft for owner review before publication.")).toBeVisible();
  });

  it("configures an image for social previews", () => {
    expect(homeMetadata.openGraph).toMatchObject({
      url: "/",
      images: [{ url: "/opengraph-image", width: 1200, height: 630 }],
    });
    expect(homeMetadata.twitter).toMatchObject({ card: "summary_large_image" });
  });
});
