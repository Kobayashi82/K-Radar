import pytest
from fastapi.testclient import TestClient

from k_radar import config, db, main

SECRET = "test-secret"


@pytest.fixture()
def client(tmp_path, monkeypatch):
    monkeypatch.setattr(config, "DB_PATH", str(tmp_path / "t.db"))
    monkeypatch.setattr(config, "REGISTER_SECRET", SECRET)
    main.limiter.reset()
    with TestClient(main.app) as c:
        yield c


def register(client, name, **kw):
    r = client.post("/register", json={"name": name, **kw})
    assert r.status_code == 200, r.text
    return r.json()


def auth(user):
    return {"Authorization": f"Bearer {user['token']}"}


def test_register_needs_secret_or_invite(client):
    assert client.post("/register", json={"name": "Ana"}).status_code == 403
    assert client.post("/register", json={"name": "Ana", "secret": "nope"}).status_code == 403
    assert client.post("/register", json={"name": "Ana", "invite": "ABCDEFGH"}).status_code == 403
    u = register(client, "Ana", secret=SECRET)
    assert u["token"] and u["ntfy_topic"].startswith("kr-") and u["paired_with"] is None


def test_pair_with_invite_and_see_each_other(client):
    ana = register(client, "Ana", secret=SECRET)
    bea = register(client, "Bea", secret=SECRET)
    code = client.post("/invites", headers=auth(ana)).json()["code"]
    assert len(code) == config.INVITE_DIGITS and code.isdigit()

    r = client.post(f"/invites/{code[:2]} {code[2:]}/accept", headers=auth(bea))
    assert r.status_code == 200
    assert r.json() == {"friend_id": ana["user_id"], "name": "Ana", "group_id": None, "group_name": None}

    assert [f["name"] for f in client.get("/friends", headers=auth(ana)).json()] == ["Bea"]
    assert [f["name"] for f in client.get("/friends", headers=auth(bea)).json()] == ["Ana"]

    # -- One use only
    assert client.post(f"/invites/{code}/accept", headers=auth(bea)).status_code == 404


def test_register_with_invite_pairs(client):
    ana = register(client, "Ana", secret=SECRET)
    code = client.post("/invites", headers=auth(ana)).json()["code"]
    bea = register(client, "Bea", invite=code)
    assert bea["paired_with"] == ana["user_id"]
    assert [f["name"] for f in client.get("/friends", headers=auth(ana)).json()] == ["Bea"]


def test_own_code_and_expired(client, monkeypatch):
    ana = register(client, "Ana", secret=SECRET)
    bea = register(client, "Bea", secret=SECRET)
    code = client.post("/invites", headers=auth(ana)).json()["code"]
    assert client.post(f"/invites/{code}/accept", headers=auth(ana)).status_code == 400
    monkeypatch.setattr(main, "now", lambda: 2**40)
    assert client.post(f"/invites/{code}/accept", headers=auth(bea)).status_code == 404


def test_unpair_removes_pair_and_its_rules(client):
    ana = register(client, "Ana", secret=SECRET)
    code = client.post("/invites", headers=auth(ana)).json()["code"]
    bea = register(client, "Bea", invite=code)
    r = client.post("/alerts", headers=auth(ana), json={"friend_id": bea["user_id"], "kind": "near", "distance_m": 2000})
    assert r.status_code == 200
    assert client.delete(f"/friends/{bea['user_id']}", headers=auth(ana)).status_code == 204
    assert client.get("/friends", headers=auth(bea)).json() == []
    conn = db.connect()
    assert conn.execute("SELECT COUNT(*) FROM alert_rules WHERE friend_id IS NOT NULL").fetchone()[0] == 0
    assert conn.execute("SELECT COUNT(*) FROM pairs").fetchone()[0] == 0
    assert client.delete(f"/friends/{bea['user_id']}", headers=auth(ana)).status_code == 404


def test_auth_required(client):
    assert client.get("/friends").status_code == 401
    assert client.get("/friends", headers={"Authorization": "Bearer x"}).status_code == 401


