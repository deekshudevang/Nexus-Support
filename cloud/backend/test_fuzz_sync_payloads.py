"""Property-based, malformed-corpus, and bounded-input fuzz tests for cloud sync payload parsers (Task 1.4)."""

import os
import random
import time
import tracemalloc

from fastapi.testclient import TestClient
from pydantic import ValidationError
import pytest

from app.api.gateway_sync import LocationEventIn, NodeStatus, SosPacket
from main import MAX_REQUEST_BODY_BYTES, app

FUZZ_SEED = int(os.getenv("FUZZ_SEED", "20261208"))
FUZZ_ITERATIONS = int(os.getenv("FUZZ_ITERATIONS", "300"))
GW_HEADERS = {"X-Gateway-Key": "gw_key_valid_1"}


def test_sync_models_property_roundtrip_and_coordinate_bounds():
    rng = random.Random(FUZZ_SEED)
    for i in range(FUZZ_ITERATIONS):
        lat = rng.uniform(-90.0, 90.0)
        lon = rng.uniform(-180.0, 180.0)
        sev = rng.randint(1, 10)
        hops = rng.randint(0, 255)
        msg_len = rng.randint(0, 512)
        msg = "".join(rng.choice("abcdABCD0123 \n\t!@#{}[]") for _ in range(msg_len))

        sos = SosPacket(
            uuid=f"fuzz-sos-{i}",
            senderId=f"node-{i % 17}",
            senderName=f"Node {i}",
            emergencyType=rng.choice(["MEDICAL", "FIRE", "FLOOD", "OTHER"]),
            severity=sev,
            latitude=lat,
            longitude=lon,
            gpsFixAvailable=rng.choice([True, False, None]),
            message=msg,
            timestamp=1750000000 + i,
            status=rng.choice(["ACTIVE", "PENDING", "SENT", "RELAYED"]),
            hopCount=hops,
        )
        assert -90.0 <= sos.latitude <= 90.0
        assert -180.0 <= sos.longitude <= 180.0

        node = NodeStatus(
            deviceId=f"node-{i % 17}",
            displayName=f"Beacon {i}",
            role="relay",
            batteryLevel=rng.randint(0, 100),
            needsHelp=rng.choice([True, False]),
            latitude=lat,
            longitude=lon,
            timestamp=1750000000 + i,
        )
        assert 0 <= node.batteryLevel <= 100

        loc = LocationEventIn(
            eventId=f"loc-{i}",
            peerId=f"node-{i % 17}",
            latitude=lat,
            longitude=lon,
            accuracy=rng.uniform(0.0, 500.0),
            timestamp=1750000000 + i,
            sequenceNumber=rng.randint(0, 100000),
            signature="a" * rng.randint(0, 128),
            publicKey="b" * rng.randint(0, 256),
        )
        assert loc.accuracy >= 0.0


@pytest.mark.parametrize(
    "bad_sos",
    [
        {},
        {"uuid": "", "senderId": "n1", "emergencyType": "FIRE", "severity": 5, "message": "x", "timestamp": 1, "status": "ACTIVE"},
        {"uuid": "u1", "senderId": "n1", "emergencyType": "FIRE", "severity": 99, "message": "x", "timestamp": 1, "status": "ACTIVE"},
        {"uuid": "u1", "senderId": "n1", "emergencyType": "FIRE", "severity": 5, "latitude": float("nan"), "longitude": 10.0, "message": "x", "timestamp": 1, "status": "ACTIVE"},
        {"uuid": "u1", "senderId": "n1", "emergencyType": "FIRE", "severity": 5, "latitude": float("inf"), "longitude": 10.0, "message": "x", "timestamp": 1, "status": "ACTIVE"},
        {"uuid": "u1", "senderId": "n1", "emergencyType": "FIRE", "severity": 5, "latitude": 91.5, "longitude": 10.0, "message": "x", "timestamp": 1, "status": "ACTIVE"},
        {"uuid": "u1", "senderId": "n1", "emergencyType": "FIRE", "severity": 5, "message": "x" * 5000, "timestamp": 1, "status": "ACTIVE"},
        {"uuid": "u1", "senderId": "n1", "emergencyType": "FIRE", "severity": 5, "message": "x", "timestamp": 1, "status": "ACTIVE", "hopCount": 999},
    ],
)
def test_sync_sos_model_rejects_malformed_and_out_of_bounds_corpus(bad_sos):
    with pytest.raises(ValidationError):
        SosPacket(**bad_sos)


