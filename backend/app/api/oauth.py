import base64
from html import escape
from urllib.parse import parse_qs, urlencode
from uuid import UUID

from fastapi import APIRouter, Form, HTTPException, Query, Request
from fastapi.responses import HTMLResponse, RedirectResponse, Response

from app.auth.http import Current, Db
from app.mcp_oauth.schemas import (
    ALL_MCP_SCOPES,
    ConsentRequest,
    ConsentResponse,
    DynamicClientRegisterRequest,
    DynamicClientRegisterResponse,
    OAuthGrantOut,
    TokenResponse,
)
from app.mcp_oauth.service import (
    ensure_cimd_or_registered_client,
    exchange_authorization_code,
    issue_consent_and_code,
    list_user_grants,
    refresh_access_token,
    register_dcr_client,
    revoke_token_or_grant,
)

router = APIRouter(tags=["oauth"])


def _base_url(request: Request) -> str:
    proto = request.headers.get("x-forwarded-proto", "").split(",")[0].strip()
    host = request.headers.get("x-forwarded-host", "").split(",")[0].strip()
    if proto in {"http", "https"} and (host or request.url.netloc):
        return f"{proto}://{host or request.url.netloc}".rstrip("/")
    return str(request.base_url).rstrip("/")


@router.get("/.well-known/oauth-authorization-server")
@router.get("/.well-known/oauth-authorization-server/mcp")
async def oauth_authorization_server_metadata(request: Request) -> dict[str, object]:
    base = _base_url(request)
    return {
        "issuer": base,
        "authorization_endpoint": f"{base}/oauth/authorize",
        "token_endpoint": f"{base}/oauth/token",
        "registration_endpoint": f"{base}/oauth/register",
        "revocation_endpoint": f"{base}/oauth/revoke",
        "scopes_supported": list(ALL_MCP_SCOPES),
        "response_types_supported": ["code"],
        "grant_types_supported": ["authorization_code", "refresh_token"],
        "code_challenge_methods_supported": ["S256"],
        "token_endpoint_auth_methods_supported": ["none", "private_key_jwt"],
        "client_id_metadata_document_supported": True,
    }


@router.get("/.well-known/oauth-protected-resource")
@router.get("/.well-known/oauth-protected-resource/mcp")
async def oauth_protected_resource_metadata(request: Request) -> dict[str, object]:
    base = _base_url(request)
    return {
        "resource": f"{base}/mcp",
        "authorization_servers": [base],
        "scopes_supported": list(ALL_MCP_SCOPES),
        "bearer_methods_supported": ["header"],
    }


@router.post("/oauth/register", response_model=DynamicClientRegisterResponse, status_code=201)
async def oauth_register_endpoint(
    payload: DynamicClientRegisterRequest, db: Db
) -> DynamicClientRegisterResponse:
    return await register_dcr_client(db, payload)


@router.get("/oauth/authorize", response_model=None)
async def oauth_authorize_page(
    request: Request,
    db: Db,
    client_id: str = Query(..., min_length=1, max_length=256),
    redirect_uri: str = Query(..., min_length=1, max_length=2048),
    response_type: str = Query("code"),
    code_challenge: str = Query(..., min_length=43, max_length=256),
    code_challenge_method: str = Query("S256"),
    scope: str = Query("devices:read calls:read calls:write"),
    state: str | None = Query(None),
    resource: str | None = Query(None),
) -> Response:
    if response_type != "code" or code_challenge_method != "S256":
        raise HTTPException(400, detail="unsupported_response_type")
    client = await ensure_cimd_or_registered_client(db, client_id, redirect_uri)

    auth_settings = getattr(request.app.state.settings, "auth", None)
    browser_origins = getattr(auth_settings, "browser_origins", ()) if auth_settings else ()
    if browser_origins:
        req_host = request.headers.get("x-forwarded-host", request.url.netloc).lower()
        is_local_req = "localhost" in req_host or "127.0.0.1" in req_host
        selected_origin = (
            browser_origins[0]
            if is_local_req
            else next(
                (o for o in browser_origins if "localhost" not in o and "127.0.0.1" not in o),
                browser_origins[0],
            )
        )
        params: dict[str, str] = {
            "client_id": client_id,
            "client_name": client.client_name,
            "redirect_uri": redirect_uri,
            "code_challenge": code_challenge,
            "code_challenge_method": code_challenge_method,
            "scope": scope,
        }
        if state:
            params["state"] = state
        if resource:
            params["resource"] = resource
        target = f"{selected_origin.rstrip('/')}/oauth/authorize?{urlencode(params)}"
        return RedirectResponse(url=target, status_code=302)

    safe_name = escape(client.client_name)
    safe_scopes = escape(scope)
    safe_state = escape(state or "")
    html = (
        "<!doctype html><html><head><meta charset='utf-8'>"
        "<title>Authorize Dialo Telephony Access</title></head>"
        "<body style='font-family:sans-serif;max-width:520px;margin:40px auto;padding:16px'>"
        f"<h2>Authorize {safe_name}</h2>"
        "<p>This AI client is requesting permission to place or inspect phone calls "
        "through your Dialo smartphone.</p>"
        f"<p><strong>Requested scopes:</strong> {safe_scopes}</p>"
        f"<p><strong>Client ID:</strong> <code>{escape(client_id)}</code></p>"
        f"<p><strong>State:</strong> <code>{safe_state}</code></p>"
        "<p>Sign in with Google on Dialo and submit consent to "
        "<code>POST /oauth/authorize/consent</code>.</p>"
        "</body></html>"
    )
    return HTMLResponse(html)


