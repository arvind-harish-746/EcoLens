"""Standalone YOLO object detection module for EcoLens."""

from pathlib import Path
from typing import Any, Dict, List, Union

import numpy as np
from PIL import Image

from ml.model_loader import load_model

ImageInput = Union[str, Path, np.ndarray, Image.Image]


def detect_objects(
    image_path_or_array: ImageInput,
    confidence_threshold: float = 0.4,
) -> List[Dict[str, Any]]:
    """Run YOLOv8 inference on an image path, PIL Image, or numpy array.

    Args:
        image_path_or_array: Path to an image file, a PIL Image, or a numpy array.
        confidence_threshold: Minimum confidence score in [0.0, 1.0].

    Returns:
        List of detection dictionaries, each containing:
            - label (str): Predicted class label.
            - confidence (float): Detection confidence score.
            - bbox (list[float]): Bounding box [x1, y1, x2, y2] in pixel coords.
    """
    if not 0.0 <= confidence_threshold <= 1.0:
        raise ValueError(
            f"confidence_threshold must be between 0.0 and 1.0, got {confidence_threshold}"
        )

    source: Any = image_path_or_array
    if isinstance(source, (str, Path)):
        image_path = Path(source)
        if not image_path.is_file():
            raise FileNotFoundError(f"Image file not found: {image_path}")
        source = str(image_path)
    elif not isinstance(source, (np.ndarray, Image.Image)):
        raise TypeError(
            "image_path_or_array must be a file path, PIL.Image.Image, or numpy.ndarray"
        )

    model = load_model()
    results = model.predict(source=source, conf=confidence_threshold, verbose=False)

    detections: List[Dict[str, Any]] = []
    if not results:
        return detections

    result = results[0]
    boxes = result.boxes
    if boxes is None or len(boxes) == 0:
        return detections

    names = result.names or model.names
    for box in boxes:
        class_id = int(box.cls[0].item())
        confidence = round(float(box.conf[0].item()), 4)
        x1, y1, x2, y2 = (round(float(v), 2) for v in box.xyxy[0].tolist())
        detections.append(
            {
                "label": str(names[class_id]),
                "confidence": confidence,
                "bbox": [x1, y1, x2, y2],
            }
        )

    detections.sort(key=lambda item: item["confidence"], reverse=True)
    return detections
