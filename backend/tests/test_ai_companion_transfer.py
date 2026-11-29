import uuid

from httpx import AsyncClient
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from app.infrastructure.database.models import CallStatus, EmergencyEvent, VoiceCall
from tests.test_identity_and_users import register_account


async def test_ai_companion_session_handles_queries_and_transfers_emergencies(
    client: AsyncClient, db_sessionmaker: async_sessionmaker[AsyncSession]
) -> None:
    elder = await register_account(client, phone_e164="+919855555555", device_id="el-comp-1")
    elder_id = elder["user"]["id"]
    headers = {"Authorization": f"Bearer {elder['access_token']}"}

    # Blocked until ai_voice_calls consent is granted
    blocked = await client.post(
        f"/api/v1/elders/{elder_id}/voice/companion/sessions",
        headers=headers,
        json={"language": "en-IN"},
    )
    assert blocked.status_code == 403
    assert blocked.json()["error"]["code"] == "CONSENT_REQUIRED"

    # Grant consent and add primary emergency contact (human representative) + health profile info
    consent_res = await client.put(
        f"/api/v1/elders/{elder_id}/consents/ai_voice_calls",
        headers=headers,
        json={"granted": True},
    )
    assert consent_res.status_code == 200

    contact_res = await client.post(
        f"/api/v1/elders/{elder_id}/care-contacts",
        headers=headers,
        json={
            "name": "Meera Sharma",
            "relationship": "Daughter",
            "phone_e164": "+919811112233",
            "priority": 1,
            "is_primary": True,
            "is_emergency_contact": True,
        },
    )
    assert contact_res.status_code == 201

    health_res = await client.patch(
        f"/api/v1/elders/{elder_id}/health/profile",
        headers=headers,
        json={
            "medical_conditions": ["Hypertension"],
            "allergies": ["Penicillin"],
            "preferred_hospital": {"name": "Apollo Hospital"},
        },
    )
    assert health_res.status_code == 200

    # Start interactive companion session
    start_res = await client.post(
        f"/api/v1/elders/{elder_id}/voice/companion/sessions",
        headers=headers,
        json={"language": "en-IN"},
    )
    assert start_res.status_code == 201
    start_body = start_res.json()
    session_id = start_body["session_id"]
    assert start_body["representative_name"] == "Meera Sharma"
    assert start_body["representative_phone_e164"] == "+919811112233"

    # Normal conversational turn (reminder/companionship) does NOT trigger transfer
    chat_res = await client.post(
        f"/api/v1/elders/{elder_id}/voice/companion/sessions/{session_id}/turns",
        headers=headers,
        json={"user_text": "Hello Saathi, tell me about my medicines today"},
    )
    assert chat_res.status_code == 200
    chat_body = chat_res.json()
    assert chat_body["action"] == "CONTINUE"
    assert chat_body["is_emergency"] is False
    assert chat_body["transfer_details"] is None

    # Emergency query triggers automatic human transfer + detailed handoff packet
    emg_res = await client.post(
        f"/api/v1/elders/{elder_id}/voice/companion/sessions/{session_id}/turns",
        headers=headers,
        json={"user_text": "I fell down in the bathroom and have chest pain"},
    )
    assert emg_res.status_code == 200
    emg_body = emg_res.json()
    assert emg_body["action"] == "TRANSFER_TO_HUMAN"
    assert emg_body["is_emergency"] is True
    assert emg_body["urgency_level"] == "critical"
    assert "chest_pain" in emg_body["detected_symptoms"]
    assert "fall_or_injury" in emg_body["detected_symptoms"]

    transfer = emg_body["transfer_details"]
    assert transfer is not None
    assert transfer["representative_name"] == "Meera Sharma"
    assert transfer["representative_relationship"] == "Daughter"
    assert transfer["representative_phone_e164"] == "+919811112233"
    assert "Hypertension" in transfer["medical_conditions"]
    assert "Penicillin" in transfer["allergies"]
    assert transfer["preferred_hospital"] == "Apollo Hospital"
    assert "I fell down in the bathroom and have chest pain" in transfer["handoff_summary_text"]
    assert transfer["dispatched_contacts_count"] == 1

    async with db_sessionmaker() as db:
        call_row = await db.get(VoiceCall, uuid.UUID(session_id))
        assert call_row is not None
        assert call_row.status == CallStatus.PROCESSED

        emg_events = list((await db.execute(select(EmergencyEvent))).scalars().all())
        assert len(emg_events) == 1


