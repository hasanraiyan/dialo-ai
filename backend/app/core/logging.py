import json
import logging
from contextvars import ContextVar
from datetime import UTC, datetime
from logging.config import dictConfig

request_id_context: ContextVar[str | None] = ContextVar("request_id", default=None)
_HTTP_EVENTS = {"request_completed", "internal_error"}
_ERROR_EVENTS = {"validation_error", "http_error", "policy_unavailable"}
_AUTH_ERROR_EVENTS = {"unauthorized", "identity_unavailable"}


class JsonFormatter(logging.Formatter):
    def format(self, record: logging.LogRecord) -> str:
        # Log only application-owned events and metadata. Library messages, arguments and
        # exception text can contain credentials, URLs, SQL parameters or request content.
        is_http_event = (
            record.name == "app.core.middleware"
            and isinstance(record.msg, str)
            and record.msg in _HTTP_EVENTS
        )
        is_error_event = (
            record.name == "app.core.errors"
            and isinstance(record.msg, str)
            and record.msg in _ERROR_EVENTS
        )
        is_auth_error_event = (
            record.name == "app.auth.http"
            and isinstance(record.msg, str)
            and record.msg in _AUTH_ERROR_EVENTS
        )
        is_config_event = (
            record.name == "app.main" and record.msg == "database_tls_configuration_error"
        )
        is_secret_event = (
            record.name == "app.catalogue.secrets"
            and record.msg == "provider_secret_cleanup_pending"
        )
        is_chat_event = record.name == "app.chat.service" and record.msg in (
            "chat_reserved",
            "chat_accounting_pending",
        )
        is_live_event = record.name == "app.live.service" and record.msg in (
            "live_started",
            "live_accounting_pending",
        )
        is_image_event = record.name == "app.images.service" and record.msg in (
            "image_reserved",
            "image_accounting_pending",
        )
        data: dict[str, object] = {
            "timestamp": datetime.fromtimestamp(record.created, UTC).isoformat(),
            "severity": record.levelname,
            "logger": record.name,
            "event": record.msg
            if (
                is_http_event
                or is_error_event
                or is_auth_error_event
                or is_config_event
                or is_secret_event
                or is_chat_event
                or is_live_event
                or is_image_event
            )
            else "library_log",
            "request_id": request_id_context.get(),
        }
        if is_http_event:
            for field in ("method", "route", "status", "duration_ms"):
                data[field] = record.__dict__.get(field)
            if record.msg == "internal_error":
                for field in ("error_type", "traceback"):
                    if (value := record.__dict__.get(field)) is not None:
                        data[field] = value
        if is_error_event or is_auth_error_event:
            for field in ("method", "route", "status", "code"):
                data[field] = record.__dict__.get(field)
            if record.msg == "validation_error":
                data["errors"] = record.__dict__.get("errors")
            elif (
                record.msg == "http_error"
                and (detail := record.__dict__.get("detail")) is not None
            ):
                data["detail"] = detail
        if is_chat_event or is_live_event or is_image_event:
            data["inference_id"] = record.__dict__.get("inference_id")
        return json.dumps(data)


def configure_logging(level: str) -> None:
    dictConfig(
        {
            "version": 1,
            "disable_existing_loggers": False,
            "formatters": {"json": {"()": JsonFormatter}},
            "handlers": {
                "stderr": {
                    "class": "logging.StreamHandler",
                    "formatter": "json",
                    "stream": "ext://sys.stderr",
                }
            },
            "root": {"handlers": ["stderr"], "level": level},
        }
    )