@pytest.mark.parametrize(
    "bad_loc",
    [
        {"eventId": "e1", "peerId": "p1", "latitude": 10.0, "longitude": 10.0, "accuracy": float("nan"), "timestamp": 1},
        {"eventId": "e1", "peerId": "p1", "latitude": 10.0, "longitude": 10.0, "accuracy": -5.0, "timestamp": 1},
        {"eventId": "e1", "peerId": "p1", "latitude": 10.0, "longitude": 10.0, "signature": "s" * 3000, "timestamp": 1},
        {"eventId": "e1", "peerId": "p1", "latitude": 10.0, "longitude": 10.0, "publicKey": "k" * 5000, "timestamp": 1},
    ],
)
def test_sync_location_model_rejects_nan_negative_accuracy_and_oversized_crypto_fields(bad_loc):
    with pytest.raises(ValidationError):
        LocationEventIn(**bad_loc)


def test_sync_endpoints_handle_fuzzed_malformed_json_without_500():
    rng = random.Random(FUZZ_SEED + 7)
    client = TestClient(app)
    corpus = [
        b"",
        b"null",
        b"{}",
        b"\"string\"",
        b"[null]",
        b"[123, true, []]",
        b"\x00\xff\xfe\x80",
        b'[{"uuid":"x","latitude":NaN}]',
        b'[{"uuid":"x","severity":"high"}]',
        b"[" + b"[" * 150 + b"]" * 150 + b"]",
    ]
    for _ in range(min(FUZZ_ITERATIONS, 150)):
        length = rng.randint(1, 256)
        corpus.append(bytes(rng.randint(0, 255) for _ in range(length)))

    for raw in corpus:
        for path in ("/api/v1/sync/sos", "/api/v1/sync/nodes", "/api/v1/sync/location"):
            resp = client.post(
                path,
                content=raw,
                headers={**GW_HEADERS, "Content-Type": "application/json"},
            )
            assert resp.status_code in (400, 422), f"Expected 400/422 for malformed payload on {path}, got {resp.status_code}"


def test_sync_endpoint_rejects_oversized_batch_and_body_with_bounded_memory_and_time():
    client = TestClient(app)

    # 1. Oversized HTTP body exceeding MAX_REQUEST_BODY_BYTES is rejected immediately (413) with bounded memory
    oversized_body = b"[" + (b"{}," * 1_500_000) + b"{}]"  # ~4.5 MB
    assert len(oversized_body) > MAX_REQUEST_BODY_BYTES

    tracemalloc.start()
    try:
        t0 = time.perf_counter()
        resp_413 = client.post(
            "/api/v1/sync/sos",
            content=oversized_body,
            headers={**GW_HEADERS, "Content-Type": "application/json"},
        )
        elapsed_ms = (time.perf_counter() - t0) * 1000.0
        _current, peak_bytes = tracemalloc.get_traced_memory()
    finally:
        tracemalloc.stop()

    assert resp_413.status_code == 413
    assert elapsed_ms < 2000.0, f"Oversized body rejection took too long: {elapsed_ms:.1f}ms"
    assert peak_bytes < 25 * 1024 * 1024, f"Peak memory during oversized rejection unexpectedly high: {peak_bytes}"

    # 2. Valid small schema items exceeding max batch size (501 > 500) must fail cleanly with 400
    over_batch = [
        {
            "uuid": f"over-batch-{i}",
            "senderId": "fuzz-gw",
            "senderName": "Fuzz",
            "emergencyType": "OTHER",
            "severity": 3,
            "message": "m",
            "timestamp": 1750000000,
            "status": "ACTIVE",
        }
        for i in range(501)
    ]
    t1 = time.perf_counter()
    resp_400 = client.post("/api/v1/sync/sos", json=over_batch, headers=GW_HEADERS)
    batch_ms = (time.perf_counter() - t1) * 1000.0
    assert resp_400.status_code == 400
    assert batch_ms < 3000.0
