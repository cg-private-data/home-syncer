from conftest import register, upload


def test_library_page_renders_files_and_filters(client):
    device_id = register(client, "Anton's Pixel")
    photo = upload(
        client,
        device_id,
        "/DCIM/Camera/bridge_pics_2024.jpg",
        b"photo bytes",
        chunk_size=4,
    )
    upload(
        client,
        device_id,
        "/DCIM/Camera/family_dinner.mp4",
        b"video bytes",
        mime_type="video/mp4",
        chunk_size=4,
    )

    page = client.get("/")
    assert page.status_code == 200
    html = page.text
    assert "Home Syncer" in html
    assert "bridge_pics_2024.jpg" in html
    assert "Anton&#39;s Pixel" in html or "Anton's Pixel" in html
    assert "1 version" in html
    assert "Photo" in html and "Video" in html
    assert "2 files" in html
    assert f'href="/files/{photo["id"]}/download"' in html
    assert f'href="/files/{photo["id"]}/download?download=1"' in html
    assert f'data-preview="{photo["id"]}"' in html
    assert 'aria-haspopup="dialog"' in html
    assert 'id="hs-preview"' in html
    assert 'target="_blank"' not in html

    filtered = client.get(f"/?device_id={device_id}&q=bridge")
    assert "bridge_pics_2024.jpg" in filtered.text
    assert "family_dinner.mp4" not in filtered.text

    range_today = client.get("/?range=today")
    assert range_today.status_code == 200
    assert "bridge_pics_2024.jpg" in range_today.text

    empty = client.get("/?q=does-not-exist")
    assert "No matching files" in empty.text

    # HTML forms submit an empty device_id when "All devices" is selected.
    submitted = client.get("/?device_id=&q=bridge&sort=name&view=grid")
    assert submitted.status_code == 200
    assert "bridge_pics_2024.jpg" in submitted.text
    assert client.get("/?device_id=not-a-number").status_code == 422


def test_library_page_escapes_html(client):
    device_id = register(client, "<b>Phone</b>")
    upload(client, device_id, "/DCIM/<script>alert(1)</script>.jpg", b"x", chunk_size=4)
    html = client.get("/").text
    assert "<script>alert(1)</script>" not in html
    assert "&lt;script&gt;" in html
    assert "<b>Phone</b>" not in html


def test_library_page_sorts_files(client):
    device_id = register(client, "Sort phone")
    upload(client, device_id, "/DCIM/beta.jpg", b"12345", chunk_size=4)
    upload(client, device_id, "/DCIM/alpha.jpg", b"x" * 20, chunk_size=4)
    upload(client, device_id, "/DCIM/gamma.jpg", b"z", chunk_size=4)

    by_name = client.get("/?sort=name").text
    assert by_name.index("alpha.jpg") < by_name.index("beta.jpg") < by_name.index("gamma.jpg")

    largest = client.get("/?sort=largest").text
    assert largest.index("alpha.jpg") < largest.index("beta.jpg") < largest.index("gamma.jpg")

    smallest = client.get("/?sort=smallest").text
    assert smallest.index("gamma.jpg") < smallest.index("beta.jpg") < smallest.index("alpha.jpg")

    oldest = client.get("/?sort=oldest").text
    assert oldest.index("beta.jpg") < oldest.index("alpha.jpg") < oldest.index("gamma.jpg")

    newest = client.get("/?sort=newest").text
    assert newest.index("gamma.jpg") < newest.index("alpha.jpg") < newest.index("beta.jpg")


def test_library_page_view_toggle_and_delete_controls(client):
    device_id = register(client, "Phone")
    upload(client, device_id, "/DCIM/alpha.jpg", b"first", chunk_size=4)
    version = upload(client, device_id, "/DCIM/alpha.jpg", b"second-take", chunk_size=4)

    grid_html = client.get("/?sort=name").text
    assert 'class="media-grid"' in grid_html
    assert f'data-delete-file="{version["id"]}"' in grid_html
    assert 'data-name="alpha.jpg"' in grid_html
    assert 'data-versions="2"' in grid_html
    assert 'aria-label="Delete alpha.jpg and its versions"' in grid_html
    assert "sort=name&amp;view=list" in grid_html

    list_html = client.get("/?view=list&sort=name").text
    assert 'class="media-grid is-list"' in list_html
    assert 'href="/?sort=name"' in list_html
    assert 'aria-label="List view"' in list_html

    filtered = client.get("/?q=alpha&range=today&sort=largest&view=list").text
    assert "href=\"/?q=alpha&amp;range=today&amp;sort=largest&amp;view=list\"" in filtered

    fallback = client.get("/?view=bogus&sort=bogus").text
    assert 'class="media-grid"' in fallback
    assert 'class="media-grid is-list"' not in fallback


def test_versions_page_and_restore_delete_buttons(client):
    device_id = register(client, "Anton's Pixel")
    v1 = upload(
        client, device_id, "/DCIM/Camera/bridge_pics_2024.jpg", b"version-1", chunk_size=4
    )
    v2 = upload(
        client, device_id, "/DCIM/Camera/bridge_pics_2024.jpg", b"version-22", chunk_size=4
    )

    page = client.get(f"/files/{v1['id']}/versions", headers={"Accept": "text/html"})
    assert page.status_code == 200
    html = page.text
    assert "bridge_pics_2024.jpg" in html
    assert "Version History" in html
    assert "v2 &middot; current" in html
    assert "v1 &middot; original" in html
    assert f'data-restore="{v1["id"]}"' in html
    assert f'data-delete="{v1["id"]}"' in html
    assert f'data-delete="{v2["id"]}"' in html
    assert f'href="/files/{v1["id"]}/download?download=1"' in html
    assert f'href="/files/{v2["id"]}/download"' in html
    assert f'data-preview="{v1["id"]}"' in html
    assert f'data-preview="{v2["id"]}"' in html
    assert 'data-preview-name="bridge_pics_2024.jpg"' in html
    assert 'id="hs-preview-close"' in html
    assert 'target="_blank"' not in html

    assert client.get("/files/9999/versions", headers={"Accept": "text/html"}).status_code == 404

    index = client.get("/versions")
    assert index.status_code == 200
    assert "bridge_pics_2024.jpg" in index.text
    assert "2 versions" in index.text


