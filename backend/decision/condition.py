"""Condition resolution helpers for EcoLens waste disposal decisions."""

from typing import Optional

from decision.rules_engine import load_rules


def resolve_condition(label: str, provided_condition: Optional[str]) -> Optional[str]:
    """Resolve the effective condition for a detected object label.

    Args:
        label: Detected object class label.
        provided_condition: Optional condition supplied by the client.

    Returns:
        The normalized valid condition string for the object, the object's
        ``default_condition`` if none or an unrecognized condition was given,
        or ``None`` if ``label`` has no entry in the rules database.
    """
    if not isinstance(label, str):
        return None

    normalized_label = label.strip().lower()
    if not normalized_label:
        return None

    rules = load_rules()
    object_rule = rules.get(normalized_label)
    if not object_rule:
        return None

    conditions = object_rule.get("conditions", {})
    if isinstance(provided_condition, str):
        normalized_condition = provided_condition.strip().lower()
        if normalized_condition and normalized_condition in conditions:
            return normalized_condition

    default_condition = object_rule.get("default_condition")
    if isinstance(default_condition, str) and default_condition in conditions:
        return default_condition

    return None
