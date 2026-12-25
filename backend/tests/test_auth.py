"""Synthetic accounts only. No access to the real account database or mailbox."""

import sqlite3
from contextlib import closing

import pytest
from fastapi.testclient import TestClient

from app.main import app

EMAIL = "sample-a@example.com"
PASSWORD = "synthetic-for-tests-only"


@pytest.fixture
def isolated(tmp_path, monkeypatch):
    path = tmp_path / "临时用户" / "auth.sqlite3"
    monkeypatch.setenv("MINGLU_AUTH_DB", str(path))
    monkeypatch.delenv("MINGLU_AUTH_SECRET", raising=False)

    return app, path


def register(client, email=EMAIL):
    response = client.post(
        "/auth/register", json={"email": email, "password": PASSWORD}
    )
    assert response.status_code == 201, response.text
    result = response.json()
    assert set(result) == {"id", "email", "display_name", "is_verified"}
    assert result["email"] == email and result["is_verified"] is False
    return result["id"]


def login(client, email=EMAIL):
    response = client.post(
        "/auth/login", data={"username": email, "password": PASSWORD}
    )
    assert response.status_code == 200, response.text
    return {"Authorization": "Bearer " + response.json()["access_token"]}


def test_registration_login_profile_logout(isolated):
    app, path = isolated
    with TestClient(app) as client:
        assert client.get("/users/me").status_code == 401
        who = register(client)
        assert (
            client.post(
                "/auth/register", json={"email": EMAIL.upper(), "password": PASSWORD}
            ).status_code
            == 400
        )
        assert (
            client.post(
                "/auth/login", data={"username": EMAIL, "password": "wrong"}
            ).status_code
            == 400
        )
        one, two = login(client), login(client)
        assert one != two
        assert client.get("/users/me", headers=one).json()["id"] == who
        renamed = client.post(
            "/users/me/name", headers=one, json={"display_name": "路路"}
        )
        assert renamed.status_code == 200 and renamed.json()["display_name"] == "路路"
        r = client.patch("/users/me", headers=one, json={"display_name": "  小路  "})
        assert r.status_code == 200 and r.json()["display_name"] == "小路"
        with closing(sqlite3.connect(path)) as db:
            hashes = [r[0] for r in db.execute("SELECT token FROM accesstoken")]
            assert len(hashes) == 2 and one["Authorization"].split()[1] not in hashes
            assert (
                db.execute("SELECT hashed_password FROM user").fetchone()[0] != PASSWORD
            )
        assert client.post("/auth/logout", headers=one).status_code == 204
        assert client.get("/users/me", headers=one).status_code == 401
        assert client.get("/users/me", headers=two).json()["display_name"] == "小路"


def test_self_deletion_revokes_sessions_and_preserves_other_account(isolated):
    app, path = isolated
    with TestClient(app) as client:
        register(client)
        other = register(client, "sample-b@example.com")
        one, two, separate = (
            login(client),
            login(client),
            login(client, "sample-b@example.com"),
        )

        def erase(password):
            return client.request(
                "DELETE", "/users/me", headers=one, json={"password": password}
            )

        assert erase("incorrect").status_code == 403
        assert client.get("/users/me", headers=two).status_code == 200
        assert erase(PASSWORD).status_code == 204
        for session in [one, two]:
            assert client.get("/users/me", headers=session).status_code == 401
        assert client.get("/users/me", headers=separate).json()["id"] == other
        assert (
            client.post(
                "/auth/login", data={"username": EMAIL, "password": PASSWORD}
            ).status_code
            == 400
        )
        with closing(sqlite3.connect(path)) as db:
            assert db.execute("SELECT COUNT(*) FROM user").fetchone()[0] == 1
            assert db.execute("SELECT COUNT(*) FROM accesstoken").fetchone()[0] == 1


def test_narrow_schemas_and_password_policy(isolated):
    app, _ = isolated
    with TestClient(app) as client:
        data = {"email": EMAIL, "password": PASSWORD}
        assert (
            client.post(
                "/auth/register", json=dict(data, is_superuser=True)
            ).status_code
            == 422
        )
        assert (
            client.post("/auth/register", json=dict(data, password="short")).status_code
            == 400
        )
        register(client)
        auth = login(client)
        for body in (
            {"password": PASSWORD},
            {"is_superuser": True},
            {"email": EMAIL},
            {"display_name": "  "},
        ):
            assert client.patch("/users/me", headers=auth, json=body).status_code == 422
        assert (
            client.request(
                "DELETE", "/users/me", json={"password": PASSWORD}
            ).status_code
            == 401
        )


def test_persistent_account_and_expiry(isolated, monkeypatch):
    app, path = isolated
    monkeypatch.setenv("MINGLU_AUTH_SECRET", "test-only-not-for-real-deployments")
    with TestClient(app) as client:
        who = register(client)
        auth = login(client)
    with TestClient(app) as client:
        assert client.get("/users/me", headers=auth).json()["id"] == who
        with closing(sqlite3.connect(path)) as db:
            db.execute("UPDATE accesstoken SET created_at = '2020-01-01 00:00:00'")
            db.commit()
        assert client.get("/users/me", headers=auth).status_code == 401
        assert client.get("/users/me", headers=login(client)).json()["id"] == who
