from abc import ABC, abstractmethod
from dataclasses import dataclass

import httpx
from fastapi import status

from app.core.config import get_settings
from app.core.exceptions import AppError


@dataclass(frozen=True)
class GoogleTokenClaims:
    sub: str
    email: str
    email_verified: bool
    name: str | None = None


class GoogleTokenVerifier(ABC):
    """Abstraction for verifying Google OIDC ID tokens."""

    @abstractmethod
    async def verify_id_token(self, id_token: str) -> GoogleTokenClaims:
        """Verify token signature/claims and return user identity claims."""


class HttpGoogleTokenVerifier(GoogleTokenVerifier):
    """Verifies Google ID tokens via Google's tokeninfo endpoint."""

    TOKENINFO_URL = "https://oauth2.googleapis.com/tokeninfo"

    async def verify_id_token(self, id_token: str) -> GoogleTokenClaims:
        settings = get_settings()
        if not settings.google_client_id:
            raise AppError(
                status.HTTP_503_SERVICE_UNAVAILABLE,
                "PROVIDER_UNAVAILABLE",
                "Google Sign-In is not configured on the server (missing GOOGLE_CLIENT_ID).",
            )

        async with httpx.AsyncClient(timeout=8.0) as client:
            resp = await client.get(self.TOKENINFO_URL, params={"id_token": id_token})

        if resp.status_code != 200:
            raise AppError(
                status.HTTP_401_UNAUTHORIZED,
                "UNAUTHORIZED",
                "Invalid Google ID token.",
            )

        data = resp.json()
        if data.get("aud") != settings.google_client_id:
            raise AppError(
                status.HTTP_401_UNAUTHORIZED,
                "UNAUTHORIZED",
                "Google token audience mismatch.",
            )

        email = data.get("email")
        email_verified = str(data.get("email_verified", "")).lower() == "true"
        sub = data.get("sub")
        if not sub or not email or not email_verified:
            raise AppError(
                status.HTTP_401_UNAUTHORIZED,
                "UNAUTHORIZED",
                "Google account must have a verified email.",
            )

        return GoogleTokenClaims(
            sub=str(sub),
            email=str(email),
            email_verified=True,
            name=data.get("name"),
        )


def get_google_verifier() -> GoogleTokenVerifier:
    return HttpGoogleTokenVerifier()
