import type { Metadata } from "next";

export function publicMetadata(path: string, title: string, description: string): Metadata {
  const socialTitle = path === "/" ? title : `${title} | Dialo`;
  return {
    title: path === "/" ? { absolute: title } : title,
    description,
    alternates: { canonical: path },
    openGraph: {
      type: "website",
      siteName: "Dialo",
      title: socialTitle,
      description,
      url: path,
      images: [{ url: "/opengraph-image", width: 1200, height: 630, alt: "Dialo, the Android assistant and SIM dialer" }],
    },
    twitter: {
      card: "summary_large_image",
      title: socialTitle,
      description,
      images: ["/opengraph-image"],
    },
  };
}
