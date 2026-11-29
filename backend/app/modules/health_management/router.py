import logging
import uuid
from datetime import UTC, datetime, timedelta
from typing import Any, Literal

from fastapi import APIRouter, Depends, Header, Response, status
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.exceptions import AppError
from app.core.idempotency import check_idempotency, store_idempotency
from app.core.permissions import (
    ElderAccessContext,
    require_consent,
    require_permission,
    resolve_elder_access,
)
from app.infrastructure.database.models import (
    AppointmentStatus,
    CareContact,
    CareRelationship,
    CareRelationshipStatus,
    ConsentType,
    HealthAppointment,
    HealthProfile,
    HealthReminder,
    Notification,
    NotificationChannel,
    ReminderSource,
    ReminderStatus,
    ReminderType,
    UserProfile,
)
from app.infrastructure.database.session import get_db
from app.infrastructure.sms.base import get_sms_provider

logger = logging.getLogger(__name__)
router = APIRouter(prefix="/elders/{elder_id}/health", tags=["Health Management"])


class HealthProfileResponse(BaseModel):
    id: uuid.UUID
    elder_user_id: uuid.UUID
    medical_conditions: list[str]
    allergies: list[str]
    medications: list[dict[str, Any]]
    preferred_doctor: dict[str, Any]
    preferred_hospital: dict[str, Any]
    notes: str | None


class HealthProfilePatch(BaseModel):
    medical_conditions: list[str] | None = None
    allergies: list[str] | None = None
    medications: list[dict[str, Any]] | None = None
    preferred_doctor: dict[str, Any] | None = None
    preferred_hospital: dict[str, Any] | None = None
    notes: str | None = None


class HealthAppointmentInput(BaseModel):
    provider_name: str = Field(min_length=1, max_length=160)
    specialty: str | None = Field(default=None, max_length=100)
    location: str | None = None
    appointment_type: str = Field(default="consultation", max_length=64)
    scheduled_at: datetime
    notes: str | None = None


class HealthAppointmentPatch(BaseModel):
    scheduled_at: datetime | None = None
    follow_up_at: datetime | None = None
    status: Literal["scheduled", "completed", "rescheduled", "cancelled", "missed"] | None = None
    notes: str | None = None


class HealthAppointmentResponse(BaseModel):
    id: uuid.UUID
    elder_user_id: uuid.UUID
    provider_name: str
    specialty: str | None
    location: str | None
    appointment_type: str
    scheduled_at: datetime
    follow_up_at: datetime | None
    status: str
    notes: str | None


class HealthAppointmentListResponse(BaseModel):
    items: list[HealthAppointmentResponse]


class HealthReminderInput(BaseModel):
    appointment_id: uuid.UUID | None = None
    reminder_type: Literal[
        "medication", "checkup", "screening", "vaccination", "follow_up", "custom"
    ]
    title: str = Field(min_length=1, max_length=160)
    description: str | None = None
    scheduled_at: datetime
    frequency: str = Field(default="once", max_length=40)
    source: Literal["user", "caretaker", "clinician_note"] = "user"


class HealthReminderPatch(BaseModel):
    reminder_type: (
        Literal["medication", "checkup", "screening", "vaccination", "follow_up", "custom"] | None
    ) = None
    title: str | None = Field(default=None, min_length=1, max_length=160)
    description: str | None = None
    scheduled_at: datetime | None = None
    frequency: str | None = Field(default=None, max_length=40)
    status: Literal["active", "completed", "rescheduled", "paused", "cancelled"] | None = None


class HealthReminderResponse(BaseModel):
    id: uuid.UUID
    elder_user_id: uuid.UUID
    appointment_id: uuid.UUID | None
    reminder_type: str
    title: str
    description: str | None
    scheduled_at: datetime
    frequency: str
    source: str
    status: str
    last_completed_at: datetime | None


class HealthReminderListResponse(BaseModel):
    items: list[HealthReminderResponse]


