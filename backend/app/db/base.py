from sqlalchemy.orm import DeclarativeBase


class Base(DeclarativeBase):
    """Metadata shared by backend models and Alembic."""
