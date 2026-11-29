from datetime import datetime

from fastapi import status

from app.core.exceptions import AppError


def parse_cursor_datetime(cursor: str | None) -> datetime | None:
    """Parse an ISO-8601 pagination cursor or raise a 400 VALIDATION_ERROR."""
    if not cursor:
        return None
    try:
        return datetime.fromisoformat(cursor)
    except ValueError as exc:
        raise AppError(
            status.HTTP_400_BAD_REQUEST,
            "VALIDATION_ERROR",
            "Invalid pagination cursor.",
        ) from exc
