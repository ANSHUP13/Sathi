from abc import ABC, abstractmethod
from dataclasses import dataclass
from typing import Any


@dataclass(frozen=True)
class PushResult:
    provider_message_id: str


class PushProvider(ABC):
    @abstractmethod
    async def send_push(
        self, *, token: str, title: str, body: str, data: dict[str, Any] | None = None
    ) -> PushResult:
        """Send an FCM/push notification."""


class StubPushProvider(PushProvider):
    def __init__(self) -> None:
        self.sent: list[dict[str, Any]] = []

    async def send_push(
        self, *, token: str, title: str, body: str, data: dict[str, Any] | None = None
    ) -> PushResult:
        msg_id = f"fcm_stub_{len(self.sent) + 1}"
        self.sent.append({"token": token, "title": title, "body": body, "data": data or {}})
        return PushResult(provider_message_id=msg_id)
