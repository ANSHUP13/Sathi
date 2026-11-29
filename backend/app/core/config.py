from functools import lru_cache

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    """Application settings loaded from environment variables or .env file."""

    model_config = SettingsConfigDict(env_file=".env", env_file_encoding="utf-8", extra="ignore")

    app_name: str = "Saathi API"
    app_env: str = "development"
    debug: bool = False
    api_v1_prefix: str = "/api/v1"

    database_url: str = "postgresql+asyncpg://saathi:saathi@localhost:5432/saathi"
    redis_url: str = "redis://localhost:6379/0"

    jwt_secret_key: str = "dev-secret-key-change-me-in-production-32bytes"
    jwt_algorithm: str = "HS256"
    access_token_expire_minutes: int = 15
    refresh_token_expire_days: int = 30
    google_client_id: str | None = None

    gemini_api_key: str | None = None
    gemini_model: str = "gemini-3.1-flash-lite-preview"
    openai_api_key: str | None = None
    openai_model: str = "gpt-4o-mini"
    human_representative_name: str = "Saathi Care Desk"
    human_representative_phone_e164: str | None = None

    twilio_account_sid: str | None = None
    twilio_auth_token: str | None = None
    twilio_from_number: str | None = None

    whatsapp_access_token: str | None = None
    whatsapp_phone_number_id: str | None = None
    whatsapp_template_name: str | None = None
    whatsapp_template_language: str = "en_US"

    outbox_poll_interval_seconds: float = 2.0
    outbox_batch_size: int = 100
    cors_allowed_origins: list[str] = []


def validate_production_settings(settings: Settings) -> None:
    """Fail fast on insecure defaults when running in production."""
    if settings.app_env.lower() == "production":
        if settings.jwt_secret_key == "dev-secret-key-change-me-in-production-32bytes":
            raise RuntimeError("JWT_SECRET_KEY must be overridden in production.")
        if settings.debug:
            raise RuntimeError("DEBUG must be false in production.")


@lru_cache
def get_settings() -> Settings:
    return Settings()
