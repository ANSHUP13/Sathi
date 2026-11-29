from httpx import AsyncClient

from tests.test_identity_and_users import register_account


async def test_consent_and_care_network_rbac_flow(client: AsyncClient) -> None:
    elder = await register_account(
        client,
        account_type="elder",
        phone_e164="+919800000001",
        display_name="Kamla Devi",
        device_id="elder-dev",
    )
    caretaker = await register_account(
        client,
        account_type="caretaker",
        phone_e164=None,
        email="priya@example.com",
        display_name="Priya Sharma",
        device_id="care-dev",
    )
    elder_id = elder["user"]["id"]
    elder_headers = {"Authorization": f"Bearer {elder['access_token']}"}
    care_headers = {"Authorization": f"Bearer {caretaker['access_token']}"}

    # Caretaker cannot access elder resources before accepting invitation
    denied = await client.get(f"/api/v1/elders/{elder_id}/consents", headers=care_headers)
    assert denied.status_code == 403

    # Elder invites caretaker as primary_caretaker
    invite = await client.post(
        f"/api/v1/elders/{elder_id}/care-network/invitations",
        headers=elder_headers,
        json={
            "invited_contact": "priya@example.com",
            "relationship": "daughter",
            "role": "primary_caretaker",
        },
    )
    assert invite.status_code == 201
    invitation_id = invite.json()["id"]

    # Caretaker sees pending invitation and accepts
    pending = await client.get("/api/v1/care-network/invitations", headers=care_headers)
    assert pending.status_code == 200
    assert len(pending.json()["items"]) == 1

    accepted = await client.post(
        f"/api/v1/care-network/invitations/{invitation_id}/accept",
        headers=care_headers,
    )
    assert accepted.status_code == 200
    assert accepted.json()["status"] == "active"

    # Elder grants ai_voice_calls consent; caretaker can read but cannot modify consent
    consent_put = await client.put(
        f"/api/v1/elders/{elder_id}/consents/ai_voice_calls",
        headers=elder_headers,
        json={"granted": True, "version": "1.0"},
    )
    assert consent_put.status_code == 200
    assert consent_put.json()["granted"] is True

    care_read = await client.get(f"/api/v1/elders/{elder_id}/consents", headers=care_headers)
    assert care_read.status_code == 200
    assert any(
        c["consent_type"] == "ai_voice_calls" and c["granted"]
        for c in care_read.json()["items"]
    )

    care_mutate = await client.put(
        f"/api/v1/elders/{elder_id}/consents/ai_voice_calls",
        headers=care_headers,
        json={"granted": False, "version": "1.0"},
    )
    assert care_mutate.status_code == 403

    # Care contact primary uniqueness swap
    c1 = await client.post(
        f"/api/v1/elders/{elder_id}/care-contacts",
        headers=elder_headers,
        json={
            "name": "Priya",
            "relationship": "daughter",
            "phone_e164": "+919811111111",
            "priority": 1,
            "is_primary": True,
        },
    )
    assert c1.status_code == 201
    c2 = await client.post(
        f"/api/v1/elders/{elder_id}/care-contacts",
        headers=elder_headers,
        json={
            "name": "Amit",
            "relationship": "son",
            "phone_e164": "+919822222222",
            "priority": 2,
            "is_primary": True,
        },
    )
    assert c2.status_code == 201

    contacts = await client.get(f"/api/v1/elders/{elder_id}/care-contacts", headers=elder_headers)
    assert contacts.status_code == 200
    primaries = [c for c in contacts.json()["items"] if c["is_primary"]]
    assert len(primaries) == 1
    assert primaries[0]["name"] == "Amit"
