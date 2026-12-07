"""Waste disposal rules engine for EcoLens."""

import json
from pathlib import Path
from threading import Lock
from typing import Dict, FrozenSet, List, Optional

DATA_DIR = Path(__file__).resolve().parent.parent / "data"
RULES_PATH = DATA_DIR / "waste_rules.json"
IGNORE_LABELS_PATH = DATA_DIR / "ignore_labels.json"

_RULES_CACHE: Optional[Dict[str, dict]] = None
_IGNORE_LABELS_CACHE: Optional[FrozenSet[str]] = None
_CACHE_LOCK = Lock()

_UNKNOWN_FALLBACK: Dict[str, Optional[str]] = {
    "category": "unknown",
    "action": "manual_check",
    "bin_type": "unknown",
    "instruction": "Object not recognized in local waste rules — please check manually.",
    "warning": None,
}


def load_rules() -> Dict[str, dict]:
    """Load and cache waste disposal rules from ``backend/data/waste_rules.json``."""
    global _RULES_CACHE
    with _CACHE_LOCK:
        if _RULES_CACHE is not None:
            return _RULES_CACHE

        with RULES_PATH.open("r", encoding="utf-8") as f:
            _RULES_CACHE = json.load(f)
        return _RULES_CACHE


def load_ignore_labels() -> FrozenSet[str]:
    """Load and cache non-waste background labels from ``backend/data/ignore_labels.json``."""
    global _IGNORE_LABELS_CACHE
    with _CACHE_LOCK:
        if _IGNORE_LABELS_CACHE is not None:
            return _IGNORE_LABELS_CACHE

        with IGNORE_LABELS_PATH.open("r", encoding="utf-8") as f:
            labels = json.load(f)
        _IGNORE_LABELS_CACHE = frozenset(
            str(item).strip().lower() for item in labels if str(item).strip()
        )
        return _IGNORE_LABELS_CACHE


def is_ignored_label(label: str) -> bool:
    """Return True if ``label`` is a non-waste background class that should be filtered out."""
    if not isinstance(label, str):
        return False
    normalized = label.strip().lower()
    if not normalized:
        return False
    return normalized in load_ignore_labels()


def get_available_conditions(label: str) -> List[str]:
    """Return the UI condition chips for ``label``, or ``[]`` if none/unknown."""
    if not isinstance(label, str):
        return []

    normalized_label = label.strip().lower()
    if not normalized_label:
        return []

    object_rule = load_rules().get(normalized_label)
    if not object_rule:
        return []

    return list(object_rule.get("available_conditions") or [])


def get_recommendation(
    label: str,
    condition: Optional[str],
    location: str = "bengaluru",
) -> Dict[str, Optional[str]]:
    """Look up a disposal recommendation for an object label and condition.

    Args:
        label: Detected object class label.
        condition: Condition string (or ``None`` to use the object's default).
        location: Municipal rule context (e.g. ``"bengaluru"``).

    Returns:
        Dictionary containing ``category``, ``action``, ``bin_type``,
        ``instruction``, and ``warning``.
    """
    # Single-location scope for now: `location` is accepted in the public API
    # and passed through unused; multi-location rule sets will branch here later.
    _ = location

    if not isinstance(label, str) or not label.strip():
        return dict(_UNKNOWN_FALLBACK)

    from decision.condition import resolve_condition

    rules = load_rules()
    normalized_label = label.strip().lower()
    object_rule = rules.get(normalized_label)
    if not object_rule:
        return dict(_UNKNOWN_FALLBACK)

    resolved_condition = resolve_condition(normalized_label, condition)
    if not resolved_condition:
        return dict(_UNKNOWN_FALLBACK)

    recommendation = object_rule.get("conditions", {}).get(resolved_condition)
    if not recommendation:
        return dict(_UNKNOWN_FALLBACK)

    return dict(recommendation)
