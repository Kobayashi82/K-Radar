import pytest
from fastapi.testclient import TestClient

from k_radar import config, db, main, tracker
from k_radar.tracker import Fix

SECRET = "test-secret"
ADMIN = {"Remote-User": "kobayashi82"}


@pytest.fixture()
def client(tmp_path, monkeypatch):
    monkeypatch.setattr(config, "DB_PATH", str(tmp_path / "t.db"))
    monkeypatch.setattr(config, "REGISTER_SECRET", SECRET)
    monkeypatch.setattr(main.push, "send", lambda ids, msg: None)
    main.limiter.reset()
    with TestClient(main.app) as c:
        yield c


def register(client, name, **kw):
    r = client.post("/register", json={"name": name, **kw})
    assert r.status_code == 200, r.text
    return r.json()


def auth(user):
    return {"Authorization": f"Bearer {user['token']}"}


def test_only_through_authelia(client):
    assert client.get("/admin").status_code == 403
    assert client.get("/admin/api/state").status_code == 403
    assert client.get("/admin", headers=ADMIN).text.startswith("<!DOCTYPE html>")


def test_revoke_someone_i_do_not_see(client, monkeypatch):
    koba = register(client, "Koba", secret=SECRET)
    g = client.post("/groups", headers=auth(koba), json={"name": "Familia"}).json()
    code = client.post("/invites", headers=auth(koba), json={"group_id": g["id"]}).json()["code"]
    dani = register(client, "Dani", invite=code)
    # -- Dani passes a code on to a stranger: Koba is not paired with them, but sees them in the group
    code2 = client.post("/invites", headers=auth(dani)).json()["code"]
    eve = register(client, "Eve", invite=code2)
    client.post(f"/groups/{g['id']}/requests", headers=auth(dani), json={"user_ids": [eve["user_id"]]})
    client.post(f"/group-requests/{g['id']}/accept", headers=auth(eve))
    s = client.get("/admin/api/state", headers=ADMIN).json()
    e = next(u for u in s["users"] if u["name"] == "Eve")
    assert e["paired_with"] == [dani["user_id"]] and e["groups"] == [g["id"]]

    assert client.delete(f"/admin/api/users/{eve['user_id']}", headers=ADMIN).status_code == 204
    assert [f["name"] for f in client.get("/friends", headers=auth(koba)).json()] == ["Dani"]
    assert [f["name"] for f in client.get("/friends", headers=auth(dani)).json()] == ["Koba"]
    assert client.get("/friends", headers=auth(eve)).status_code == 401  # their phone stops working


def test_revoking_an_owner_passes_the_group_on(client):
    koba = register(client, "Koba", secret=SECRET)
    g = client.post("/groups", headers=auth(koba), json={"name": "Familia"}).json()
    code = client.post("/invites", headers=auth(koba), json={"group_id": g["id"]}).json()["code"]
    dani = register(client, "Dani", invite=code)
    assert client.delete(f"/admin/api/users/{koba['user_id']}", headers=ADMIN).status_code == 204
    groups = client.get("/groups", headers=auth(dani)).json()
    assert groups[0]["owner_id"] == dani["user_id"]


def test_rename_put_out_delete_group_and_cancel_code(client, monkeypatch):
    koba = register(client, "Koba", secret=SECRET)
    g = client.post("/groups", headers=auth(koba), json={"name": "Familia"}).json()
    code = client.post("/invites", headers=auth(koba), json={"group_id": g["id"]}).json()["code"]
    dani = register(client, "Dani", invite=code)
    assert client.put(f"/admin/api/users/{dani['user_id']}", headers=ADMIN, json={"name": "Daniel"}).status_code == 204
    assert client.put(f"/admin/api/users/{dani['user_id']}", headers=ADMIN, json={"name": " "}).status_code == 422
    assert client.delete(f"/admin/api/groups/{g['id']}/members/{dani['user_id']}", headers=ADMIN).status_code == 204
    assert client.get("/friends", headers=auth(koba)).json() == []
    code = client.post("/invites", headers=auth(koba)).json()["code"]
    assert [i["code"] for i in client.get("/admin/api/state", headers=ADMIN).json()["invites"]] == [code]
    assert client.delete(f"/admin/api/invites/{code}", headers=ADMIN).status_code == 204
    assert client.post(f"/invites/{code}/accept", headers=auth(dani)).status_code == 404
    assert client.delete(f"/admin/api/groups/{g['id']}", headers=ADMIN).status_code == 204
    assert client.get("/groups", headers=auth(koba)).json() == []

    # -- The vehicles group stays as it is
    monkeypatch.setattr(config, "TKSTAR_OWNER", koba["user_id"])

    class Fake:
        device_id = "1"

        def last_fix(self):
            return Fix(36.7, -4.4, 1_000_000)

    tracker.poll_once(Fake(), db.connect(), 1_000_030)
    vg = client.get("/groups", headers=auth(koba)).json()[0]
    assert client.delete(f"/admin/api/groups/{vg['id']}", headers=ADMIN).status_code == 403


def test_root_goes_to_admin(client):
    r = client.get("/", follow_redirects=False)
    assert r.status_code == 302 and r.headers["location"] == "/admin"


def test_a_gps_is_not_revoked(client, monkeypatch):
    koba = register(client, "Koba", secret=SECRET)
    monkeypatch.setattr(config, "TKSTAR_OWNER", koba["user_id"])

    class Fake:
        device_id = "1"

        def last_fix(self):
            return Fix(36.7, -4.4, 1_000_000)

    conn = db.connect()
    tracker.poll_once(Fake(), conn, 1_000_030)
    car = conn.execute("SELECT user_id FROM trackers").fetchone()[0]
    assert client.delete(f"/admin/api/users/{car}", headers=ADMIN).status_code == 403
