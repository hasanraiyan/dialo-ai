import { createServer } from "node:https";
import { readFileSync } from "node:fs";
import next from "next";

const app = next({ dev: false, hostname: "app.dialo.localhost", port: 3443 });
await app.prepare();
const handler = app.getRequestHandler();

createServer({
  cert: readFileSync(process.env.DIALO_E2E_CERT),
  key: readFileSync(process.env.DIALO_E2E_KEY),
}, handler).listen(3443, "127.0.0.1");
