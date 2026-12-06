import fs from "node:fs";
import path from "node:path";

const DOCS_DIR = path.resolve(process.cwd(), "content/docs");
const PUBLIC_DIR = path.resolve(process.cwd(), "public");

function collectMdxFiles(dir: string): string[] {
  const out: string[] = [];
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) out.push(...collectMdxFiles(full));
    else if (entry.isFile() && entry.name.endsWith(".mdx")) out.push(full);
  }
  return out.sort();
}

function parseFrontmatter(raw: string): { title: string; description: string; body: string } {
  const m = raw.match(/^---\r?\n([\s\S]*?)\r?\n---\r?\n([\s\S]*)$/);
  if (!m) return { title: "Dialo Docs", description: "", body: raw };
  const fm = m[1];
  const body = m[2].trim();
  const title = fm.match(/^title:\s*(.+)$/m)?.[1]?.trim() || "Dialo Docs";
  const description = fm.match(/^description:\s*(.+)$/m)?.[1]?.trim() || "";
  return { title, description, body };
}

function toDocPath(file: string): string {
  const rel = path.relative(DOCS_DIR, file).replace(/\\/g, "/").replace(/\.mdx$/, "");
  if (rel === "index") return "/docs";
  if (rel.endsWith("/index")) return `/docs/${rel.slice(0, -6)}`;
  return `/docs/${rel}`;
}

const files = collectMdxFiles(DOCS_DIR);
const indexLines = ["# Dialo Documentation", "", "## Pages", ""];
const fullSections: string[] = ["# Dialo Full Documentation", ""];

for (const file of files) {
  const raw = fs.readFileSync(file, "utf8");
  const { title, description, body } = parseFrontmatter(raw);
  const url = toDocPath(file);
  indexLines.push(`- [${title}](${url})${description ? `: ${description}` : ""}`);
  fullSections.push(`## ${title} (${url})`, "", description, "", body, "", "---", "");
}

fs.mkdirSync(PUBLIC_DIR, { recursive: true });
fs.writeFileSync(path.join(PUBLIC_DIR, "llms.txt"), indexLines.join("\n") + "\n", "utf8");
fs.writeFileSync(path.join(PUBLIC_DIR, "llms-full.txt"), fullSections.join("\n") + "\n", "utf8");
console.log(`Generated llms.txt and llms-full.txt (${files.length} pages).`);
