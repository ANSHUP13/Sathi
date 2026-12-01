from collections.abc import Awaitable, Callable

from fastapi import FastAPI, Request, Response
from fastapi.exceptions import RequestValidationError
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import HTMLResponse

from app.api.v1.router import api_v1_router
from app.core.config import get_settings, validate_production_settings
from app.core.exceptions import (
    AppError,
    app_error_handler,
    unhandled_error_handler,
    validation_error_handler,
)
from app.core.logging import configure_logging, generate_request_id, request_id_var


def create_app() -> FastAPI:
    configure_logging()
    settings = get_settings()
    validate_production_settings(settings)

    app = FastAPI(
        title=settings.app_name,
        version="0.1.0",
        docs_url="/docs" if settings.debug else None,
        redoc_url="/redoc" if settings.debug else None,
    )

    if settings.cors_allowed_origins:
        app.add_middleware(
            CORSMiddleware,
            allow_origins=settings.cors_allowed_origins,
            allow_credentials=True,
            allow_methods=["*"],
            allow_headers=["*"],
        )

    @app.middleware("http")
    async def attach_request_id(
        request: Request, call_next: Callable[[Request], Awaitable[Response]]
    ) -> Response:
        req_id = request.headers.get("X-Request-ID") or generate_request_id()
        token = request_id_var.set(req_id)
        try:
            response = await call_next(request)
            response.headers["X-Request-ID"] = req_id
            response.headers["X-Content-Type-Options"] = "nosniff"
            response.headers["X-Frame-Options"] = "DENY"
            return response
        finally:
            request_id_var.reset(token)

    app.add_exception_handler(AppError, app_error_handler)
    app.add_exception_handler(RequestValidationError, validation_error_handler)
    app.add_exception_handler(Exception, unhandled_error_handler)

    @app.get("/healthz", tags=["Operations"])
    async def healthz() -> dict[str, str]:
        return {"status": "ok"}

    @app.get("/privacy", response_class=HTMLResponse, tags=["Operations"])
    async def privacy_policy() -> HTMLResponse:
        html = """<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>Saathi — Privacy Policy</title>
  <style>
    body { font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
           max-width: 760px; margin: 40px auto; padding: 0 20px; line-height: 1.65; color: #1a1c19; background: #fafdf7; }
    h1 { color: #1b5e20; margin-bottom: 4px; }
    h2 { color: #2e7d32; margin-top: 28px; }
    .meta { color: #555; font-size: 0.95rem; margin-bottom: 24px; }
    ul { padding-left: 20px; }
  </style>
</head>
<body>
  <h1>Saathi (साथी) — Privacy Policy</h1>
  <p class="meta">Effective Date: November 2026 &bull; App Package: <code>com.anshuman.saathi</code></p>
  <p>Saathi is an elder-care companion and family care coordination app. We respect your privacy and handle personal and health-related information with care.</p>

  <h2>1. Information We Collect</h2>
  <ul>
    <li><strong>Account &amp; Profile Information:</strong> Name, phone number, email address, preferred language, and family/caretaker relationship links.</li>
    <li><strong>Health &amp; Wellness Information:</strong> Optional medical conditions, allergies, preferred hospital, daily routines, wellness mood check-ins, and medication/checkup reminders entered by you or your authorized caretaker.</li>
    <li><strong>Voice Companion Conversations:</strong> Spoken/text inputs during AI companion sessions are processed to respond to the elder, mark routines/reminders complete, and detect emergencies.</li>
    <li><strong>Emergency &amp; Location Data:</strong> Emergency contact details and optional coarse location when triggering an SOS alert (only if location consent is granted).</li>
  </ul>

  <h2>2. How We Use Information</h2>
  <ul>
    <li>To provide AI companion conversations, daily routine tracking, and health reminders.</li>
    <li>To notify authorized family/caretakers during SOS emergencies or missed reminders.</li>
    <li>To authenticate your account securely (including optional Google Sign-In) and sync offline data.</li>
  </ul>
  <p>We do <strong>not</strong> sell your personal data or share it with advertisers.</p>

  <h2>3. App Permissions</h2>
  <ul>
    <li><strong>Microphone:</strong> Used during live voice conversations with Saathi.</li>
    <li><strong>Notifications, Full-Screen Intent &amp; Display Over Other Apps:</strong> Used to deliver medicine reminders, scheduled wellness check-in calls, and urgent SOS alerts.</li>
    <li><strong>Phone &amp; SMS:</strong> Used for one-tap family/emergency calling and offline SOS fallback.</li>
    <li><strong>Coarse Location:</strong> Optional emergency location sharing during SOS alerts.</li>
  </ul>

  <h2>4. Consent, Data Retention &amp; Deletion</h2>
  <p>Users can grant or revoke AI Voice Calls, Family Wellness Sharing, Transcript Retention, and Emergency Location Sharing consents at any time in the app settings. To request account or data deletion, contact the app administrator or use your account settings.</p>

  <h2>5. Security</h2>
  <p>All network communication between the Saathi mobile app and our servers is encrypted in transit using HTTPS/TLS.</p>
</body>
</html>"""
        return HTMLResponse(content=html)

    app.include_router(api_v1_router, prefix=settings.api_v1_prefix)
    return app


app = create_app()
