# Dialo Voice SDK for Python

Install from this checkout with `python -m pip install ./sdk/python`. The
package targets Python 3.11 and later.

```python
import os

from dialo import Dialo

with Dialo(
    api_key=os.environ["DIALO_API_KEY"], base_url=os.environ["DIALO_API_ORIGIN"]
) as client:
    device = client.devices.list()[0]
    call = client.calls.create(
        to="+12025550123",
        device_id=device.device_id,
        mode="native",
        idempotency_key="appointment-123",
    )
    print(client.calls.wait(call.id).status)
```

Use `AsyncDialo` in async applications with `async with` and `await` on its
methods. Both clients support paginated call history, lifecycle events,
cancellation, hangup, and structured API errors. Reads and call creation can
retry. Pass a stable idempotency key to repeat a call request across processes.

Use `verify_webhook(raw_body, signature_header, secret)` before parsing webhook
JSON. Enforce event ID deduplication in your handler.