async def _enforce_health_access(
    db: AsyncSession, access: ElderAccessContext, *, write: bool = False
) -> None:
    if access.is_elder_self:
        return
    await require_consent(db, access.elder_id, ConsentType.HEALTH_DATA_SHARING)
    if write:
        require_permission(access, "can_manage_health")


def _serialize_profile(p: HealthProfile) -> HealthProfileResponse:
    return HealthProfileResponse(
        id=p.id,
        elder_user_id=p.elder_user_id,
        medical_conditions=p.medical_conditions_json,
        allergies=p.allergies_json,
        medications=p.medications_json,
        preferred_doctor=p.preferred_doctor_json,
        preferred_hospital=p.preferred_hospital_json,
        notes=p.notes,
    )


def _serialize_appointment(a: HealthAppointment) -> HealthAppointmentResponse:
    return HealthAppointmentResponse(
        id=a.id,
        elder_user_id=a.elder_user_id,
        provider_name=a.provider_name,
        specialty=a.specialty,
        location=a.location,
        appointment_type=a.appointment_type,
        scheduled_at=a.scheduled_at,
        follow_up_at=a.follow_up_at,
        status=a.status.value,
        notes=a.notes,
    )


def _serialize_reminder(r: HealthReminder) -> HealthReminderResponse:
    return HealthReminderResponse(
        id=r.id,
        elder_user_id=r.elder_user_id,
        appointment_id=r.appointment_id,
        reminder_type=r.reminder_type.value,
        title=r.title,
        description=r.description,
        scheduled_at=r.scheduled_at,
        frequency=r.frequency,
        source=r.source.value,
        status=r.status.value,
        last_completed_at=r.last_completed_at,
    )