async def test_ai_companion_normal_end_creates_processed_conversation(client: AsyncClient) -> None:
    elder = await register_account(client, phone_e164="+919866666666", device_id="el-comp-2")
    elder_id = elder["user"]["id"]
    headers = {"Authorization": f"Bearer {elder['access_token']}"}

    await client.put(
        f"/api/v1/elders/{elder_id}/consents/ai_voice_calls",
        headers=headers,
        json={"granted": True},
    )
    start_res = await client.post(
        f"/api/v1/elders/{elder_id}/voice/companion/sessions",
        headers=headers,
        json={"language": "hi-IN"},
    )
    assert start_res.status_code == 201
    session_id = start_res.json()["session_id"]

    turn_res = await client.post(
        f"/api/v1/elders/{elder_id}/voice/companion/sessions/{session_id}/turns",
        headers=headers,
        json={"user_text": "Namaste, aaj main bahut achha mehsoos kar raha hoon"},
    )
    assert turn_res.status_code == 200
    assert turn_res.json()["action"] == "CONTINUE"

    end_res = await client.post(
        f"/api/v1/elders/{elder_id}/voice/companion/sessions/{session_id}/end",
        headers=headers,
    )
    assert end_res.status_code == 200
    assert end_res.json()["status"] == "processed"


async def test_ai_companion_consoles_grievance_matches_language_and_escalates_serious_matter(
    client: AsyncClient,
) -> None:
    elder = await register_account(client, phone_e164="+919877777777", device_id="el-comp-3")
    elder_id = elder["user"]["id"]
    headers = {"Authorization": f"Bearer {elder['access_token']}"}

    await client.put(
        f"/api/v1/elders/{elder_id}/consents/ai_voice_calls",
        headers=headers,
        json={"granted": True},
    )
    await client.post(
        f"/api/v1/elders/{elder_id}/care-contacts",
        headers=headers,
        json={
            "name": "Ravi Kumar",
            "relationship": "Son",
            "phone_e164": "+919822223344",
            "priority": 1,
            "is_primary": True,
            "is_emergency_contact": True,
        },
    )

    start_res = await client.post(
        f"/api/v1/elders/{elder_id}/voice/companion/sessions",
        headers=headers,
        json={"language": "en-IN"},
    )
    session_id = start_res.json()["session_id"]

    # Hinglish grievance gets warm Hinglish consoling response & logs moderate grievance
    grievance_res = await client.post(
        f"/api/v1/elders/{elder_id}/voice/companion/sessions/{session_id}/turns",
        headers=headers,
        json={"user_text": "Mujhe bahut akela aur udaas lag raha hai, koi baat nahi karta"},
    )
    assert grievance_res.status_code == 200
    g_body = grievance_res.json()
    assert g_body["action"] == "CONTINUE"
    assert g_body["detected_language"] == "hi-IN"
    assert g_body["severity"] == "moderate_grievance"
    assert g_body["grievance_summary"] is not None

    # Serious neglect/mistreatment grievance in Devanagari Hindi escalates to human caretaker
    serious_res = await client.post(
        f"/api/v1/elders/{elder_id}/voice/companion/sessions/{session_id}/turns",
        headers=headers,
        json={"user_text": "मुझे आज सुबह से खाना नहीं दिया और कोई दवाई भी नहीं दे रहा"},
    )
    assert serious_res.status_code == 200
    s_body = serious_res.json()
    assert s_body["action"] == "TRANSFER_TO_HUMAN"
    assert s_body["is_emergency"] is True
    assert s_body["detected_language"] == "hi-IN"
    assert s_body["severity"] == "serious_matter"
    assert s_body["transfer_details"]["representative_name"] == "Ravi Kumar"


