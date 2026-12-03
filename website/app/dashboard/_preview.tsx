import { notFound } from "next/navigation";
import { connection } from "next/server";

import { isDashboardPreviewEnabled } from "@/lib/env";

export async function requireDashboardPreview() {
  await connection();
  if (!isDashboardPreviewEnabled(process.env)) notFound();
}