@router.get("/profile", response_model=HealthProfileResponse)
async def get_health_profile(
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> HealthProfileResponse:
    await _enforce_health_access(db, access, write=False)
    stmt = select(HealthProfile).where(HealthProfile.elder_user_id == access.elder_id)
    profile = (await db.execute(stmt)).scalar_one_or_none()
    if profile is None:
        profile = HealthProfile(elder_user_id=access.elder_id)
        db.add(profile)
        await db.commit()
        await db.refresh(profile)
    return _serialize_profile(profile)


@router.patch("/profile", response_model=HealthProfileResponse)
async def patch_health_profile(
    payload: HealthProfilePatch,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> HealthProfileResponse:
    await _enforce_health_access(db, access, write=True)
    stmt = select(HealthProfile).where(HealthProfile.elder_user_id == access.elder_id)
    profile = (await db.execute(stmt)).scalar_one_or_none()
    if profile is None:
        profile = HealthProfile(elder_user_id=access.elder_id)
        db.add(profile)

    data = payload.model_dump(exclude_unset=True)
    mapping = {
        "medical_conditions": "medical_conditions_json",
        "allergies": "allergies_json",
        "medications": "medications_json",
        "preferred_doctor": "preferred_doctor_json",
        "preferred_hospital": "preferred_hospital_json",
        "notes": "notes",
    }
    for api_key, attr in mapping.items():
        if api_key in data:
            setattr(profile, attr, data[api_key])

    await db.commit()
    await db.refresh(profile)
    return _serialize_profile(profile)


@router.get("/appointments", response_model=HealthAppointmentListResponse)
async def list_appointments(
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> HealthAppointmentListResponse:
    await _enforce_health_access(db, access, write=False)
    stmt = (
        select(HealthAppointment)
        .where(HealthAppointment.elder_user_id == access.elder_id)
        .order_by(HealthAppointment.scheduled_at.asc())
    )
    rows = list((await db.execute(stmt)).scalars().all())
    return HealthAppointmentListResponse(items=[_serialize_appointment(r) for r in rows])


@router.post(
    "/appointments",
    response_model=HealthAppointmentResponse,
    status_code=status.HTTP_201_CREATED,
)
async def create_appointment(
    payload: HealthAppointmentInput,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> HealthAppointmentResponse:
    await _enforce_health_access(db, access, write=True)
    row = HealthAppointment(
        elder_user_id=access.elder_id,
        provider_name=payload.provider_name,
        specialty=payload.specialty,
        location=payload.location,
        appointment_type=payload.appointment_type,
        scheduled_at=payload.scheduled_at,
        notes=payload.notes,
    )
    db.add(row)
    await db.commit()
    await db.refresh(row)
    return _serialize_appointment(row)


@router.patch("/appointments/{id}", response_model=HealthAppointmentResponse)
async def update_appointment(
    id: uuid.UUID,
    payload: HealthAppointmentPatch,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> HealthAppointmentResponse:
    await _enforce_health_access(db, access, write=True)
    row = await db.get(HealthAppointment, id)
    if row is None or row.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Appointment not found.")
    for key, value in payload.model_dump(exclude_unset=True).items():
        if key == "status" and value is not None:
            row.status = AppointmentStatus(value)
        else:
            setattr(row, key, value)
    await db.commit()
    await db.refresh(row)
    return _serialize_appointment(row)


@router.delete("/appointments/{id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_appointment(
    id: uuid.UUID,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> Response:
    await _enforce_health_access(db, access, write=True)
    row = await db.get(HealthAppointment, id)
    if row is None or row.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Appointment not found.")
    await db.delete(row)
    await db.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.get("/reminders", response_model=HealthReminderListResponse)
async def list_reminders(
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> HealthReminderListResponse:
    await _enforce_health_access(db, access, write=False)
    stmt = (
        select(HealthReminder)
        .where(HealthReminder.elder_user_id == access.elder_id)
        .order_by(HealthReminder.scheduled_at.asc())
        .limit(100)
    )
    rows = list((await db.execute(stmt)).scalars().all())
    return HealthReminderListResponse(items=[_serialize_reminder(r) for r in rows])


@router.post(
    "/reminders", response_model=HealthReminderResponse, status_code=status.HTTP_201_CREATED
)
async def create_reminder(
    payload: HealthReminderInput,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> HealthReminderResponse:
    await _enforce_health_access(db, access, write=True)
    row = HealthReminder(
        elder_user_id=access.elder_id,
        appointment_id=payload.appointment_id,
        reminder_type=ReminderType(payload.reminder_type),
        title=payload.title,
        description=payload.description,
        scheduled_at=payload.scheduled_at,
        frequency=payload.frequency,
        source=ReminderSource(payload.source),
    )
    db.add(row)
    await db.commit()
    await db.refresh(row)
    return _serialize_reminder(row)


@router.patch("/reminders/{id}", response_model=HealthReminderResponse)
async def update_reminder(
    id: uuid.UUID,
    payload: HealthReminderPatch,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> HealthReminderResponse:
    await _enforce_health_access(db, access, write=True)
    row = await db.get(HealthReminder, id)
    if row is None or row.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Reminder not found.")
    for key, value in payload.model_dump(exclude_unset=True).items():
        if key == "status" and value is not None:
            row.status = ReminderStatus(value)
        elif key == "reminder_type" and value is not None:
            row.reminder_type = ReminderType(value)
        else:
            setattr(row, key, value)
    await db.commit()
    await db.refresh(row)
    return _serialize_reminder(row)


@router.delete("/reminders/{id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_reminder(
    id: uuid.UUID,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> Response:
    await _enforce_health_access(db, access, write=True)
    row = await db.get(HealthReminder, id)
    if row is None or row.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Reminder not found.")
    await db.delete(row)
    await db.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.post("/reminders/{id}/complete", response_model=HealthReminderResponse)
async def complete_reminder(
    id: uuid.UUID,
    idempotency_key: str | None = Header(default=None, alias="Idempotency-Key"),
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> HealthReminderResponse:
    await _enforce_health_access(db, access, write=False)
    req_dict = {"reminder_id": str(id), "action": "complete"}
    cached = await check_idempotency(
        db,
        scope="health_reminder_complete",
        user_id=access.actor.user_id,
        idempotency_key=idempotency_key,
        payload=req_dict,
    )
    if cached is not None:
        return HealthReminderResponse(**cached[1])

    row = await db.get(HealthReminder, id)
    if row is None or row.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Reminder not found.")

    now = datetime.now(UTC)
    row.last_completed_at = now
    base_freq = row.frequency.split(":", 1)[0]
    if base_freq == "daily":
        row.scheduled_at = row.scheduled_at + timedelta(days=1)
        row.status = ReminderStatus.ACTIVE
    elif base_freq == "weekly":
        row.scheduled_at = row.scheduled_at + timedelta(days=7)
        row.status = ReminderStatus.ACTIVE
    elif base_freq == "monthly":
        row.scheduled_at = row.scheduled_at + timedelta(days=30)
        row.status = ReminderStatus.ACTIVE
    else:
        row.status = ReminderStatus.COMPLETED

    res = _serialize_reminder(row)
    store_idempotency(
        db,
        scope="health_reminder_complete",
        user_id=access.actor.user_id,
        idempotency_key=idempotency_key,
        payload=req_dict,
        response_status=status.HTTP_200_OK,
        response_body=res.model_dump(mode="json"),
    )
    await db.commit()
    return res


class MissedReminderReportRequest(BaseModel):
    attempts: int = Field(default=3, ge=1, le=20)


class MissedReminderReportResponse(BaseModel):
    status: str
    notified_contacts: int


@router.post("/reminders/{id}/missed", response_model=MissedReminderReportResponse)
async def report_missed_reminder(
    id: uuid.UUID,
    payload: MissedReminderReportRequest,
    access: ElderAccessContext = Depends(resolve_elder_access),
    db: AsyncSession = Depends(get_db),
) -> MissedReminderReportResponse:
    row = await db.get(HealthReminder, id)
    if row is None or row.elder_user_id != access.elder_id:
        raise AppError(status.HTTP_404_NOT_FOUND, "RESOURCE_NOT_FOUND", "Reminder not found.")
    if row.status in (ReminderStatus.COMPLETED, ReminderStatus.CANCELLED):
        return MissedReminderReportResponse(status="already_completed", notified_contacts=0)

    profile = await db.get(UserProfile, access.elder_id)
    elder_name = profile.display_name if profile else "Your elder"

    notified = 0
    notified_user_ids: set[uuid.UUID] = set()

    rel_stmt = select(CareRelationship).where(
        CareRelationship.elder_user_id == access.elder_id,
        CareRelationship.status == CareRelationshipStatus.ACTIVE,
        CareRelationship.caretaker_user_id.is_not(None),
    )
    for rel in (await db.execute(rel_stmt)).scalars().all():
        if rel.caretaker_user_id and rel.caretaker_user_id not in notified_user_ids:
            notified_user_ids.add(rel.caretaker_user_id)
            db.add(
                Notification(
                    user_id=rel.caretaker_user_id,
                    elder_user_id=access.elder_id,
                    notification_type="missed_reminder",
                    channel=NotificationChannel.IN_APP,
                    title=f"Missed Reminder: {elder_name}",
                    body=(
                        f"{elder_name} has not acknowledged '{row.title}' "
                        f"after {payload.attempts} attempts. Please check on them."
                    ),
                    payload_json={
                        "reminder_id": str(row.id),
                        "attempts": payload.attempts,
                    },
                )
            )
            notified += 1

    contacts_stmt = (
        select(CareContact)
        .where(CareContact.elder_user_id == access.elder_id)
        .order_by(CareContact.is_primary.desc(), CareContact.priority.asc())
    )
    contacts = list((await db.execute(contacts_stmt)).scalars().all())
    if contacts:
        sms = get_sms_provider()
        primary = contacts[0]
        try:
            await sms.send_sms(
                to_phone_e164=primary.phone_e164,
                message=(
                    f"SAATHI REMINDER ALERT: {elder_name} has not acknowledged "
                    f"'{row.title}' after {payload.attempts} alerts. Please check in."
                ),
            )
            notified += 1
        except Exception as exc:  # noqa: BLE001
            logger.warning("Missed reminder SMS/WhatsApp failed for %s: %s", primary.phone_e164, exc)

    await db.commit()
    return MissedReminderReportResponse(
        status="caretaker_informed",
        notified_contacts=notified,
    )
