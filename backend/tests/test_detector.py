"""Standalone inference tests for EcoLens YOLO model loader and detector."""

import time
from pathlib import Path

import numpy as np
from PIL import Image
import pytest

from ml.detector import detect_objects
from ml.model_loader import load_model

FIXTURES_DIR = Path(__file__).resolve().parent / "fixtures"
EXPECTED_FIXTURES = {
    "bottle.jpg": "bottle",
    "cup.jpg": "cup",
    "book.jpg": "book",
}


def test_load_model_caches_instance():
    """load_model() should return the cached YOLO instance across calls."""
    first = load_model()
    second = load_model()
    assert first is second


@pytest.mark.parametrize("filename,expected_label", EXPECTED_FIXTURES.items())
def test_detect_objects_on_fixture_image(filename: str, expected_label: str):
    """Run detect_objects on each fixture image and verify detection shape & label."""
    image_path = FIXTURES_DIR / filename
    assert image_path.is_file(), f"Missing fixture image: {image_path}"

    start = time.perf_counter()
    detections = detect_objects(image_path, confidence_threshold=0.4)
    elapsed_ms = (time.perf_counter() - start) * 1000.0

    print(f"\n[{filename}] inference={elapsed_ms:.1f}ms detections={detections}")

    assert len(detections) >= 1, f"Expected at least 1 detection for {filename}"
    for det in detections:
        assert isinstance(det["label"], str)
        assert isinstance(det["confidence"], float)
        assert det["confidence"] >= 0.4
        assert isinstance(det["bbox"], list) and len(det["bbox"]) == 4
        x1, y1, x2, y2 = det["bbox"]
        assert x2 > x1 and y2 > y1

    labels = [det["label"] for det in detections]
    assert expected_label in labels, f"Expected '{expected_label}' in {labels}"


def test_detect_objects_accepts_pil_and_numpy():
    """detect_objects should accept PIL Images and numpy arrays in addition to paths."""
    image_path = FIXTURES_DIR / "bottle.jpg"
    pil_image = Image.open(image_path).convert("RGB")
    np_image = np.array(pil_image)

    pil_detections = detect_objects(pil_image, confidence_threshold=0.4)
    np_detections = detect_objects(np_image, confidence_threshold=0.4)

    assert len(pil_detections) >= 1
    assert len(np_detections) >= 1
    assert pil_detections[0]["label"] == "bottle"
    assert np_detections[0]["label"] == "bottle"


def test_detect_objects_validation():
    """detect_objects should validate file paths and confidence thresholds."""
    with pytest.raises(FileNotFoundError):
        detect_objects(FIXTURES_DIR / "does_not_exist.jpg")

    with pytest.raises(ValueError):
        detect_objects(FIXTURES_DIR / "bottle.jpg", confidence_threshold=1.5)
