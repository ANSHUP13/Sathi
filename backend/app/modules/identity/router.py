from fastapi import APIRouter, Depends, Response, status
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.permissions import ActorContext, get_current_actor
from app.core.rate_limit import rate_limit
from app.infrastructure.auth.google import GoogleTokenVerifier, get_google_verifier
from app.infrastructure.database.session import get_db
from app.modules.identity import service
from app.modules.identity.schemas import (
    AuthTokenResponse,
    GoogleAuthRequest,
    LoginRequest,
    LogoutRequest,
    RefreshRequest,
    RegisterRequest,
)

router = APIRouter(prefix="/auth", tags=["Auth"])


@router.post(
    "/register",
    response_model=AuthTokenResponse,
    status_code=status.HTTP_201_CREATED,
    dependencies=[Depends(rate_limit(scope="auth_register", max_requests=20, window_seconds=60))],
)
async def register(payload: RegisterRequest, db: AsyncSession = Depends(get_db)) -> AuthTokenResponse:
    return await service.register_user(db, payload)


@router.post(
    "/login",
    response_model=AuthTokenResponse,
    dependencies=[Depends(rate_limit(scope="auth_login", max_requests=20, window_seconds=60))],
)
async def login(payload: LoginRequest, db: AsyncSession = Depends(get_db)) -> AuthTokenResponse:
    return await service.login_user(db, payload)


@router.post(
    "/google",
    response_model=AuthTokenResponse,
    dependencies=[Depends(rate_limit(scope="auth_google", max_requests=20, window_seconds=60))],
)
async def google_login_or_signup(
    payload: GoogleAuthRequest,
    db: AsyncSession = Depends(get_db),
    verifier: GoogleTokenVerifier = Depends(get_google_verifier),
) -> AuthTokenResponse:
    return await service.google_auth(db, payload, verifier)


@router.post(
    "/refresh",
    response_model=AuthTokenResponse,
    dependencies=[Depends(rate_limit(scope="auth_refresh", max_requests=40, window_seconds=60))],
)
async def refresh(payload: RefreshRequest, db: AsyncSession = Depends(get_db)) -> AuthTokenResponse:
    return await service.refresh_session(db, payload.refresh_token, payload.device_id)


@router.post("/logout", status_code=status.HTTP_204_NO_CONTENT)
async def logout(
    payload: LogoutRequest,
    actor: ActorContext = Depends(get_current_actor),
    db: AsyncSession = Depends(get_db),
) -> Response:
    await service.logout_device(db, actor.user_id, payload.device_id)
    return Response(status_code=status.HTTP_204_NO_CONTENT)
