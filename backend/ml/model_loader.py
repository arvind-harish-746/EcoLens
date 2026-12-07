"""Model loading and caching utilities for EcoLens ML inference."""

from pathlib import Path
from threading import Lock
from typing import Dict

from ultralytics import YOLO

DEFAULT_MODEL_NAME = "yolov8n.pt"
MODELS_DIR = Path(__file__).resolve().parent.parent / "models"

_MODEL_CACHE: Dict[str, YOLO] = {}
_CACHE_LOCK = Lock()


def load_model(model_name: str = DEFAULT_MODEL_NAME) -> YOLO:
    """Load and cache a pretrained YOLO model.

    If a bare model filename is provided (e.g. ``yolov8n.pt``), it is stored
    under ``backend/models/`` and auto-downloaded by Ultralytics if absent.
    """
    with _CACHE_LOCK:
        if model_name in _MODEL_CACHE:
            return _MODEL_CACHE[model_name]

        candidate = Path(model_name)
        if not candidate.is_absolute() and candidate.parent == Path("."):
            MODELS_DIR.mkdir(parents=True, exist_ok=True)
            model_path = str(MODELS_DIR / candidate.name)
        else:
            model_path = str(candidate)

        model = YOLO(model_path)
        _MODEL_CACHE[model_name] = model
        return model
