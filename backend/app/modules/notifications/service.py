import uuid
from datetime import UTC, datetime, time, timedelta
from typing import Any
from zoneinfo import ZoneInfo

from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.infrastructure.database.models import (
    Notification,
    NotificationChannel,
    NotificationPreference,
    NotificationStatus,
    User,
    UserDevice,
    UserProfile,
)
from app.infrastructure.push.base import PushProvider, StubPushProvider
from app.infrastructure.sms.base import SMSProvider, StubSMSProvider
from app.modules.voice_companion.scheduling import is_in_quiet_hours


async def get_or_create_preferences(
    db: AsyncSession, user_id: uuid.UUID
) -> NotificationPreference:
    pref = await db.get(NotificationPreference, user_id)
    if pref is None:
        pref = NotificationPreference(user_id=user_id)
        db.add(pref)
        await db.flush()
    return pref


async def dispatch_notification(
    db: AsyncSession,
    *,
    user_id: uuid.UUID,
    elder_user_id: uuid.UUID | None,
    notification_type: str,
    channel: NotificationChannel,
    title: str,
    body: str,
    payload: dict[str, Any] | None = None,
    is_emergency: bool = False,
    idempotency_key: str | None = None,
    now_utc: datetime | None = None,
    push_provider: PushProvider | None = None,
    sms_provider: SMSProvider | None = None,
) -> Notification:
    """Create and deliver a notification, enforcing quiet hours & daily caps for non-emergencies."""
    if idempotency_key:
        existing = (
            await db.execute(
                select(Notification).where(Notification.idempotency_key == idempotency_key)
            )
        ).scalar_one_or_none()
        if existing is not None:
            return existing

    now = now_utc or datetime.now(UTC)
    pref = await get_or_create_preferences(db, user_id)

    notif = Notification(
        user_id=user_id,
        elder_user_id=elder_user_id,
        notification_type=notification_type,
        channel=channel,
        title=title,
        body=body,
        payload_json=payload or {},
        scheduled_at=now,
        idempotency_key=idempotency_key,
    )
    db.add(notif)

    if not is_emergency:
        profile = await db.get(UserProfile, user_id)
        tz = ZoneInfo(profile.timezone if profile else "Asia/Kolkata")
        local_t: time = now.astimezone(tz).time()

        if is_in_quiet_hours(local_t, pref.quiet_hours_start, pref.quiet_hours_end):
            notif.delivery_status = NotificationStatus.SUPPRESSED
            await db.flush()
            return notif

        day_start = now - timedelta(hours=24)
        sent_today = (
            await db.execute(
                select(func.count(Notification.id)).where(
                    Notification.user_id == user_id,
                    Notification.notification_type != "emergency_alert",
                    Notification.delivery_status.in_(
                        [NotificationStatus.SENT, NotificationStatus.DELIVERED]
                    ),
                    Notification.created_at >= day_start,
                )
            )
        ).scalar_one()

        if sent_today >= pref.max_daily_non_emergency:
            notif.delivery_status = NotificationStatus.SUPPRESSED
            await db.flush()
            return notif

    if channel == NotificationChannel.PUSH and (is_emergency or pref.push_enabled):
        dev = (
            await db.execute(
                select(UserDevice)
                .where(UserDevice.user_id == user_id, UserDevice.fcm_token.is_not(None))
                .order_by(UserDevice.last_seen_at.desc())
                .limit(1)
            )
        ).scalar_one_or_none()
        if dev and dev.fcm_token:
            p_res = await (push_provider or StubPushProvider()).send_push(
                token=dev.fcm_token, title=title, body=body, data=payload
            )
            notif.provider_message_id = p_res.provider_message_id
            notif.delivery_status = NotificationStatus.SENT
            notif.sent_at = now
        else:
            notif.delivery_status = NotificationStatus.FAILED
    elif channel == NotificationChannel.SMS and (is_emergency or pref.sms_enabled):
        user = await db.get(User, user_id)
        if user and user.phone_e164:
            s_res = await (sms_provider or StubSMSProvider()).send_sms(
                to_phone_e164=user.phone_e164, message=f"{title}: {body}"
            )
            notif.provider_message_id = s_res.provider_message_id
            notif.delivery_status = NotificationStatus.SENT
            notif.sent_at = now
        else:
            notif.delivery_status = NotificationStatus.FAILED
    elif channel == NotificationChannel.IN_APP:
        notif.delivery_status = NotificationStatus.DELIVERED
        notif.sent_at = now
    else:
        notif.delivery_status = NotificationStatus.SUPPRESSED

    await db.flush()
    return notif
