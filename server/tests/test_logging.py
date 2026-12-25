import logging

from conftest import register, sha256, upload


def test_structured_logging_for_upload_dedup_and_command(client, caplog):
    caplog.set_level(logging.INFO, logger="home_syncer")
    device_id = register(client, name="Pixel 8")
    data = b"hello structured logs"
    created = upload(client, device_id, "/DCIM/holiday.jpg", data)

    messages = [record.getMessage() for record in caplog.records]
    assert all("\n" not in message for message in messages)

    upload_lines = [m for m in messages if "event=upload_complete " in m]
    assert len(upload_lines) == 1
    line = upload_lines[0]
    assert f"device_id={device_id}" in line
    assert f"file_id={created['id']}" in line
    assert f'hash="{sha256(data)}"' in line
    assert f"size={len(data)}" in line
    assert "new_row=True" in line

    check = client.post(
        "/files/check", json={"device_id": device_id, "hash": sha256(data)}
    )
    assert check.json() == {"known": True}
    dedup = [
        m
        for m in (record.getMessage() for record in caplog.records)
        if "event=dedup_hit " in m
    ]
    assert len(dedup) == 1
    assert f"device_id={device_id}" in dedup[0]
    assert f'hash="{sha256(data)}"' in dedup[0]

    command = client.post(
        f"/devices/{device_id}/commands", json={"type": "rescan"}
    ).json()
    client.post(f"/devices/{device_id}/commands/{command['id']}/ack")
    ack_lines = [
        record.getMessage()
        for record in caplog.records
        if "event=command_acked " in record.getMessage()
    ]
    assert len(ack_lines) == 1
    assert f"command_id={command['id']}" in ack_lines[0]
    assert f"device_id={device_id}" in ack_lines[0]
    assert 'type="rescan"' in ack_lines[0]
