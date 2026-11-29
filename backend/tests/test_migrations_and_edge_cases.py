from pathlib import Path

from alembic import command
from alembic.config import Config
from httpx import AsyncClient

from tests.test_identity_and_users import register_account


def test_alembic_upgrade_downgrade_roundtrip(tmp_path: Path) -> None:
    db_path = tmp_path / "alembic_roundtrip.db"
    cfg = Config("alembic.ini")
    cfg.set_main_option("sqlalchemy.url", f"sqlite+aiosqlite:///{db_path}")

    command.upgrade(cfg, "head")
    command.downgrade(cfg, "base")
    command.upgrade(cfg, "head")


async def test_invalid_cursor_and_invalid_webhook_outcome(client: AsyncClient) -> None:
    elder = await register_account(client, phone_e164="+919899999999", device_id="el-edge")
    elder_id = elder["user"]["id"]
    headers = {"Authorization": f"Bearer {elder['access_token']}"}

    bad_cursor = await client.get(
        f"/api/v1/elders/{elder_id}/voice/calls?cursor=not-a-timestamp",
        headers=headers,
    )
    assert bad_cursor.status_code == 400
    assert bad_cursor.json()["error"]["code"] == "VALIDATION_ERROR"

    bad_webhook = await client.post(
        "/api/v1/webhooks/telephony/stub_telephony",
        json={
            "provider_call_id": "nonexistent",
            "event_type": "completed",
            "outcome": "unknown_outcome_value",
        },
    )
    assert bad_webhook.status_code == 422
    assert bad_webhook.json()["error"]["code"] == "VALIDATION_ERROR"

    # Model-validator ValueError in ctx must serialize cleanly as 422 (not 500)
    bad_phone = await client.post(
        "/api/v1/auth/register",
        json={
            "account_type": "elder",
            "phone_e164": "6393125739",
            "password": "StrongPassword123!",
            "display_name": "Kusum",
            "device_id": "and-1",
        },
    )
    assert bad_phone.status_code == 422
    assert bad_phone.json()["error"]["code"] == "VALIDATION_ERROR"
    assert "E.164" in bad_phone.json()["error"]["message"]
