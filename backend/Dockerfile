FROM python:3.12-slim-bookworm@sha256:44cf1793efa7c7a476bb0f2cff81443f4a072c90c1cb127e2924933daa3e8c64

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    DIALO_ENVIRONMENT=production \
    DIALO_HOST=0.0.0.0 \
    PORT=8080

WORKDIR /srv/dialo

COPY requirements.lock ./
RUN python -m pip install --disable-pip-version-check --no-cache-dir \
        --only-binary=:all: --require-hashes -r requirements.lock \
    && groupadd --gid 10001 dialo \
    && useradd --uid 10001 --gid 10001 --no-create-home --no-log-init dialo

COPY app ./app
COPY alembic.ini ./
COPY alembic ./alembic

USER 10001:10001
EXPOSE 8080
STOPSIGNAL SIGTERM
CMD ["python", "-m", "app"]