def test_versions_index_empty(client):
    page = client.get("/versions")
    assert page.status_code == 200
    assert "No file has more than one version yet" in page.text


def test_devices_page_renders_controls(client):
    device_id = register(client, "Anton's Pixel")
    upload(client, device_id, "/DCIM/a.jpg", b"1234", chunk_size=4)
    client.post(f"/devices/{device_id}/checkin", json={"hidden_icon": True})
    client.patch(f"/devices/{device_id}/sync-rules", json={"video": False})

    page = client.get("/devices", headers={"Accept": "text/html"})
    assert page.status_code == 200
    html = page.text
    assert "Anton&#39;s Pixel" in html or "Anton's Pixel" in html
    assert "Icon hidden" in html
    assert "Unhide icon" in html
    assert "Forget device" in html
    assert "Sync now" in html
    assert "Rescan" in html
    assert "Pause" in html
    assert 'data-rule="video"' in html
    assert "1 paired device" in html

    client.post(f"/devices/{device_id}/commands", json={"type": "pause"})
    paused_html = client.get("/devices", headers={"Accept": "text/html"}).text
    assert "Resume" in paused_html
    assert "Paused" in paused_html


def test_devices_page_empty(client):
    page = client.get("/devices", headers={"Accept": "text/html"})
    assert page.status_code == 200
    assert "No paired devices yet" in page.text


def test_devices_page_queues_actions_and_shows_safe_status(client):
    device_id = register(client, "Phone")
    video = upload(
        client,
        device_id,
        "/Movies/clip.mp4",
        b"video bytes",
        mime_type="video/mp4",
    )
    queued = client.post(
        f"/devices/{device_id}/actions",
        json={"type": "share_text", "payload": {"text": "private message body"}},
    ).json()
    client.post(
        f"/devices/{device_id}/actions/{queued['id']}/status",
        json={"status": "blocked", "detail": "notifications <script>disabled</script>"},
    )

    page = client.get("/devices", headers={"Accept": "text/html"})
    assert page.status_code == 200
    html = page.text
    assert "Open a website or video link" in html
    assert "Choose and launch an app" in html
    assert "Compose an SMS" in html
    assert "private message body" not in html
    assert f'<option value="{video["id"]}">' in html
    assert "clip.mp4" in html
    assert "notifications &lt;script&gt;disabled&lt;/script&gt;" in html
    assert "notifications <script>disabled</script>" not in html
    assert f'data-retry-action="{queued["id"]}"' in html

    retried = client.post(f"/devices/{device_id}/actions/{queued['id']}/retry")
    assert retried.status_code == 200
    retried_page = client.get("/devices", headers={"Accept": "text/html"}).text
    assert "notifications disabled" not in retried_page
    assert f'data-retry-action="{queued["id"]}"' not in retried_page


def test_download_serves_media_inline_and_as_attachment(client):
    device_id = register(client)
    photo = upload(
        client,
        device_id,
        "/DCIM/Camera/beach day.jpg",
        b"jpeg bytes",
        mime_type="image/jpeg",
    )

    inline = client.get(f"/files/{photo['id']}/download")
    assert inline.status_code == 200
    assert inline.content == b"jpeg bytes"
    assert inline.headers["content-type"].startswith("image/jpeg")
    assert inline.headers["content-disposition"].startswith("inline")
    assert "beach%20day.jpg" in inline.headers["content-disposition"]
    assert inline.headers["x-content-type-options"] == "nosniff"

    attachment = client.get(f"/files/{photo['id']}/download?download=1")
    assert attachment.status_code == 200
    assert attachment.content == b"jpeg bytes"
    assert attachment.headers["content-disposition"].startswith("attachment")


def test_download_forces_attachment_for_unsafe_types(client):
    device_id = register(client)
    html_file = upload(
        client,
        device_id,
        "/Download/page.html",
        b"<script>alert(1)</script>",
        mime_type="text/html",
    )
    html_resp = client.get(f"/files/{html_file['id']}/download")
    assert html_resp.status_code == 200
    assert html_resp.headers["content-disposition"].startswith("attachment")

    svg = upload(
        client,
        device_id,
        "/Download/pic.svg",
        b"<svg xmlns='http://www.w3.org/2000/svg'/>",
        mime_type="image/svg+xml",
    )
    svg_resp = client.get(f"/files/{svg['id']}/download")
    assert svg_resp.status_code == 200
    assert svg_resp.headers["content-disposition"].startswith("attachment")


def test_download_missing_file_or_blob_returns_404(client, app):
    assert client.get("/files/9999/download").status_code == 404

    device_id = register(client)
    photo = upload(client, device_id, "/DCIM/gone.jpg", b"x", mime_type="image/jpeg")
    blob_dir = app.state.data_dir / str(device_id)
    for blob in blob_dir.iterdir():
        blob.unlink()
    missing = client.get(f"/files/{photo['id']}/download")
    assert missing.status_code == 404
    assert "missing on disk" in missing.json()["detail"]


def test_static_css_served(client):
    response = client.get("/static/style.css")
    assert response.status_code == 200
    assert "--accent" in response.text
