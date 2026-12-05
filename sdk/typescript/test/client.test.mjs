import assert from "node:assert/strict";
import test from "node:test";
import { Dialo, DialoApiError, DialoTimeoutError } from "../dist/index.js";

const call = {
  id: "call-id",
  call_id: "call-id",
  device_id: "device-id",
  status: "accepted",
  terminal: false,
  mode: "native",
  created_at: "2026-12-05T00:00:00Z",
  phone_state: "idle",
  agent_state: "idle",
  connected_duration_seconds: 0,
  max_duration_seconds: 180,
};

const input = { to: "+12025550123", device_id: "device-id", mode: "native" };

function client(fetch, options = {}) {
  return new Dialo({
    baseUrl: "https://dialo.example.test",
    apiKey: "test-secret",
    fetch,
    ...options,
  });
}

test("call creation keeps its authorization, body and idempotency key across retries", async () => {
  const requests = [];
  const dialo = client(async (request, init) => {
    assert.equal(request.url, "https://dialo.example.test/api/v1/calls");
    assert.equal(request.headers.get("authorization"), "Bearer test-secret");
    assert.equal(request.method, "POST");
    assert.equal(init.redirect, "error");
    requests.push({ key: request.headers.get("idempotency-key"), body: await request.json() });
    return requests.length === 1
      ? new Response("try again", { status: 503, headers: { "Retry-After": "0" } })
      : Response.json(call, { status: 202 });
  });
  assert.deepEqual(await dialo.calls.create(input), call);
  assert.equal(requests.length, 2);
  assert.match(requests[0].key, /^[0-9a-f-]{36}$/);
  assert.deepEqual(requests, [{ key: requests[0].key, body: input }, requests[0]]);
});

test("hangup surfaces structured errors without retrying the control request", async () => {
  let attempts = 0;
  const dialo = client(async () => {
    attempts += 1;
    return Response.json(
      { error: { code: "service_unavailable", message: "Unavailable", request_id: "req-1" } },
      { status: 503 },
    );
  });
  await assert.rejects(dialo.calls.hangup(call.id), (error) => {
    assert.ok(error instanceof DialoApiError);
    assert.equal(error.status, 503);
    assert.equal(error.code, "service_unavailable");
    assert.equal(error.requestId, "req-1");
    return true;
  });
  assert.equal(attempts, 1);
});

test("iterates cursor pages and forwards encoded identifiers", async () => {
  const seen = [];
  const dialo = client(async (request) => {
    const url = new URL(request.url);
    seen.push(url.pathname + url.search);
    if (url.pathname.endsWith("/sims")) return Response.json([]);
    const first = !url.searchParams.has("before");
    return Response.json({
      calls: [{ ...call, id: first ? "newer" : "older" }],
      next_cursor: first ? "next" : null,
    });
  });
  const ids = [];
  for await (const item of dialo.calls.iterate({ limit: 1 })) ids.push(item.id);
  await dialo.devices.sims("device with space");
  assert.deepEqual(ids, ["newer", "older"]);
  assert.deepEqual(seen, [
    "/api/v1/calls?limit=1",
    "/api/v1/calls?limit=1&before=next",
    "/api/v1/devices/device%20with%20space/sims",
  ]);
});

test("wait returns a terminal snapshot and honors caller cancellation", async () => {
  let polls = 0;
  const dialo = client(async () => {
    polls += 1;
    return Response.json({ ...call, terminal: polls === 2 });
  });
  assert.equal((await dialo.calls.wait(call.id, { pollIntervalMs: 1 })).terminal, true);
  assert.equal(polls, 2);
  const controller = new AbortController();
  const reason = new Error("cancelled by caller");
  controller.abort(reason);
  await assert.rejects(dialo.calls.wait(call.id, { signal: controller.signal }), reason);
  assert.equal(polls, 2);
});

test("request timeout stops all attempts and is distinguishable from an API failure", async () => {
  let attempts = 0;
  const dialo = client(
    async (_request, options) => {
      attempts += 1;
      return new Promise((resolve, reject) => {
        const timer = setTimeout(() => resolve(Response.json([])), 500);
        options.signal.addEventListener("abort", () => {
          clearTimeout(timer);
          reject(options.signal.reason);
        }, { once: true });
      });
    },
    { timeoutMs: 20 },
  );
  await assert.rejects(dialo.devices.list(), DialoTimeoutError);
  assert.equal(attempts, 1);
});

test("timeout includes the time spent reading the response body", async () => {
  const dialo = client(
    async (_request, { signal }) => {
      const body = new ReadableStream({
        start(controller) {
          const timer = setTimeout(() => controller.close(), 500);
          signal.addEventListener("abort", () => {
            clearTimeout(timer);
            controller.error(signal.reason);
          }, { once: true });
        },
      });
      return new Response(body, { headers: { "Content-Type": "application/json" } });
    },
    { timeoutMs: 20 },
  );
  await assert.rejects(dialo.devices.list(), DialoTimeoutError);
});
