import re
import uuid
from datetime import date
from typing import Any, Literal

from pydantic import BaseModel, EmailStr, Field, field_validator, model_validator

E164_REGEX = re.compile(r"^\+[1-9][0-9]{6,14}$")


class EmergencyContactRegistrationInput(BaseModel):
    name: str = Field(min_length=1, max_length=120)
    relationship: str = Field(min_length=1, max_length=64)
    phone_e164: str

    @field_validator("phone_e164")
    @classmethod
    def check_phone(cls, value: str) -> str:
        if not E164_REGEX.match(value):
            raise ValueError(
                "emergency_contact.phone_e164 must be in valid E.164 format (e.g. +919811111111)."
            )
        return value


class HealthSummaryRegistrationInput(BaseModel):
    medical_conditions: list[str] = Field(default_factory=list)
    allergies: list[str] = Field(default_factory=list)
    preferred_hospital_name: str | None = Field(default=None, max_length=160)
    notes: str | None = Field(default=None, max_length=500)


class RegisterRequest(BaseModel):
    account_type: Literal["elder", "caretaker"] = "elder"
    email: EmailStr | None = None
    phone_e164: str | None = None
    password: str = Field(min_length=8, max_length=128)
    display_name: str = Field(min_length=1, max_length=120)
    preferred_name: str | None = Field(default=None, max_length=80)
    date_of_birth: date | None = None
    preferred_language: str = Field(default="hi-IN", max_length=16)
    timezone: str = Field(default="Asia/Kolkata", max_length=64)
    address: dict[str, Any] | None = None
    emergency_contact: EmergencyContactRegistrationInput | None = None
    health_info: HealthSummaryRegistrationInput | None = None
    device_id: str = Field(min_length=1, max_length=128)

    @model_validator(mode="after")
    def validate_contact(self) -> "RegisterRequest":
        if not self.email and not self.phone_e164:
            raise ValueError("Either email or phone_e164 must be provided.")
        if self.phone_e164 and not E164_REGEX.match(self.phone_e164):
            raise ValueError("phone_e164 must be in valid E.164 format (e.g. +919876543210).")
        return self


class LoginRequest(BaseModel):
    identifier: str = Field(min_length=3, max_length=255)
    password: str = Field(min_length=1, max_length=128)
    device_id: str = Field(min_length=1, max_length=128)


class GoogleAuthRequest(BaseModel):
    id_token: str = Field(min_length=16)
    device_id: str = Field(min_length=1, max_length=128)
    account_type: Literal["elder", "caretaker"] = "elder"
    display_name: str | None = Field(default=None, max_length=120)
    preferred_name: str | None = Field(default=None, max_length=80)
    date_of_birth: date | None = None
    preferred_language: str = Field(default="hi-IN", max_length=16)
    timezone: str = Field(default="Asia/Kolkata", max_length=64)
    address: dict[str, Any] | None = None
    emergency_contact: EmergencyContactRegistrationInput | None = None
    health_info: HealthSummaryRegistrationInput | None = None


class RefreshRequest(BaseModel):
    refresh_token: str = Field(min_length=16)
    device_id: str = Field(min_length=1, max_length=128)


class LogoutRequest(BaseModel):
    device_id: str = Field(min_length=1, max_length=128)


class UserProfileResponse(BaseModel):
    id: uuid.UUID
    email: str | None
    phone_e164: str | None
    account_type: str
    status: str
    display_name: str
    preferred_name: str | None
    date_of_birth: date | None
    timezone: str
    preferred_language: str
    address: dict
    setup_completed: bool = False
    preferences: dict[str, Any] = Field(default_factory=dict)


class AuthTokenResponse(BaseModel):
    access_token: str
    refresh_token: str
    token_type: str = "Bearer"
    expires_in: int
    is_new_user: bool = False
    user: UserProfileResponse
