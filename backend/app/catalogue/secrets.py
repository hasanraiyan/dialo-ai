import re
from pathlib import Path
from typing import Literal

from pydantic import BaseModel, ConfigDict, SecretStr, model_validator

from app.catalogue.schemas import PublicID

_SECRET_REF = re.compile(
    r"projects/(?:[a-z][a-z0-9-]{4,28}[a-z0-9]|[0-9]+)/secrets/"
    r"[A-Za-z0-9_-]{1,255}/versions/[1-9][0-9]*"
)


class CredentialUnavailable(Exception):
    def __init__(self) -> None:
        super().__init__("Provider credential unavailable.")


class ProviderSettings(BaseModel):
    model_config = ConfigDict(hide_input_in_errors=True, extra="forbid")

    openai_base_url: Literal["https://api.openai.com/v1"] = "https://api.openai.com/v1"
    gemini_base_url: Literal["https://generativelanguage.googleapis.com/v1beta"] = (
        "https://generativelanguage.googleapis.com/v1beta"
    )
    openai_api_key: SecretStr | None = None
    gemini_api_key: SecretStr | None = None
    secret_references: dict[PublicID, str] = {}

    @model_validator(mode="after")
    def valid_references(self) -> "ProviderSettings":
        if any(not _SECRET_REF.fullmatch(ref) for ref in self.secret_references.values()):
            raise ValueError("provider references must identify a numeric Secret Manager version")
        if len(set(self.secret_references.values())) != len(self.secret_references):
            raise ValueError("provider references must be unique")
        return self


class Credentials:
    def __init__(
        self,
        settings: ProviderSettings,
        *,
        local: bool,
        mount_dir: Path = Path("/var/run/dialo-provider-secrets"),
    ) -> None:
        self.settings = settings
        self.local = local
        self.mount_dir = mount_dir

    def validate(self, adapter: str, reference: str) -> None:
        if self.local and adapter in {"openai", "gemini"} and reference == f"env:{adapter}":
            return
        if (
            _SECRET_REF.fullmatch(reference)
            and self.settings.secret_references.get(adapter) == reference
        ):
            return
        raise CredentialUnavailable()

    def resolve(self, adapter: str, reference: str) -> SecretStr:
        self.validate(adapter, reference)
        try:
            if reference.startswith("env:"):
                key = {
                    "openai": self.settings.openai_api_key,
                    "gemini": self.settings.gemini_api_key,
                }[adapter]
                value = key.get_secret_value() if key else ""
            else:
                with (self.mount_dir / adapter).open(encoding="ascii") as secret_file:
                    value = secret_file.read(4097).strip()
        except (OSError, UnicodeError):
            raise CredentialUnavailable() from None
        if not re.fullmatch(r"[!-~]{1,4096}", value):
            raise CredentialUnavailable()
        return SecretStr(value)
