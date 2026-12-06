import hashlib
import hmac
import json
import unittest

import httpx

from dialo import AsyncDialo, Dialo, DialoApiError, verify_webhook

CALL = {
    "id": "call-1",
    "call_id": "call-1",
    "device_id": "phone",
    "status": "accepted",
    "phone_state": "idle",
    "agent_state": "idle",
    "connected_duration_seconds": 0,
    "max_duration_seconds": 180,
    "terminal": False,
    "mode": "native",
    "created_at": "2026-12-06T00:00:00Z",
}

OPTIONS = {"api_key": "test-only", "base_url": "https://dialo.example.test"}


class ClientTests(unittest.TestCase):
    def test_creation_retry_preserves_request_and_key(self):
        attempts = []

        def handler(request):
            self.assertEqual(request.url.path, "/api/v1/calls")
            self.assertEqual(request.headers["authorization"], "Bearer test-only")
            attempts.append(
                (request.headers["idempotency-key"], json.loads(request.content))
            )
            if len(attempts) == 1:
                return httpx.Response(503, headers={"Retry-After": "0"})
            return httpx.Response(202, json=CALL)

        with Dialo(**OPTIONS, transport=httpx.MockTransport(handler)) as client:
            created = client.calls.create(
                "+12025550123", "phone", idempotency_key="example"
            )
            self.assertEqual(created.id, "call-1")
        self.assertEqual(len(attempts), 2)
        self.assertEqual(attempts[0], attempts[1])
        self.assertEqual(attempts[0][0], "example")

    def test_cancel_does_not_retry_and_exposes_request_id(self):
        attempts = []

        def handler(request):
            attempts.append(request)
            return httpx.Response(
                503, json={"error": {"code": "unavailable", "request_id": "req-1"}}
            )

        with (
            Dialo(**OPTIONS, transport=httpx.MockTransport(handler)) as client,
            self.assertRaises(DialoApiError) as error,
        ):
            client.calls.cancel("call-1")
        self.assertEqual(error.exception.request_id, "req-1")
        self.assertEqual(len(attempts), 1)

    def test_webhook_signature(self):
        body = b'{"id":"evt_1"}'
        secret = "whsec_test"
        digest = hmac.new(secret.encode(), b"100." + body, hashlib.sha256).hexdigest()
        header = f"t=100,v1={digest}"
        self.assertTrue(verify_webhook(body, header, secret, now=150))
        self.assertFalse(verify_webhook(body + b" ", header, secret, now=150))
        self.assertFalse(verify_webhook(body, header, secret, now=500))


class AsyncClientTests(unittest.IsolatedAsyncioTestCase):
    async def test_pagination_and_wait(self):
        polls = 0

        async def handler(request):
            nonlocal polls
            if request.url.path.endswith("/call-1"):
                polls += 1
                return httpx.Response(200, json={**CALL, "terminal": polls == 2})
            before = request.url.params.get("before")
            return httpx.Response(
                200,
                json={
                    "calls": [{**CALL, "id": before or "first"}],
                    "next_cursor": None if before else "second",
                },
            )

        async with AsyncDialo(
            **OPTIONS, transport=httpx.MockTransport(handler)
        ) as client:
            self.assertEqual(
                [call.id async for call in client.calls.iterate()], ["first", "second"]
            )
            self.assertTrue(
                (await client.calls.wait("call-1", poll_interval=0.001)).terminal
            )