def test_rate_limit_on_accept(client):
    ana = register(client, "Ana", secret=SECRET)
    for _ in range(config.RATE_MAX_FAILURES):
        assert client.post("/invites/ZZZZZZZZ/accept", headers=auth(ana)).status_code == 404
    assert client.post("/invites/ZZZZZZZZ/accept", headers=auth(ana)).status_code == 429


def test_rate_limit_on_register(client):
    for _ in range(config.RATE_MAX_FAILURES):
        assert client.post("/register", json={"name": "X", "secret": "bad"}).status_code == 403
    assert client.post("/register", json={"name": "X", "secret": SECRET}).status_code == 429


def test_ghost_hides_everything_but_name(client):
    ana = register(client, "Ana", secret=SECRET)
    code = client.post("/invites", headers=auth(ana)).json()["code"]
    bea = register(client, "Bea", invite=code)
    conn = db.connect()
    conn.execute("INSERT INTO positions VALUES (?, 36.72, -4.42, 20, 1)", (ana["user_id"],))
    conn.execute("INSERT INTO positions VALUES (?, 36.73, -4.42, 20, 1)", (bea["user_id"],))
    f = client.get("/friends", headers=auth(ana)).json()[0]
    assert 1000 < f["distance_m"] < 1200 and f["bearing_deg"] < 1 and f["last_seen"]

    r = client.put("/settings", headers=auth(bea), json={"ghost": True, "name": "  Bea  M "})
    assert r.json() == {"user_id": bea["user_id"], "name": "Bea M", "ghost": True}
    f = client.get("/friends", headers=auth(ana)).json()[0]
    assert f["name"] == "Bea M" and f["distance_m"] is None and f["last_seen"] is None


def test_bad_names(client):
    assert client.post("/register", json={"name": "   ", "secret": SECRET}).status_code == 422
    assert client.post("/register", json={"name": "x" * 41, "secret": SECRET}).status_code == 422


def pair(client):
    ana = register(client, "Ana", secret=SECRET)
    code = client.post("/invites", headers=auth(ana)).json()["code"]
    bea = register(client, "Bea", invite=code)
    return ana, bea


def loc(client, user, lat, lon, acc=10):
    r = client.post("/location", headers=auth(user), json={"lat": lat, "lon": lon, "accuracy_m": acc})
    assert r.status_code == 200, r.text
    return r.json()


def test_location_modes_and_alerts(client):
    ana, bea = pair(client)
    # -- Alone (Bea never reported): a big fence
    r = loc(client, ana, 36.72, -4.42)
    assert r["mode"] == "FENCE" and r["fence"]["radius_m"] >= 150 and r["alerts"] == []
    # -- Bea 50 km away: FENCE too, and both see the distance
    r = loc(client, bea, 37.17, -4.42)
    assert r["mode"] == "FENCE"
    f = client.get("/friends", headers=auth(ana)).json()[0]
    assert 49_000 < f["distance_m"] < 51_000 and f["bearing_deg"] < 1
    # -- Bea arrives next to Ana (both precise and fresh): Bea is told now, Ana on her own next report (no push yet)
    r = loc(client, bea, 36.7209, -4.42)
    assert r["mode"] == "CLOSE" and r["fence"] is None and not r["high_accuracy"]
    assert [(a["name"], a["distance_m"]) for a in r["alerts"]] == [("Ana", 100)]
    r = loc(client, ana, 36.72, -4.42)
    assert r["mode"] == "CLOSE"
    assert [a["name"] for a in r["alerts"]] == ["Bea"]
    # -- Once only, until they are more than ALERT_EXIT_M apart
    assert loc(client, bea, 36.7209, -4.42)["alerts"] == []
    assert loc(client, ana, 36.72, -4.42)["alerts"] == []
    loc(client, bea, 36.74, -4.42)  # 2.2 km
    assert [a["name"] for a in loc(client, bea, 36.7205, -4.42)["alerts"]] == ["Ana"]