@router.post("/oauth/authorize/consent", response_model=ConsentResponse)
@router.post("/api/v1/oauth/authorize/consent", response_model=ConsentResponse)
async def oauth_authorize_consent(
    payload: ConsentRequest,
    principal: Current,
    db: Db,
) -> ConsentResponse:
    return await issue_consent_and_code(db, principal.user.id, payload)


@router.post("/oauth/token", response_model=TokenResponse)
async def oauth_token_endpoint(
    request: Request,
    db: Db,
) -> TokenResponse:
    content_type = request.headers.get("content-type", "").lower()
    raw_body = (await request.body()).decode("utf-8", errors="replace")
    data: dict[str, str] = {}
    if "application/json" in content_type:
        import json

        parsed_json = json.loads(raw_body or "{}")
        if isinstance(parsed_json, dict):
            data = {str(k): str(v) for k, v in parsed_json.items() if v is not None}
    else:
        parsed_form = parse_qs(raw_body, keep_blank_values=True)
        data = {k: v[0] for k, v in parsed_form.items() if v}

    client_id = data.get("client_id", "").strip()
    if not client_id:
        assertion = data.get("client_assertion", "").strip()
        if assertion:
            try:
                import jwt as pyjwt

                unverified = pyjwt.decode(assertion, options={"verify_signature": False})
                if isinstance(unverified, dict):
                    client_id = str(unverified.get("sub") or unverified.get("iss") or "").strip()
            except Exception:
                client_id = ""
    if not client_id:
        auth = request.headers.get("authorization", "")
        scheme, _, b64 = auth.partition(" ")
        if scheme.lower() == "basic" and b64:
            try:
                decoded = base64.b64decode(b64.strip()).decode("utf-8")
                client_id = decoded.partition(":")[0].strip()
            except Exception:
                client_id = ""

    grant_type = data.get("grant_type", "").strip()
    if not grant_type or not client_id:
        raise HTTPException(400, detail="invalid_request")

    if grant_type == "authorization_code":
        code = data.get("code", "").strip()
        redirect_uri = data.get("redirect_uri", "").strip()
        code_verifier = data.get("code_verifier", "").strip()
        if not code or not redirect_uri or not code_verifier:
            raise HTTPException(400, detail="invalid_request")
        return await exchange_authorization_code(
            db,
            code=code,
            client_id=client_id,
            redirect_uri=redirect_uri,
            code_verifier=code_verifier,
        )
    if grant_type == "refresh_token":
        refresh_token = data.get("refresh_token", "").strip()
        if not refresh_token:
            raise HTTPException(400, detail="invalid_request")
        return await refresh_access_token(db, refresh_token=refresh_token, client_id=client_id)
    raise HTTPException(400, detail="unsupported_grant_type")


@router.post("/oauth/revoke", status_code=204)
async def oauth_revoke_endpoint(
    db: Db,
    token: str = Form(...),
) -> None:
    await revoke_token_or_grant(db, token=token)


@router.get("/oauth/grants", response_model=list[OAuthGrantOut])
@router.get("/api/v1/oauth/grants", response_model=list[OAuthGrantOut])
async def list_grants_endpoint(principal: Current, db: Db) -> list[OAuthGrantOut]:
    return await list_user_grants(db, principal.user.id)


@router.delete("/oauth/grants/{grant_id}", status_code=204)
@router.delete("/api/v1/oauth/grants/{grant_id}", status_code=204)
async def revoke_grant_endpoint(grant_id: UUID, principal: Current, db: Db) -> None:
    await revoke_token_or_grant(db, grant_id=grant_id, user_id=principal.user.id)
