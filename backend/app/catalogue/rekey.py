import asyncio

from app.catalogue.secrets import PostgresSecrets
from app.core.config import load_settings
from app.db.session import Database


async def reencrypt_provider_credentials() -> int:
    settings = load_settings()
    database = Database(settings)
    try:
        store = PostgresSecrets(*settings.provider_encryption_keyring())
        async with database.sessions.begin() as db:
            count = await store.reencrypt_all(db)
        return count
    finally:
        await database.close()


def main() -> None:
    count = asyncio.run(reencrypt_provider_credentials())
    print(f"Re-encrypted {count} provider credential value(s).")


if __name__ == "__main__":
    main()
