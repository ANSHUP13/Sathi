from httpx import AsyncClient


async def register_account(
    client: AsyncClient,
    *,
    account_type: str = "elder",
    phone_e164: str | None = "+919876543210",
    email: str | None = None,
    display_name: str = "Ramesh Sharma",
    device_id: str = "dev-1",
) -> dict:
    resp = await client.post(
        "/api/v1/auth/register",
        json={
            "account_type": account_type,
            "phone_e164": phone_e164,
            "email": email,
            "password": "StrongPassword123!",
            "display_name": display_name,
            "device_id": device_id,
        },
    )
    assert resp.status_code == 201, resp.text
    return resp.json()


async def test_healthz(client: AsyncClient) -> None:
    resp = await client.get("/healthz")
    assert resp.status_code == 200
    assert resp.json() == {"status": "ok"}
    assert resp.headers["X-Request-ID"].startswith("req_")


async def test_register_login_refresh_and_reuse_detection(client: AsyncClient) -> None:
    auth = await register_account(client)
    first_refresh = auth["refresh_token"]
    access_token = auth["access_token"]

    # Duplicate phone fails with standard error envelope
    dup = await client.post(
        "/api/v1/auth/register",
        json={
            "account_type": "elder",
            "phone_e164": "+919876543210",
            "password": "StrongPassword123!",
            "display_name": "Duplicate",
            "device_id": "dev-1",
        },
    )
    assert dup.status_code == 409
    assert dup.json()["error"]["code"] == "CONFLICT"

    # Login succeeds
    login = await client.post(
        "/api/v1/auth/login",
        json={
            "identifier": "+919876543210",
            "password": "StrongPassword123!",
            "device_id": "dev-1",
        },
    )
    assert login.status_code == 200

    # Refresh rotates token
    refreshed = await client.post(
        "/api/v1/auth/refresh",
        json={"refresh_token": first_refresh, "device_id": "dev-1"},
    )
    assert refreshed.status_code == 200
    second_refresh = refreshed.json()["refresh_token"]
    assert second_refresh != first_refresh

    # Replaying first_refresh triggers TOKEN_REUSE_DETECTED and revokes second_refresh too
    replay = await client.post(
        "/api/v1/auth/refresh",
        json={"refresh_token": first_refresh, "device_id": "dev-1"},
    )
    assert replay.status_code == 401
    assert replay.json()["error"]["code"] == "TOKEN_REUSE_DETECTED"

    after_revoke = await client.post(
        "/api/v1/auth/refresh",
        json={"refresh_token": second_refresh, "device_id": "dev-1"},
    )
    assert after_revoke.status_code == 401
    assert after_revoke.json()["error"]["code"] == "TOKEN_REUSE_DETECTED"

    # Profile & preferences update
    headers = {"Authorization": f"Bearer {access_token}"}
    patch_prof = await client.patch(
        "/api/v1/users/me",
        headers=headers,
        json={"preferred_name": "Baba", "preferred_language": "bho-IN"},
    )
    assert patch_prof.status_code == 200
    assert patch_prof.json()["preferred_name"] == "Baba"

    patch_pref = await client.patch(
        "/api/v1/users/me/preferences",
        headers=headers,
        json={"font_scale": 1.4, "preferred_topics": ["gardening"]},
    )
    assert patch_pref.status_code == 200
    assert patch_pref.json()["font_scale"] == 1.4

    # Entitlements available
    ent = await client.get("/api/v1/subscriptions/entitlements", headers=headers)
    assert ent.status_code == 200
    assert ent.json()["max_daily_calls"] == 2


async def test_register_elder_with_emergency_contact_and_profile_info(
    client: AsyncClient,
) -> None:
    resp = await client.post(
        "/api/v1/auth/register",
        json={
            "account_type": "elder",
            "phone_e164": "+919877777777",
            "password": "StrongPassword123!",
            "display_name": "Kusum Devi",
            "preferred_name": "Kusum ji",
            "date_of_birth": "1952-05-14",
            "preferred_language": "hi-IN",
            "address": {"city": "Lucknow"},
            "emergency_contact": {
                "name": "Priya",
                "relationship": "Daughter",
                "phone_e164": "+919811111111",
            },
            "health_info": {
                "medical_conditions": ["Hypertension"],
                "preferred_hospital_name": "SGPGI Lucknow",
            },
            "device_id": "dev-elder-full",
        },
    )
    assert resp.status_code == 201, resp.text
    user = resp.json()["user"]
    elder_id = user["id"]
    assert user["preferred_name"] == "Kusum ji"
    assert user["date_of_birth"] == "1952-05-14"
    assert user["address"] == {"city": "Lucknow"}

    headers = {"Authorization": f"Bearer {resp.json()['access_token']}"}
    contacts = await client.get(f"/api/v1/elders/{elder_id}/care-contacts", headers=headers)
    assert contacts.status_code == 200
    assert len(contacts.json()["items"]) == 1
    assert contacts.json()["items"][0]["is_primary"] is True
    assert contacts.json()["items"][0]["phone_e164"] == "+919811111111"

    health = await client.get(f"/api/v1/elders/{elder_id}/health/profile", headers=headers)
    assert health.status_code == 200
    assert health.json()["medical_conditions"] == ["Hypertension"]
    assert health.json()["preferred_hospital"] == {"name": "SGPGI Lucknow"}

    # Triggering emergency immediately dispatches Tier 1 alert to the registered contact
    emg = await client.post(
        f"/api/v1/elders/{elder_id}/emergency/trigger",
        headers=headers,
        json={"trigger_type": "sos_button"},
    )
    assert emg.status_code == 201
    assert len(emg.json()["dispatches"]) == 1
    assert emg.json()["dispatches"][0]["escalation_tier"] == 1


