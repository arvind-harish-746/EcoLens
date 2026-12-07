"""Analyze route blueprint for EcoLens image detection API."""

from io import BytesIO
from typing import Optional

from flask import Blueprint, jsonify, request
from PIL import Image, ImageOps, UnidentifiedImageError

from decision.condition import resolve_condition
from decision.rules_engine import (
    get_available_conditions,
    get_recommendation,
    is_ignored_label,
)
from ml.detector import detect_objects

analyze_bp = Blueprint("analyze", __name__)

DEFAULT_LOCATION = "bengaluru"


def _error_response(message: str, status_code: int = 400):
    """Build a consistent JSON error response."""
    return jsonify({"success": False, "error": message}), status_code


def _normalize_optional_field(raw_value: Optional[str]) -> Optional[str]:
    """Strip whitespace from a form field and convert blank values to None."""
    if raw_value is None:
        return None
    cleaned = raw_value.strip()
    return cleaned if cleaned else None


def _decode_uploaded_image() -> Image.Image:
    """Validate and decode the uploaded multipart ``image`` file into RGB."""
    if "image" not in request.files:
        raise ValueError("Missing required 'image' file in multipart form data.")

    image_file = request.files["image"]
    if not image_file or not image_file.filename:
        raise ValueError("No image file selected for upload.")

    raw_bytes = image_file.read()
    if not raw_bytes:
        raise ValueError("Uploaded image file is empty.")

    try:
        with Image.open(BytesIO(raw_bytes)) as img:
            img.load()
            return ImageOps.exif_transpose(img).convert("RGB")
    except (UnidentifiedImageError, ModuleNotFoundError, OSError, ValueError) as exc:
        raise ValueError("Uploaded file is not a valid or readable image.") from exc


def _normalize_bbox(bbox: list[float], width: int, height: int) -> list[float]:
    """Scale pixel [x1, y1, x2, y2] coordinates into clamped [0.0, 1.0] range."""
    x1, y1, x2, y2 = bbox
    return [
        round(min(max(x1 / width, 0.0), 1.0), 4),
        round(min(max(y1 / height, 0.0), 1.0), 4),
        round(min(max(x2 / width, 0.0), 1.0), 4),
        round(min(max(y2 / height, 0.0), 1.0), 4),
    ]


@analyze_bp.route("/api/analyze", methods=["POST"])
def analyze():
    """Run object detection on an uploaded image and return waste recommendations."""
    try:
        image = _decode_uploaded_image()
    except ValueError as exc:
        return _error_response(str(exc), status_code=400)

    width, height = image.size
    provided_condition = _normalize_optional_field(request.form.get("condition"))
    location = _normalize_optional_field(request.form.get("location")) or DEFAULT_LOCATION

    try:
        detections = detect_objects(image)
    except (UnidentifiedImageError, OSError, ValueError, TypeError) as exc:
        return _error_response(f"Image could not be processed: {exc}", status_code=400)
    except Exception:
        return _error_response("Internal error during object detection.", status_code=500)

    results = []
    for det in detections:
        if is_ignored_label(det["label"]):
            continue
        resolved_condition = resolve_condition(det["label"], provided_condition)
        recommendation = get_recommendation(det["label"], resolved_condition, location)
        object_payload = {
            **det,
            "bbox_normalized": _normalize_bbox(det["bbox"], width, height),
        }
        results.append(
            {
                "object": object_payload,
                "condition": resolved_condition,
                "available_conditions": get_available_conditions(det["label"]),
                "recommendation": recommendation,
            }
        )

    return jsonify(
        {
            "success": True,
            "location": location,
            "image_size": {"width": width, "height": height},
            "results": results,
        }
    ), 200