def test_location_rough_fix_asks_for_gps(client):
    ana, bea = pair(client)
    loc(client, bea, 36.72, -4.42)
    r = loc(client, ana, 36.76, -4.42, acc=3000)  # ~4.4 km, a cell-tower fix rougher than its fence
    assert r["mode"] == "NEAR" and r["high_accuracy"] and r["interval_s"] == config.RETRY_HIGH_ACCURACY_S


def test_ghost_forgets_position(client):
    ana, bea = pair(client)
    loc(client, ana, 36.72, -4.42)
    loc(client, bea, 36.73, -4.42)
    client.put("/settings", headers=auth(bea), json={"ghost": True})
    assert loc(client, bea, 36.73, -4.42)["mode"] == "GHOST"
    assert client.get("/friends", headers=auth(ana)).json()[0]["distance_m"] is None
    conn = db.connect()
    assert conn.execute("SELECT COUNT(*) FROM positions WHERE user_id = ?", (bea["user_id"],)).fetchone()[0] == 0
    # -- Ana's fence no longer counts Bea
    assert loc(client, ana, 36.72, -4.42)["fence"]["radius_m"] == config.FENCE_MAX_BASE_M


def test_location_validation(client):
    ana, _ = pair(client)
    for body in ({"lat": 91, "lon": 0, "accuracy_m": 10}, {"lat": 0, "lon": 0, "accuracy_m": 0}):
        assert client.post("/location", headers=auth(ana), json=body).status_code == 422


def test_radar(client):
    ana, bea = pair(client)
    code = client.post("/invites", headers=auth(ana)).json()["code"]
    cris = register(client, "Cris", invite=code)
    loc(client, bea, 36.73, -4.42, acc=12)
    r = client.get("/radar", headers=auth(ana)).json()
    assert [(f["name"], f["accuracy_m"]) for f in r] == [("Bea", 12)]  # Cris never located
    loc(client, cris, 36.74, -4.42)
    assert [f["name"] for f in client.get(f"/radar?ids={cris['user_id']}", headers=auth(ana)).json()] == ["Cris"]
    client.put("/settings", headers=auth(bea), json={"ghost": True})
    assert [f["name"] for f in client.get("/radar", headers=auth(ana)).json()] == ["Cris"]
    # -- Not a friend: never there
    dan = register(client, "Dan", secret=SECRET)
    loc(client, dan, 36.72, -4.42)
    assert [f["name"] for f in client.get(f"/radar?ids={dan['user_id']}", headers=auth(ana)).json()] == []
    assert client.get("/radar?ids=x", headers=auth(ana)).status_code == 422


def test_push_config_and_radar_open(client, monkeypatch):
    sent = []
    monkeypatch.setattr(main.push, "send", lambda ids, msg: sent.append((sorted(ids), msg)))
    ana, bea = pair(client)
    assert client.get("/push", headers=auth(ana)).json() is None  # no ntfy configured
    monkeypatch.setattr(config, "NTFY_TOKEN", "tk_server")
    monkeypatch.setattr(config, "NTFY_APP_TOKEN", "tk_app")
    p = client.get("/push", headers=auth(ana)).json()
    assert p == {"url": config.NTFY_PUBLIC_URL, "topic": ana["ntfy_topic"], "token": "tk_app"}

    main._radar_pushed.clear()
    loc(client, ana, 36.72, -4.42)
    loc(client, bea, 36.725, -4.42)  # ~550 m
    sent.clear()
    r = client.post("/radar/open", headers=auth(ana), json={"ids": []}).json()
    assert r == {"boosted": [bea["user_id"]], "woken": []}
    assert sent[0][0] == [bea["user_id"]] and sent[0][1]["t"] == "radar"
    # -- Not again within a minute
    assert client.post("/radar/open", headers=auth(ana), json={"ids": []}).json() == {"boosted": [], "woken": []}

    main._radar_pushed.clear()
    loc(client, bea, 36.82, -4.42)  # ~11 km: one report
    assert client.post("/radar/open", headers=auth(ana), json={}).json() == {"boosted": [], "woken": [bea["user_id"]]}
    # -- Still far: not woken again within the minute; but once their report puts them near, boosted at once
    assert client.post("/radar/open", headers=auth(ana), json={}).json() == {"boosted": [], "woken": []}
    loc(client, bea, 36.725, -4.42)
    assert client.post("/radar/open", headers=auth(ana), json={}).json() == {"boosted": [bea["user_id"]], "woken": []}
    assert client.post("/radar/open", headers=auth(ana), json={}).json() == {"boosted": [], "woken": []}
    main._radar_pushed.clear()
    loc(client, bea, 51.5, -0.12)  # London: nobody is woken
    assert client.post("/radar/open", headers=auth(ana), json={}).json() == {"boosted": [], "woken": []}


