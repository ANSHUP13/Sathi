import uuid
from abc import ABC, abstractmethod
from dataclasses import dataclass


@dataclass(frozen=True)
class OutboundCallRequest:
    voice_call_id: uuid.UUID
    to_phone_e164: str
    language: str
    stream_url: str
    max_duration_seconds: int
    record_audio: bool = False


@dataclass(frozen=True)
class OutboundCallResult:
    provider: str
    provider_call_id: str


class TelephonyProvider(ABC):
    """Provider abstraction for outbound voice calls."""

    provider_name: str

    @abstractmethod
    async def initiate_outbound_call(self, request: OutboundCallRequest) -> OutboundCallResult:
        """Initiate an outbound PSTN call connected to stream_url."""

    @abstractmethod
    async def hangup_call(self, provider_call_id: str) -> None:
        """Terminate an active call."""


class StubTelephonyProvider(TelephonyProvider):
    """Deterministic stub provider for local development and automated tests."""

    provider_name = "stub_telephony"

    def __init__(self) -> None:
        self.initiated_calls: list[OutboundCallRequest] = []
        self.hung_up_calls: list[str] = []

    async def initiate_outbound_call(self, request: OutboundCallRequest) -> OutboundCallResult:
        self.initiated_calls.append(request)
        return OutboundCallResult(
            provider=self.provider_name,
            provider_call_id=f"stub_call_{request.voice_call_id}",
        )

    async def hangup_call(self, provider_call_id: str) -> None:
        self.hung_up_calls.append(provider_call_id)
