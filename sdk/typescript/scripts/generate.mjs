import { execFileSync } from "node:child_process";
import { writeFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import openapiTS, { astToString } from "openapi-typescript";

const cwd = fileURLToPath(new URL("../../../backend/", import.meta.url));
const schema = execFileSync(
  process.env.DIALO_PYTHON ?? "python3",
  ["-m", "app.developer.openapi"],
  { cwd, encoding: "utf8" },
);
const types = await openapiTS(JSON.parse(schema), {
  alphabetize: true,
});
await writeFile(
  new URL("../src/schema.ts", import.meta.url),
  "// Generated from the Dialo Voice API. Run npm run generate to update.\n\n" + astToString(types),
);
