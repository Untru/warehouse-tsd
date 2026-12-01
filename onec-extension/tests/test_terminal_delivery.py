"""Native HTTP regression for two dedicated, registered test terminals on one warehouse.

Provide TSD_TEST_URL ending in /hs/tsd/v1, TSD_TEST_USER, TSD_TEST_PASSWORD,
TSD_TEST_BADGE, TSD_TEST_PIN and TSD_TEST_{A,B}_{INSTALL,KEY}. The fixture
must have three or more active assigned tasks and remain stable during this test.
Only the delivery positions of these test installations are reset.
"""
import base64
import hashlib
import json
import os
from unittest import SkipTest

import requests


def terminal(slot):
    session = requests.Session()
    session.auth = (os.environ["TSD_TEST_USER"], os.environ["TSD_TEST_PASSWORD"])
    session.headers.update({
        "X-TSD-Install": os.environ[f"TSD_TEST_{slot}_INSTALL"],
        "X-TSD-Key": os.environ[f"TSD_TEST_{slot}_KEY"],
    })
    login = post(session, "/auth/badge-login", {
        "badgeCode": os.environ["TSD_TEST_BADGE"],
        "pin": os.environ["TSD_TEST_PIN"],
    })
    session.headers["X-Operator-Token"] = login["accessToken"]
    return session


def post(session, route, body, expected_status=200):
    url = os.environ["TSD_TEST_URL"].rstrip("/") + route
    response = session.post(url, json=body, timeout=(10, 120))
    assert response.status_code == expected_status, (route, response.status_code)
    return response.json()


def page(session, scope="", previous="", limit=2):
    data = post(session, "/terminal/sync/page", {
        "scope": scope, "batchId": previous, "limit": limit,
    })
    if "parts" not in data:
        return data
    parts = bytearray()
    for number in range(data["parts"]):
        part = post(session, "/terminal/sync/part", {
            "scope": scope or data["scope"], "batchId": data["batchId"], "part": number,
        })
        assert (part["scope"], part["batchId"], part["part"]) == (data["scope"], data["batchId"], number)
        parts.extend(base64.b64decode(part["data"], validate=True))
    assert hashlib.sha256(parts).hexdigest() == data["sha256"]
    full_page = json.loads(parts)
    assert (full_page["scope"], full_page["batchId"]) == (data["scope"], data["batchId"])
    return full_page


def acknowledge(session, batch):
    response = post(session, "/terminal/sync/ack", {
        "scope": batch["scope"], "batchId": batch["batchId"],
    })
    assert response["batchId"] == batch["batchId"]


def receive_all(session, batch, limit):
    received = {}
    while batch["batchId"]:
        new_ids = {doc["docId"] for doc in batch["documents"]}
        assert received.keys().isdisjoint(new_ids)
        received.update({doc["docId"]: doc["version"] for doc in batch["documents"]})
        assert all(doc["warehouseId"] == batch["warehouseId"] for doc in batch["documents"])
        acknowledge(session, batch)
        batch = page(session, batch["scope"], batch["batchId"], limit)
    assert not batch["documents"] and not batch["removedIds"] and not batch["hasMore"]
    return received


def test_two_recipients():
    if not os.environ.get("TSD_TEST_URL"):
        raise SkipTest("Set TSD_TEST_URL for the dedicated 1C integration test.")
    with terminal("A") as first, terminal("B") as second:
        a = page(first, limit=2)
        b = page(second, limit=3)
        assert len(a["documents"]) == 2 and len(b["documents"]) == 3
        assert a["scope"] != b["scope"] and a["batchId"] != b["batchId"]
        assert a == page(first, limit=2)
        stale = post(first, "/terminal/sync/ack", {"scope": a["scope"], "batchId": b["batchId"]}, 409)
        assert stale["code"] == "SYNC_RESET"
        acknowledge(first, a)
        first_docs = receive_all(first, a, 2)
        assert b == page(second, limit=3)
        second_docs = receive_all(second, b, 3)
        assert first_docs == second_docs
        print(f"Two independent terminals saved the same {len(first_docs)} document versions.")


if __name__ == "__main__":
    test_two_recipients()
