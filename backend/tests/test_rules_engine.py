"""Unit tests for condition resolution and the waste disposal rules engine."""

from decision.condition import resolve_condition
from decision.rules_engine import (
    get_available_conditions,
    get_recommendation,
    is_ignored_label,
    load_rules,
)


def test_load_rules_caches_database():
    """load_rules() should cache the parsed JSON rules across calls."""
    first = load_rules()
    second = load_rules()
    assert first is second
    assert {"bottle", "cup", "book", "battery", "banana_peel"}.issubset(first.keys())


def test_known_object_explicit_condition():
    """Known objects with valid explicit conditions return matching rules and bin_type."""
    assert resolve_condition("bottle", "empty") == "empty"
    rec = get_recommendation("bottle", "empty", "bengaluru")
    assert rec["category"] == "dry_waste"
    assert rec["action"] == "recycle"
    assert rec["bin_type"] == "blue_dry"
    assert rec["warning"] is None

    contaminated_rec = get_recommendation("bottle", "contaminated", "bengaluru")
    assert contaminated_rec["category"] == "general_waste"
    assert contaminated_rec["bin_type"] == "grey_general"

    assert resolve_condition("battery", "damaged") == "damaged"
    battery_rec = get_recommendation("battery", "damaged", "bengaluru")
    assert battery_rec["category"] == "hazardous_waste"
    assert battery_rec["action"] == "hazardous_drop_off"
    assert battery_rec["bin_type"] == "red_hazardous"
    assert battery_rec["warning"] is not None

    banana_rec = get_recommendation("banana_peel", "fresh", "bengaluru")
    assert banana_rec["bin_type"] == "green_wet"


def test_available_conditions_multi_vs_single_default():
    """get_available_conditions returns UI chips for branching objects and [] otherwise."""
    assert get_available_conditions("bottle") == ["empty", "contaminated"]
    assert get_available_conditions("battery") == ["intact", "damaged"]
    assert get_available_conditions("book") == []
    assert get_available_conditions("unknown_widget") == []
    assert get_available_conditions(" Bottle ") == ["empty", "contaminated"]


def test_ignore_labels():
    """Background COCO labels should be flagged by is_ignored_label."""
    assert is_ignored_label("dining table") is True
    assert is_ignored_label("Potted Plant") is True
    assert is_ignored_label("person") is True
    assert is_ignored_label("bottle") is False
    assert is_ignored_label("") is False


def test_known_object_no_condition_uses_default():
    """Missing or blank condition falls back to the object's default_condition."""
    assert resolve_condition("bottle", None) == "unknown"
    assert resolve_condition("bottle", "   ") == "unknown"
    rec = get_recommendation("bottle", None, "bengaluru")
    assert rec["category"] == "dry_waste"
    assert rec["action"] == "recycle"

    assert resolve_condition("book", None) == "default"
    book_rec = get_recommendation("book", None, "bengaluru")
    assert book_rec["category"] == "dry_waste"
    assert book_rec["action"] == "donate_or_recycle"


def test_known_object_unrecognized_condition_falls_back_to_default():
    """An invalid condition for a known object falls back to default_condition."""
    assert resolve_condition("bottle", "melted") == "unknown"
    assert resolve_condition("book", "contaminated") == "default"

    rec = get_recommendation("bottle", "melted", "bengaluru")
    assert rec == get_recommendation("bottle", "unknown", "bengaluru")


def test_condition_and_label_whitespace_and_case_normalization():
    """Labels and conditions should match case-insensitively with whitespace stripped."""
    assert resolve_condition(" Bottle ", " EMPTY ") == "empty"
    rec = get_recommendation(" Bottle ", " EMPTY ", "mumbai")
    assert rec["category"] == "dry_waste"
    assert rec["action"] == "recycle"


def test_unknown_object_returns_none_and_fallback():
    """Unknown labels resolve to None condition and return manual_check fallback."""
    assert resolve_condition("dining table", "empty") is None
    assert resolve_condition("unknown_widget", None) is None
    assert resolve_condition("", "empty") is None

    rec = get_recommendation("dining table", "empty", "bengaluru")
    assert rec["category"] == "unknown"
    assert rec["action"] == "manual_check"
    assert rec["bin_type"] == "unknown"
    assert "not recognized" in rec["instruction"].lower()
    assert rec["warning"] is None
