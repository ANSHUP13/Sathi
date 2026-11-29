import re
import uuid
from datetime import datetime
from typing import Literal

from pydantic import BaseModel, Field, field_validator

E164_REGEX = re.compile(r"^\+[1-9][0-9]{6,14}$")


class CarePermissionsPayload(BaseModel):
    can_view_wellness: bool = True
    can_manage_health: bool = False
    can_manage_schedules: bool = False
    can_manage_contacts: bool = False
    can_receive_emergency: bool = True


class CreateCareInvitationRequest(BaseModel):
    invited_contact: str = Field(min_length=3, max_length=255)
    relationship: str = Field(min_length=1, max_length=64)
    role: Literal["primary_caretaker", "secondary_caretaker", "family_member"] = "family_member"
    permissions: CarePermissionsPayload | None = None


class UpdateCarePermissionsRequest(BaseModel):
    role: Literal["primary_caretaker", "secondary_caretaker", "family_member"] | None = None
    permissions: CarePermissionsPayload | None = None


class CareRelationshipResponse(BaseModel):
    id: uuid.UUID
    elder_user_id: uuid.UUID
    caretaker_user_id: uuid.UUID | None
    invited_contact: str
    relationship: str
    role: str
    status: str
    permissions: dict[str, bool]
    created_at: datetime


class CareRelationshipListResponse(BaseModel):
    items: list[CareRelationshipResponse]


class CareContactInput(BaseModel):
    name: str = Field(min_length=1, max_length=120)
    relationship: str = Field(min_length=1, max_length=64)
    phone_e164: str
    priority: int = Field(ge=1, le=20)
    is_primary: bool = False
    is_emergency_contact: bool = True

    @field_validator("phone_e164")
    @classmethod
    def check_phone(cls, value: str) -> str:
        if not E164_REGEX.match(value):
            raise ValueError("phone_e164 must be in valid E.164 format.")
        return value


class CareContactPatch(BaseModel):
    name: str | None = Field(default=None, min_length=1, max_length=120)
    relationship: str | None = Field(default=None, min_length=1, max_length=64)
    phone_e164: str | None = None
    priority: int | None = Field(default=None, ge=1, le=20)
    is_primary: bool | None = None
    is_emergency_contact: bool | None = None

    @field_validator("phone_e164")
    @classmethod
    def check_phone(cls, value: str | None) -> str | None:
        if value is not None and not E164_REGEX.match(value):
            raise ValueError("phone_e164 must be in valid E.164 format.")
        return value


class CareContactResponse(BaseModel):
    id: uuid.UUID
    elder_user_id: uuid.UUID
    name: str
    relationship: str
    phone_e164: str
    priority: int
    is_primary: bool
    is_emergency_contact: bool


class CareContactListResponse(BaseModel):
    items: list[CareContactResponse]


class LinkedElderResponse(BaseModel):
    relationship_id: uuid.UUID
    elder_user_id: uuid.UUID
    elder_name: str
    elder_phone: str | None = None
    preferred_language: str = "hi-IN"
    city: str | None = None
    relationship: str
    role: str
    permissions: dict[str, bool]


class LinkedElderListResponse(BaseModel):
    items: list[LinkedElderResponse]


class LinkElderRequest(BaseModel):
    elder_contact: str = Field(min_length=3, max_length=255)
    relationship: str = Field(default="family", min_length=1, max_length=64)


class UpdateLinkedElderRequest(BaseModel):
    relationship: str = Field(min_length=1, max_length=64)


class ElderDetailsResponse(BaseModel):
    elder_user_id: uuid.UUID
    display_name: str
    preferred_name: str | None = None
    preferred_language: str = "hi-IN"
    age: int | None = None
    city: str | None = None
    living_situation: str | None = None
    interests: list[str] = []
    medical_conditions: list[str] = []
    allergies: list[str] = []
    preferred_hospital_name: str | None = None
    health_notes: str | None = None


class ElderDetailsPatch(BaseModel):
    display_name: str | None = Field(default=None, min_length=1, max_length=120)
    preferred_name: str | None = Field(default=None, max_length=80)
    preferred_language: str | None = Field(default=None, max_length=16)
    age: int | None = Field(default=None, ge=1, le=120)
    city: str | None = Field(default=None, max_length=120)
    living_situation: str | None = Field(default=None, max_length=80)
    interests: list[str] | None = None
    medical_conditions: list[str] | None = None
    allergies: list[str] | None = None
    preferred_hospital_name: str | None = Field(default=None, max_length=160)
    health_notes: str | None = Field(default=None, max_length=500)