def test_alert_pushed_to_the_other(client, monkeypatch):
    sent = []
    monkeypatch.setattr(main.push, "send", lambda ids, msg: sent.append((sorted(ids), msg)))
    monkeypatch.setattr(config, "NTFY_TOKEN", "tk_server")
    ana, bea = pair(client)
    loc(client, ana, 36.72, -4.42)
    r = loc(client, bea, 36.7209, -4.42)
    assert [a["name"] for a in r["alerts"]] == ["Ana"]
    assert ([ana["user_id"]], {"t": "alert", "name": "Bea", "distance_m": 100, "kind": "near",
                                "threshold_m": 300}) in sent
    # -- Ana was told by push: not again on her own report
    assert loc(client, ana, 36.72, -4.42)["alerts"] == []


def test_ble_keys(client):
    import base64

    ana, bea = pair(client)
    cris = register(client, "Cris", secret=SECRET)
    ka = client.get("/ble-keys", headers=auth(ana)).json()
    kb = client.get("/ble-keys", headers=auth(bea)).json()
    assert [k["friend_id"] for k in ka] == [bea["user_id"]] and [k["friend_id"] for k in kb] == [ana["user_id"]]
    assert ka[0]["key"] == kb[0]["key"] and len(base64.b64decode(ka[0]["key"])) == 32
    assert client.get("/ble-keys", headers=auth(cris)).json() == []  # not paired: nothing
    client.put("/settings", headers=auth(bea), json={"ghost": True})
    assert client.get("/ble-keys", headers=auth(ana)).json() == []


def test_transfer_to_another_phone(client):
    ana, bea = pair(client)
    loc(client, ana, 36.72, -4.42)
    code = client.post("/transfer", headers=auth(ana)).json()["code"]
    new = register(client, "", invite=code)
    assert new["moved"] and new["user_id"] == ana["user_id"] and new["ntfy_topic"] != ana["ntfy_topic"]
    # -- The old phone is out; the new one keeps name and friends; the old position is gone
    assert client.get("/friends", headers=auth(ana)).status_code == 401
    assert [f["name"] for f in client.get("/friends", headers=auth(new)).json()] == ["Bea"]
    assert client.get("/settings", headers=auth(new)).json()["name"] == "Ana"
    assert client.get("/friends", headers=auth(bea)).json()[0]["distance_m"] is None
    # -- One use
    assert client.post("/register", json={"name": "X", "invite": code}).status_code == 403


def test_new_user_needs_a_name(client):
    ana = register(client, "Ana", secret=SECRET)
    code = client.post("/invites", headers=auth(ana)).json()["code"]
    assert client.post("/register", json={"invite": code}).status_code == 422


# ── groups (phase 7) ──────────────────────────────────────────────────


def invite(client, user, **body):
    r = client.post("/invites", headers=auth(user), json=body)
    assert r.status_code == 200, r.text
    return r.json()


def names(client, user):
    return [f["name"] for f in client.get("/friends", headers=auth(user)).json()]


