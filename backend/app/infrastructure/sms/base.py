import logging
from abc import ABC, abstractmethod
from dataclasses import dataclass

import httpx

from app.core.config import get_settings

logger = logging.getLogger(__name__)


@dataclass(frozen=True)
class SMSResult:
    provider_message_id: str
    channel: str = "sms"


class SMSProvider(ABC):
    @abstractmethod
    async def send_sms(self, *, to_phone_e164: str, message: str) -> SMSResult:
        """Send an SMS or WhatsApp alert message."""


class StubSMSProvider(SMSProvider):
    def __init__(self) -> None:
        self.sent: list[dict[str, str]] = []

    async def send_sms(self, *, to_phone_e164: str, message: str) -> SMSResult:
        msg_id = f"sms_stub_{len(self.sent) + 1}"
        self.sent.append({"to": to_phone_e164, "message": message})
        return SMSResult(provider_message_id=msg_id, channel="sms_stub")


class TwilioSMSProvider(SMSProvider):
    """Sends SMS or WhatsApp messages via Twilio REST API."""

    def __init__(self, *, account_sid: str, auth_token: str, from_number: str) -> None:
        self._account_sid = account_sid
        self._auth_token = auth_token
        self._from_number = from_number

    async def send_sms(self, *, to_phone_e164: str, message: str) -> SMSResult:
        is_whatsapp = self._from_number.startswith("whatsapp:")
        to_addr = f"whatsapp:{to_phone_e164}" if is_whatsapp else to_phone_e164
        url = f"https://api.twilio.com/2010-04-01/Accounts/{self._account_sid}/Messages.json"
        async with httpx.AsyncClient(timeout=15.0) as client:
            resp = await client.post(
                url,
                auth=(self._account_sid, self._auth_token),
                data={
                    "From": self._from_number,
                    "To": to_addr,
                    "Body": message,
                },
            )
            if resp.is_error:
                logger.warning("Twilio API error (%s): %s", resp.status_code, resp.text[:400])
            resp.raise_for_status()
            data = resp.json()
        return SMSResult(
            provider_message_id=str(data.get("sid", "twilio_sent")),
            channel="whatsapp" if is_whatsapp else "sms",
        )


class MetaWhatsAppProvider(SMSProvider):
    """Sends real WhatsApp messages via Meta WhatsApp Cloud API (free tier supported)."""

    def __init__(
        self,
        *,
        access_token: str,
        phone_number_id: str,
        template_name: str | None = None,
        template_language: str = "en_US",
    ) -> None:
        self._access_token = access_token
        self._phone_number_id = phone_number_id
        self._template_name = template_name
        self._template_language = template_language

    async def send_sms(self, *, to_phone_e164: str, message: str) -> SMSResult:
        digits_to = "".join(ch for ch in to_phone_e164 if ch.isdigit())
        url = f"https://graph.facebook.com/v21.0/{self._phone_number_id}/messages"
        if self._template_name:
            payload: dict[str, object] = {
                "messaging_product": "whatsapp",
                "to": digits_to,
                "type": "template",
                "template": {
                    "name": self._template_name,
                    "language": {"code": self._template_language},
                },
            }
            if self._template_name != "hello_world":
                normalized_text = " ".join(message.split())[:900]
                payload["template"] = {
                    "name": self._template_name,
                    "language": {"code": self._template_language},
                    "components": [
                        {
                            "type": "body",
                            "parameters": [{"type": "text", "text": normalized_text}],
                        }
                    ],
                }
        else:
            payload = {
                "messaging_product": "whatsapp",
                "recipient_type": "individual",
                "to": digits_to,
                "type": "text",
                "text": {"preview_url": False, "body": message},
            }

        async with httpx.AsyncClient(timeout=15.0) as client:
            resp = await client.post(
                url,
                headers={"Authorization": f"Bearer {self._access_token}"},
                json=payload,
            )
            if resp.is_error:
                logger.warning("Meta WhatsApp API error (%s): %s", resp.status_code, resp.text[:400])
            resp.raise_for_status()
            data = resp.json()
        messages = data.get("messages") or []
        msg_id = str(messages[0].get("id")) if messages else "wa_sent"
        return SMSResult(provider_message_id=msg_id, channel="whatsapp")


class CompositeMessagingProvider(SMSProvider):
    """Dispatches alerts across all configured live channels (WhatsApp and/or Twilio SMS)."""

    def __init__(self, providers: list[SMSProvider]) -> None:
        self._providers = providers

    async def send_sms(self, *, to_phone_e164: str, message: str) -> SMSResult:
        last_exc: Exception | None = None
        ids: list[str] = []
        channels: list[str] = []
        for provider in self._providers:
            try:
                res = await provider.send_sms(to_phone_e164=to_phone_e164, message=message)
                ids.append(res.provider_message_id)
                channels.append(res.channel)
            except (httpx.HTTPError, ValueError, KeyError, IndexError) as exc:
                logger.warning("Messaging provider %s failed: %s", type(provider).__name__, exc)
                last_exc = exc
        if ids:
            return SMSResult(
                provider_message_id=",".join(ids),
                channel="+".join(channels),
            )
        if last_exc is not None:
            raise last_exc
        raise RuntimeError("No messaging providers succeeded")


def get_sms_provider() -> SMSProvider:
    settings = get_settings()
    providers: list[SMSProvider] = []
    wa_token = (settings.whatsapp_access_token or "").strip()
    wa_phone_id = (settings.whatsapp_phone_number_id or "").strip()
    wa_template = (settings.whatsapp_template_name or "").strip() or None
    wa_lang = (settings.whatsapp_template_language or "en_US").strip() or "en_US"
    if wa_token and wa_phone_id:
        providers.append(
            MetaWhatsAppProvider(
                access_token=wa_token,
                phone_number_id=wa_phone_id,
                template_name=wa_template,
                template_language=wa_lang,
            )
        )
    tw_sid = (settings.twilio_account_sid or "").strip()
    tw_token = (settings.twilio_auth_token or "").strip()
    tw_from = (settings.twilio_from_number or "").strip()
    if tw_sid and tw_token and tw_from:
        providers.append(
            TwilioSMSProvider(
                account_sid=tw_sid,
                auth_token=tw_token,
                from_number=tw_from,
            )
        )
    if len(providers) == 1:
        return providers[0]
    if len(providers) > 1:
        return CompositeMessagingProvider(providers)
    return StubSMSProvider()
