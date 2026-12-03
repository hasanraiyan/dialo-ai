import sys

import uvicorn

from app.core.config import ConfigurationError, load_settings
from app.core.logging import configure_logging
from app.live.protocol import MAX_CLIENT_FRAME
from app.main import create_app


def main() -> None:
    try:
        settings = load_settings()
        app = create_app(settings)
    except ConfigurationError as exc:
        sys.exit(str(exc))

    configure_logging(settings.log_level)
    uvicorn.run(
        app,
        host=settings.host,
        port=settings.port,
        http="h11",
        ws="websockets",
        ws_max_size=MAX_CLIENT_FRAME,
        ws_max_queue=1,
        ws_per_message_deflate=False,
        log_config=None,
        access_log=False,
        proxy_headers=False,
        server_header=False,
        timeout_graceful_shutdown=15,
    )


if __name__ == "__main__":
    main()
