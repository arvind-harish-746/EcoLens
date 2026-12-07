"""Integration tests for the /api/analyze Flask endpoint."""

from io import BytesIO
from pathlib import Path

from PIL import Image
import pytest

from app import app

FIXTURES_DIR = Path(__file__).resolve().parent / "fixtures"


@pytest.fixture()
def client():
    """Return a Flask test client with testing mode enabled."""
    app.config["TESTING"] = True
    with app.test_client() as test_client:
        yield test_client


def test_health_endpoint(client):
    """Existing /health endpoint should continue returning 200 ok."""
    response = client.get("/health")
    assert response.status_code == 200
    assert response.get_json() == {"status": "ok"}


def test_analyze_valid_image_defaults(client):
    """POST /api/analyze filters background labels and returns tightened contract."""
    bottle_path = FIXTURES_DIR / "bottle.jpg"
    with Image.open(bottle_path) as img:
        expected_width, expected_height = img.size

    with bottle_path.open("rb") as f:
        response = client.post(
            "/api/analyze",
            data={"image": (f, "bottle.jpg")},
            content_type="multipart/form-data",
        )

    assert response.status_code == 200
    payload = response.get_json()
    print(f"\n[/api/analyze bottle.jpg] status={response.status_code} payload={payload}")

    assert payload["success"] is True
    assert payload["location"] == "bengaluru"
    assert payload["image_size"] == {"width": expected_width, "height": expected_height}
    assert isinstance(payload["results"], list) and len(payload["results"]) == 1

    labels = [item["object"]["label"] for item in payload["results"]]
    assert "bottle" in labels
    assert "dining table" not in labels

    bottle_item = payload["results"][0]
    assert set(bottle_item.keys()) == {
        "object",
        "condition",
        "available_conditions",
        "recommendation",
    }
    obj = bottle_item["object"]
    assert set(obj.keys()) == {"label", "confidence", "bbox", "bbox_normalized"}

    x1, y1, x2, y2 = obj["bbox"]
    nx1, ny1, nx2, ny2 = obj["bbox_normalized"]
    for val in (nx1, ny1, nx2, ny2):
        assert isinstance(val, float)
        assert 0.0 <= val <= 1.0
    assert nx2 > nx1 and ny2 > ny1
    assert abs(nx1 - (x1 / expected_width)) <= 1e-3
    assert abs(ny1 - (y1 / expected_height)) <= 1e-3
    assert abs(nx2 - (x2 / expected_width)) <= 1e-3
    assert abs(ny2 - (y2 / expected_height)) <= 1e-3

    assert bottle_item["condition"] == "unknown"
    assert bottle_item["available_conditions"] == ["empty", "contaminated"]
    assert bottle_item["recommendation"]["category"] == "dry_waste"
    assert bottle_item["recommendation"]["action"] == "recycle"
    assert bottle_item["recommendation"]["bin_type"] == "blue_dry"


def test_analyze_with_condition_and_location(client):
    """POST /api/analyze applies provided condition (including bin_type) and echoes location."""
    bottle_path = FIXTURES_DIR / "bottle.jpg"
    with bottle_path.open("rb") as f:
        response = client.post(
            "/api/analyze",
            data={
                "image": (f, "bottle.jpg"),
                "condition": "contaminated",
                "location": "san_francisco",
            },
            content_type="multipart/form-data",
        )

    assert response.status_code == 200
    payload = response.get_json()
    assert payload["success"] is True
    assert payload["location"] == "san_francisco"

    bottle_items = [r for r in payload["results"] if r["object"]["label"] == "bottle"]
    assert len(bottle_items) == 1
    assert bottle_items[0]["condition"] == "contaminated"
    assert bottle_items[0]["available_conditions"] == ["empty", "contaminated"]
    assert bottle_items[0]["recommendation"]["category"] == "general_waste"
    assert bottle_items[0]["recommendation"]["action"] == "discard"
    assert bottle_items[0]["recommendation"]["bin_type"] == "grey_general"


def test_analyze_book_filters_potted_plant_and_empty_available_conditions(client):
    """Background potted plant detections are filtered and single-default book has []."""
    book_path = FIXTURES_DIR / "book.jpg"
    with book_path.open("rb") as f:
        response = client.post(
            "/api/analyze",
            data={"image": (f, "book.jpg")},
            content_type="multipart/form-data",
        )

    assert response.status_code == 200
    payload = response.get_json()
    labels = [item["object"]["label"] for item in payload["results"]]
    assert "potted plant" not in labels
    assert "book" in labels

    first_book = payload["results"][0]
    assert first_book["condition"] == "default"
    assert first_book["available_conditions"] == []
    assert first_book["recommendation"]["bin_type"] == "blue_dry"


def test_analyze_zero_detections_returns_200(client):
    """A valid image with no recognizable objects returns 200 and empty results."""
    blank_img = Image.new("RGB", (256, 256), color=(240, 240, 240))
    buf = BytesIO()
    blank_img.save(buf, format="JPEG")
    buf.seek(0)

    response = client.post(
        "/api/analyze",
        data={"image": (buf, "blank.jpg")},
        content_type="multipart/form-data",
    )

    assert response.status_code == 200
    payload = response.get_json()
    assert payload == {
        "success": True,
        "location": "bengaluru",
        "image_size": {"width": 256, "height": 256},
        "results": [],
    }


def test_analyze_missing_image_returns_400(client):
    """Missing 'image' field returns 400 with error JSON."""
    response = client.post(
        "/api/analyze",
        data={"condition": "empty"},
        content_type="multipart/form-data",
    )

    assert response.status_code == 400
    payload = response.get_json()
    assert payload["success"] is False
    assert "image" in payload["error"].lower()


def test_analyze_empty_file_returns_400(client):
    """An empty uploaded file returns 400 with error JSON."""
    response = client.post(
        "/api/analyze",
        data={"image": (BytesIO(b""), "empty.jpg")},
        content_type="multipart/form-data",
    )

    assert response.status_code == 400
    payload = response.get_json()
    assert payload["success"] is False
    assert "empty" in payload["error"].lower()


def test_analyze_corrupt_image_returns_400(client):
    """Corrupt/unreadable image bytes return 400 instead of 500."""
    for bad_bytes in (b"not-a-real-jpeg-file", b"\xff\xd8\xff\xe0\x00\x10JFIF"):
        response = client.post(
            "/api/analyze",
            data={"image": (BytesIO(bad_bytes), "corrupt.jpg")},
            content_type="multipart/form-data",
        )

        assert response.status_code == 400
        payload = response.get_json()
        assert payload["success"] is False
        assert "error" in payload
