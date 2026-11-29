from datetime import UTC, datetime, time, timedelta
from typing import Any
from zoneinfo import ZoneInfo

from app.infrastructure.database.models import CallFrequencyType


def is_in_quiet_hours(local_t: time, start: time, end: time) -> bool:
    """Return True if local_t falls within [start, end), supporting overnight spans."""
    if start == end:
        return False
    if start < end:
        return start <= local_t < end
    return local_t >= start or local_t < end


def compute_next_run_at(
    *,
    frequency_type: CallFrequencyType,
    preferred_time_local: time,
    timezone_name: str,
    days_of_week: list[int],
    after_utc: datetime | None = None,
) -> datetime | None:
    """Compute the next UTC timestamp for a schedule after `after_utc`."""
    tz = ZoneInfo(timezone_name)
    base_utc = after_utc or datetime.now(UTC)
    local_now = base_utc.astimezone(tz)
    allowed_days = set(days_of_week or [1, 2, 3, 4, 5, 6, 7])

    candidate_hours = [preferred_time_local]
    if frequency_type == CallFrequencyType.TWICE_DAILY:
        evening_hour = (preferred_time_local.hour + 8) % 24
        candidate_hours.append(preferred_time_local.replace(hour=evening_hour))
        candidate_hours.sort()

    for day_offset in range(8):
        target_date = local_now.date() + timedelta(days=day_offset)
        if target_date.isoweekday() not in allowed_days:
            continue
        for t_local in candidate_hours:
            candidate_local = datetime.combine(target_date, t_local, tzinfo=tz)
            if candidate_local > local_now:
                return candidate_local.astimezone(UTC)

    return None


def compute_retry_time(
    *,
    retry_count: int,
    retry_policy: dict[str, Any],
    timezone_name: str,
    quiet_start: time,
    quiet_end: time,
    preferred_time_local: time,
    now_utc: datetime | None = None,
) -> datetime | None:
    """Return next UTC retry timestamp, or None when max_retries is exhausted."""
    max_retries = int(retry_policy.get("max_retries", 2))
    if retry_count >= max_retries:
        return None

    backoff_list = retry_policy.get("backoff_minutes", [30, 90])
    idx = min(retry_count, len(backoff_list) - 1)
    delay_minutes = int(backoff_list[idx]) if backoff_list else 30

    base_utc = now_utc or datetime.now(UTC)
    candidate_utc = base_utc + timedelta(minutes=delay_minutes)
    respect_quiet = bool(retry_policy.get("respect_quiet_hours", True))
    if not respect_quiet:
        return candidate_utc

    tz = ZoneInfo(timezone_name)
    candidate_local = candidate_utc.astimezone(tz)
    if not is_in_quiet_hours(candidate_local.time(), quiet_start, quiet_end):
        return candidate_utc

    # Defer out of quiet hours to next morning preferred_time_local (or quiet_end)
    wake_time = max(preferred_time_local, quiet_end) if quiet_start > quiet_end else quiet_end
    next_date = candidate_local.date()
    if candidate_local.time() >= quiet_start:
        next_date = next_date + timedelta(days=1)
    return datetime.combine(next_date, wake_time, tzinfo=tz).astimezone(UTC)