def test_two_groups_with_one_member_in_common_do_not_see_each_other(client):
    koba = register(client, "Koba", secret=SECRET)
    fam = invite(client, koba, new_group="Familia")
    assert fam["group_name"] == "Familia" and len(fam["code"]) == 5
    ana = register(client, "Ana", invite=fam["code"])
    assert ana["group_name"] == "Familia"
    luis = register(client, "Luis", invite=invite(client, ana, group_id=fam["group_id"])["code"])
    work = invite(client, koba, new_group="Trabajo")
    marta = register(client, "Marta", invite=work["code"])
    pedro = register(client, "Pedro", secret=SECRET)
    assert client.post(f"/invites/{invite(client, marta, group_id=work['group_id'])['code']}/accept",
                       headers=auth(pedro)).json()["group_name"] == "Trabajo"

    assert names(client, koba) == ["Ana", "Luis", "Marta", "Pedro"]
    assert names(client, ana) == ["Koba", "Luis"]
    assert names(client, marta) == ["Koba", "Pedro"]
    assert client.get("/groups", headers=auth(ana)).json()[0]["name"] == "Familia"
    assert [g["name"] for g in client.get("/groups", headers=auth(koba)).json()] == ["Familia", "Trabajo"]
    friends = {f["name"]: f for f in client.get("/friends", headers=auth(koba)).json()}
    assert friends["Ana"]["groups"] == [fam["group_id"]] and not friends["Ana"]["direct"]

    # -- Positions and Bluetooth keys follow the groups too
    for u, lat in ((koba, 36.72), (ana, 36.7205), (marta, 36.721)):
        loc(client, u, lat, -4.42)
    assert [r["name"] for r in client.get("/radar", headers=auth(ana)).json()] == ["Koba"]
    assert {k["friend_id"] for k in client.get("/ble-keys", headers=auth(ana)).json()} == {
        koba["user_id"], luis["user_id"]}

    # -- Leaving: no longer seen (and the owner's leaving passes the group on)
    assert client.delete(f"/groups/{fam['group_id']}/members/{koba['user_id']}", headers=auth(koba)).status_code == 204
    assert names(client, ana) == ["Luis"]
    assert client.get("/groups", headers=auth(ana)).json()[0]["owner_id"] == ana["user_id"]


def test_group_owner_rules(client):
    koba = register(client, "Koba", secret=SECRET)
    g = invite(client, koba, new_group="Familia")
    ana = register(client, "Ana", invite=g["code"])
    gid = g["group_id"]
    assert client.put(f"/groups/{gid}", headers=auth(ana), json={"owner_only": True}).status_code == 403
    assert client.put(f"/groups/{gid}", headers=auth(koba), json={"owner_only": True, "name": "Casa"}).status_code == 204
    assert client.post("/invites", headers=auth(ana), json={"group_id": gid}).status_code == 403
    assert client.delete(f"/groups/{gid}/members/{koba['user_id']}", headers=auth(ana)).status_code == 403
    assert client.delete(f"/groups/{gid}/members/{ana['user_id']}", headers=auth(koba)).status_code == 204
    assert names(client, koba) == []
    assert client.post("/invites", headers=auth(ana), json={"group_id": gid}).status_code == 404
    assert client.delete(f"/groups/{gid}", headers=auth(koba)).status_code == 204
    assert client.get("/groups", headers=auth(koba)).json() == []


def test_alert_rules_at_several_distances(client, monkeypatch):
    sent = []
    monkeypatch.setattr(main.push, "send", lambda ids, msg: sent.append((sorted(ids), msg)))
    monkeypatch.setattr(config, "NTFY_TOKEN", "tk_server")
    ana, bea = pair(client)
    rules = client.get("/alerts", headers=auth(ana)).json()
    assert [(r["kind"], r["distance_m"]) for r in rules] == [("near", 300)]  # the default one
    client.delete(f"/alerts/{rules[0]['id']}", headers=auth(ana))
    for d in (2000, 500):
        r = client.post("/alerts", headers=auth(ana), json={"friend_id": bea["user_id"], "kind": "near", "distance_m": d})
        assert r.status_code == 200
    assert client.post("/alerts", headers=auth(ana), json={"kind": "far", "distance_m": 5}).status_code == 422
    assert client.post("/alerts", headers=auth(ana), json={"friend_id": 999, "kind": "near",
                                                          "distance_m": 500}).status_code == 404
    # -- Bea sees, on Ana's card, what Ana is told about her
    ana_card = client.get("/friends", headers=auth(bea)).json()[0]
    assert [(w["kind"], w["distance_m"]) for w in ana_card["watching"]] == [("near", 500), ("near", 2000)]

    loc(client, ana, 36.72, -4.42)
    loc(client, bea, 36.76, -4.42)  # ~4.4 km
    r = loc(client, bea, 36.733, -4.42)  # ~1.4 km: Ana's 2 km rule fires, by push
    assert [m for _, m in sent if m["t"] == "alert"] == [
        {"t": "alert", "name": "Bea", "distance_m": 1446, "kind": "near", "threshold_m": 2000}]
    assert r["alerts"] == []  # Bea has no rules about Ana (she deleted none, but hers is 300 m)
    loc(client, bea, 36.7235, -4.42)  # ~390 m: the 500 m one
    alerts = [m for _, m in sent if m["t"] == "alert"]
    assert [a["threshold_m"] for a in alerts] == [2000, 500]
    loc(client, bea, 36.722, -4.42)  # closer: nothing new
    assert len([m for _, m in sent if m["t"] == "alert"]) == 2


