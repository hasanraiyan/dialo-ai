"""Export the public Voice API contract for SDK generation."""

import json

from fastapi.openapi.utils import get_openapi

from app.api.voice import router


def main() -> None:
    schema = get_openapi(title="Dialo Voice API", version="1.0.0", routes=router.routes)
    print(json.dumps(schema, indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