async def test_ai_companion_uses_gemini_when_configured(
    client: AsyncClient, monkeypatch: object
) -> None:
    import json

    import httpx

    from app.core.config import get_settings

    monkeypatch.setenv("GEMINI_API_KEY", "test-gemini-key")  # type: ignore[attr-defined]
    get_settings.cache_clear()

    gemini_payload = {
        "candidates": [
            {
                "content": {
                    "parts": [
                        {
                            "text": json.dumps(
                                {
                                    "reply_text": "अरे दादी जी, चिंता मत कीजिए, मैं आपके साथ हूँ।",
                                    "detected_language": "hi-IN",
                                    "intent": "grievance_support",
                                    "severity": "moderate_grievance",
                                    "is_emergency": False,
                                    "urgency_level": "normal",
                                    "detected_symptoms": [],
                                    "grievance_summary": "Feeling ignored by family",
                                    "transfer_reason": None,
                                    "request_family_callback": True,
                                }
                            )
                        }
                    ]
                }
            }
        ]
    }
    gemini_calls = 0
    original_post = httpx.AsyncClient.post

    async def fake_post(self_client: httpx.AsyncClient, url: object, *args: object, **kwargs: object) -> httpx.Response:
        nonlocal gemini_calls
        if "generativelanguage.googleapis.com" in str(url):
            gemini_calls += 1
            return httpx.Response(
                200,
                json=gemini_payload,
                request=httpx.Request("POST", str(url)),
            )
        return await original_post(self_client, url, *args, **kwargs)  # type: ignore[arg-type]

    monkeypatch.setattr(httpx.AsyncClient, "post", fake_post)  # type: ignore[attr-defined]

    try:
        elder = await register_account(client, phone_e164="+919888888888", device_id="el-comp-gem")
        elder_id = elder["user"]["id"]
        headers = {"Authorization": f"Bearer {elder['access_token']}"}
        await client.put(
            f"/api/v1/elders/{elder_id}/consents/ai_voice_calls",
            headers=headers,
            json={"granted": True},
        )
        start_res = await client.post(
            f"/api/v1/elders/{elder_id}/voice/companion/sessions",
            headers=headers,
            json={"language": "hi-IN"},
        )
        session_id = start_res.json()["session_id"]

        res = await client.post(
            f"/api/v1/elders/{elder_id}/voice/companion/sessions/{session_id}/turns",
            headers=headers,
            json={"user_text": "आज कोई मुझसे बात नहीं कर रहा"},
        )
        assert res.status_code == 200
        body = res.json()
        assert body["reply_text"] == "अरे दादी जी, चिंता मत कीजिए, मैं आपके साथ हूँ।"
        assert body["detected_language"] == "hi-IN"
        assert body["severity"] == "moderate_grievance"
        assert gemini_calls == 1
    finally:
        monkeypatch.delenv("GEMINI_API_KEY", raising=False)  # type: ignore[attr-defined]
        get_settings.cache_clear()


async def test_emergency_whatsapp_provider_dispatches_live_message(
    client: AsyncClient, monkeypatch: object
) -> None:
    import httpx

    from app.core.config import get_settings

    monkeypatch.setenv("WHATSAPP_ACCESS_TOKEN", "wa-test-token")  # type: ignore[attr-defined]
    monkeypatch.setenv("WHATSAPP_PHONE_NUMBER_ID", "1234567890")  # type: ignore[attr-defined]
    get_settings.cache_clear()

    wa_calls = 0
    captured_payload: dict = {}
    original_post = httpx.AsyncClient.post

    async def fake_post(
        self_client: httpx.AsyncClient, url: object, *args: object, **kwargs: object
    ) -> httpx.Response:
        nonlocal wa_calls, captured_payload
        if "graph.facebook.com" in str(url):
            wa_calls += 1
            captured_payload = kwargs.get("json", {})  # type: ignore[assignment]
            return httpx.Response(
                200,
                json={"messages": [{"id": "wamid.live123"}]},
                request=httpx.Request("POST", str(url)),
            )
        return await original_post(self_client, url, *args, **kwargs)  # type: ignore[arg-type]

    monkeypatch.setattr(httpx.AsyncClient, "post", fake_post)  # type: ignore[attr-defined]

    try:
        elder = await register_account(client, phone_e164="+919899991111", device_id="el-wa-1")
        elder_id = elder["user"]["id"]
        headers = {"Authorization": f"Bearer {elder['access_token']}"}
        await client.post(
            f"/api/v1/elders/{elder_id}/care-contacts",
            headers=headers,
            json={
                "name": "Priya",
                "relationship": "Daughter",
                "phone_e164": "+919811112222",
                "priority": 1,
                "is_primary": True,
                "is_emergency_contact": True,
            },
        )
        res = await client.post(
            f"/api/v1/elders/{elder_id}/emergency/trigger",
            headers=headers,
            json={"trigger_type": "sos_button"},
        )
        assert res.status_code == 201
        body = res.json()
        assert wa_calls == 1
        assert captured_payload["to"] == "919811112222"
        assert "Ramesh Sharma" in captured_payload["text"]["body"]
        assert body["dispatches"][0]["is_live_dispatch"] is True
        assert body["dispatches"][0]["delivery_status"] == "sent"
    finally:
        monkeypatch.delenv("WHATSAPP_ACCESS_TOKEN", raising=False)  # type: ignore[attr-defined]
        monkeypatch.delenv("WHATSAPP_PHONE_NUMBER_ID", raising=False)  # type: ignore[attr-defined]
        get_settings.cache_clear()