def test_add_people_i_already_see_to_a_group(client, monkeypatch):
    sent = []
    monkeypatch.setattr(main.push, "send", lambda ids, msg: sent.append((sorted(ids), msg)))
    monkeypatch.setattr(config, "NTFY_TOKEN", "tk_server")
    koba = register(client, "Koba", secret=SECRET)
    ana = register(client, "Ana", invite=invite(client, koba)["code"])
    luis = register(client, "Luis", invite=invite(client, koba)["code"])
    cris = register(client, "Cris", secret=SECRET)
    g = client.post("/groups", headers=auth(koba), json={"name": "Trabajo"}).json()
    assert g["name"] == "Trabajo" and [m["name"] for m in g["members"]] == ["Koba"]
    gid = g["id"]
    # -- Only people I see; and nobody joins until they accept
    assert client.post(f"/groups/{gid}/requests", headers=auth(koba), json={"user_ids": [cris["user_id"]]}).status_code == 404
    assert client.post(f"/groups/{gid}/requests", headers=auth(koba),
                       json={"user_ids": [ana["user_id"], luis["user_id"]]}).status_code == 204
    assert ([ana["user_id"], luis["user_id"]], {"t": "group", "group": "Trabajo", "by": "Koba"}) in sent
    assert names(client, ana) == ["Koba"]
    assert [p["name"] for p in client.get("/groups", headers=auth(koba)).json()[0]["pending"]] == ["Ana", "Luis"]
    reqs = client.get("/group-requests", headers=auth(ana)).json()
    assert reqs == [{"group_id": gid, "group_name": "Trabajo", "by_name": "Koba", "members": 1, "member_names": ["Koba"]}]
    assert client.post(f"/group-requests/{gid}/accept", headers=auth(ana)).status_code == 204
    assert client.delete(f"/group-requests/{gid}", headers=auth(luis)).status_code == 204
    assert client.post(f"/group-requests/{gid}/accept", headers=auth(luis)).status_code == 404
    assert names(client, ana) == ["Koba"]  # Luis refused: Ana and Luis still don't see each other
    group = client.get("/groups", headers=auth(koba)).json()[0]
    assert [m["name"] for m in group["members"]] == ["Koba", "Ana"] and group["pending"] == []


def test_group_requests_expire(client, monkeypatch):
    monkeypatch.setattr(main.push, "send", lambda ids, msg: None)
    koba = register(client, "Koba", secret=SECRET)
    ana = register(client, "Ana", invite=invite(client, koba)["code"])
    gid = client.post("/groups", headers=auth(koba), json={"name": "Trabajo"}).json()["id"]
    client.post(f"/groups/{gid}/requests", headers=auth(koba), json={"user_ids": [ana["user_id"]]})
    assert len(client.get("/group-requests", headers=auth(ana)).json()) == 1
    monkeypatch.setattr(config, "GROUP_REQUEST_TTL_S", -1)  # -- as if a week had gone by
    assert client.get("/groups", headers=auth(koba)).json()[0]["pending"] == []
    assert client.get("/group-requests", headers=auth(ana)).json() == []
    assert client.post(f"/group-requests/{gid}/accept", headers=auth(ana)).status_code == 404