async def test_google_auth_signup_and_returning_login(client: AsyncClient) -> None:
    from app.infrastructure.auth.google import (
        GoogleTokenClaims,
        GoogleTokenVerifier,
        get_google_verifier,
    )
    from app.main import app

    class FakeGoogleVerifier(GoogleTokenVerifier):
        async def verify_id_token(self, id_token: str) -> GoogleTokenClaims:
            assert id_token == "valid-google-id-token-123456"
            return GoogleTokenClaims(
                sub="google-sub-001",
                email="Meera.Google@example.com",
                email_verified=True,
                name="Meera Devi",
            )

    app.dependency_overrides[get_google_verifier] = lambda: FakeGoogleVerifier()
    try:
        signup = await client.post(
            "/api/v1/auth/google",
            json={
                "id_token": "valid-google-id-token-123456",
                "device_id": "and-google-1",
                "account_type": "elder",
                "emergency_contact": {
                    "name": "Rahul",
                    "relationship": "Son",
                    "phone_e164": "+919844444444",
                },
            },
        )
        assert signup.status_code == 200, signup.text
        s_data = signup.json()
        assert s_data["is_new_user"] is True
        assert s_data["user"]["email"] == "meera.google@example.com"
        assert s_data["user"]["display_name"] == "Meera Devi"

        elder_id = s_data["user"]["id"]
        hdr = {"Authorization": f"Bearer {s_data['access_token']}"}
        contacts = await client.get(f"/api/v1/elders/{elder_id}/care-contacts", headers=hdr)
        assert len(contacts.json()["items"]) == 1

        # Second login with same Google account returns existing user (is_new_user=False)
        login_again = await client.post(
            "/api/v1/auth/google",
            json={"id_token": "valid-google-id-token-123456", "device_id": "and-google-1"},
        )
        assert login_again.status_code == 200
        assert login_again.json()["is_new_user"] is False
        assert login_again.json()["user"]["id"] == elder_id
    finally:
        app.dependency_overrides.pop(get_google_verifier, None)


async def test_two_step_signup_then_elder_setup(client: AsyncClient) -> None:
    basic = await register_account(client, phone_e164="+919899990000", device_id="el-2step")
    assert basic["user"]["setup_completed"] is False
    headers = {"Authorization": f"Bearer {basic['access_token']}"}

    setup_res = await client.post(
        "/api/v1/users/me/elder-setup",
        headers=headers,
        json={
            "age": 72,
            "education": "Graduate",
            "preferred_name": "Dadaji",
            "preferred_language": "hi-IN",
            "city": "Jaipur",
            "living_situation": "With spouse",
            "medical_conditions": ["Diabetes"],
            "allergies": ["Sulfa"],
            "preferred_hospital_name": "SMS Hospital",
            "health_notes": "Morning insulin",
            "interests": ["Bhakti music", "Gardening"],
            "emergency_contact": {
                "name": "Neha",
                "relationship": "Daughter",
                "phone_e164": "+919811223344",
            },
            "allow_ai_voice_calls": True,
        },
    )
    assert setup_res.status_code == 200, setup_res.text
    prof = setup_res.json()
    assert prof["setup_completed"] is True
    assert prof["preferred_name"] == "Dadaji"
    assert prof["preferences"]["age"] == 72
    assert prof["preferences"]["education"] == "Graduate"

    elder_id = prof["id"]
    contacts_res = await client.get(f"/api/v1/elders/{elder_id}/care-contacts", headers=headers)
    assert contacts_res.status_code == 200
    assert contacts_res.json()["items"][0]["name"] == "Neha"

    health_res = await client.get(f"/api/v1/elders/{elder_id}/health/profile", headers=headers)
    assert health_res.status_code == 200
    assert health_res.json()["medical_conditions"] == ["Diabetes"]

    consents_res = await client.get(f"/api/v1/elders/{elder_id}/consents", headers=headers)
    assert consents_res.status_code == 200
    ai_consent = next(c for c in consents_res.json()["items"] if c["consent_type"] == "ai_voice_calls")
    assert ai_consent["granted"] is True

    # Fetch and update full elder profile bundle from Profile section
    get_bundle = await client.get("/api/v1/users/me/elder-setup", headers=headers)
    assert get_bundle.status_code == 200
    bundle = get_bundle.json()
    assert bundle["age"] == 72
    assert bundle["education"] == "Graduate"
    assert bundle["emergency_contact"]["name"] == "Neha"

    update_bundle = await client.post(
        "/api/v1/users/me/elder-setup",
        headers=headers,
        json={
            "display_name": "Rameshwar Sharma",
            "age": 73,
            "education": "Post-Graduate",
            "preferred_name": "Baba ji",
            "preferred_language": "en-IN",
            "city": "Pune",
            "living_situation": "With family",
            "medical_conditions": ["Hypertension", "Diabetes"],
            "allergies": [],
            "preferred_hospital_name": "Ruby Hall",
            "health_notes": "Evening walk",
            "interests": ["Music"],
            "emergency_contact": {
                "name": "Neha",
                "relationship": "Daughter",
                "phone_e164": "+919811223344",
            },
            "allow_ai_voice_calls": True,
        },
    )
    assert update_bundle.status_code == 200
    assert update_bundle.json()["display_name"] == "Rameshwar Sharma"
    assert update_bundle.json()["preferences"]["age"] == 73
    assert update_bundle.json()["preferences"]["education"] == "Post-Graduate"
