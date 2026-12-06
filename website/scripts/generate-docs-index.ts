import fs from "node:fs";
import path from "node:path";
import MiniSearch from "minisearch";

const DOCS_DIR = path.resolve(process.cwd(), "content/docs");
const OUT_FILE = path.resolve(process.cwd(), "lib/docs-index.generated.json");

function collectMdxFiles(dir: string): string[] {
  const out: string[] = [];
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) out.push(...collectMdxFiles(full));
    else if (entry.isFile() && entry.name.endsWith(".mdx")) out.push(full);
  }
  return out.sort();
}

function toDocPath(file: string): string {
  const rel = path.relative(DOCS_DIR, file).replace(/\\/g, "/").replace(/\.mdx$/, "");
  if (rel === "index") return "/docs";
  if (rel.endsWith("/index")) return `/docs/${rel.slice(0, -6)}`;
  return `/docs/${rel}`;
}

const docs = collectMdxFiles(DOCS_DIR).map((file) => {
  const raw = fs.readFileSync(file, "utf8");
  const m = raw.match(/^---\r?\n([\s\S]*?)\r?\n---\r?\n([\s\S]*)$/);
  const fm = m?.[1] ?? "";
  const body = (m?.[2] ?? raw).trim();
  const title = fm.match(/^title:\s*(.+)$/m)?.[1]?.trim() || "Dialo Docs";
  const description = fm.match(/^description:\s*(.+)$/m)?.[1]?.trim() || "";
  return { id: toDocPath(file), title, description, body };
});

const mini = new MiniSearch({
  fields: ["title", "description", "body"],
  storeFields: ["id", "title", "description"],
});
mini.addAll(docs);

fs.mkdirSync(path.dirname(OUT_FILE), { recursive: true });
fs.writeFileSync(OUT_FILE, JSON.stringify({ docs, index: mini.toJSON() }), "utf8");
console.log(`Generated ${OUT_FILE} (${docs.length} docs indexed with MiniSearch).`);
