//! The Rust port of `decision/`.

#![forbid(unsafe_code)]

use std::collections::{HashMap, HashSet};
use std::sync::OnceLock;

use serde_json::json;

const RULES_JSON: &str = include_str!("../data/waste_rules.json");
const IGNORE_LABELS_JSON: &str = include_str!("../data/ignore_labels.json");

#[derive(Debug)]
struct ObjectRule {
    default_condition: Option<String>,
    available_conditions: Vec<String>,
    conditions: HashMap<String, serde_json::Value>,
}

static RULES_CACHE: OnceLock<Result<HashMap<String, ObjectRule>, String>> = OnceLock::new();
static IGNORE_LABELS_CACHE: OnceLock<Result<HashSet<String>, String>> = OnceLock::new();

fn rules() -> Result<&'static HashMap<String, ObjectRule>, String> {
    let cached = RULES_CACHE.get_or_init(|| {
        let root = serde_json::from_str::<serde_json::Value>(RULES_JSON)
            .map_err(|err| format!("ValueError: failed to parse waste_rules.json: {err}"))?;
        let Some(obj) = root.as_object() else {
            return Err("ValueError: waste_rules.json root must be an object".to_string());
        };

        let mut map = HashMap::with_capacity(obj.len());
        for (label, rule_val) in obj {
            let Some(rule_obj) = rule_val.as_object() else {
                continue;
            };
            let default_condition = rule_obj
                .get("default_condition")
                .and_then(|v| v.as_str())
                .map(str::to_string);
            let available_conditions = rule_obj
                .get("available_conditions")
                .and_then(|v| v.as_array())
                .map(|arr| {
                    arr.iter()
                        .filter_map(|v| v.as_str().map(str::to_string))
                        .collect()
                })
                .unwrap_or_default();
            let conditions = rule_obj
                .get("conditions")
                .and_then(|v| v.as_object())
                .map(|conds| conds.iter().map(|(k, v)| (k.clone(), v.clone())).collect())
                .unwrap_or_default();

            map.insert(
                label.clone(),
                ObjectRule {
                    default_condition,
                    available_conditions,
                    conditions,
                },
            );
        }
        Ok(map)
    });
    cached.as_ref().map_err(Clone::clone)
}

fn ignore_labels() -> Result<&'static HashSet<String>, String> {
    let cached = IGNORE_LABELS_CACHE.get_or_init(|| {
        let items = serde_json::from_str::<Vec<serde_json::Value>>(IGNORE_LABELS_JSON)
            .map_err(|err| format!("ValueError: failed to parse ignore_labels.json: {err}"))?;
        let set = items
            .into_iter()
            .filter_map(|item| match item {
                serde_json::Value::String(s) => {
                    let normalized = s.trim().to_lowercase();
                    if normalized.is_empty() {
                        None
                    } else {
                        Some(normalized)
                    }
                }
                other => {
                    let normalized = other.to_string().trim().to_lowercase();
                    if normalized.is_empty() {
                        None
                    } else {
                        Some(normalized)
                    }
                }
            })
            .collect();
        Ok(set)
    });
    cached.as_ref().map_err(Clone::clone)
}

fn unknown_fallback() -> serde_json::Value {
    json!({
        "category": "unknown",
        "action": "manual_check",
        "bin_type": "unknown",
        "instruction": "Object not recognized in local waste rules \u{2014} please check manually.",
        "warning": serde_json::Value::Null
    })
}

/// Port of `resolve_condition` (`decision/condition.py:8`).
pub fn resolve_condition(
    label: String,
    provided_condition: Option<String>,
) -> Result<Option<String>, String> {
    let normalized_label = label.trim().to_lowercase();
    if normalized_label.is_empty() {
        return Ok(None);
    }

    let rules_map = rules()?;
    let Some(object_rule) = rules_map.get(&normalized_label) else {
        return Ok(None);
    };

    if let Some(cond) = provided_condition {
        let normalized_condition = cond.trim().to_lowercase();
        if !normalized_condition.is_empty()
            && object_rule.conditions.contains_key(&normalized_condition)
        {
            return Ok(Some(normalized_condition));
        }
    }

    if let Some(default_cond) = object_rule.default_condition.as_ref()
        && object_rule.conditions.contains_key(default_cond)
    {
        return Ok(Some(default_cond.clone()));
    }

    Ok(None)
}

/// Port of `is_ignored_label` (`decision/rules_engine.py:52`).
pub fn is_ignored_label(label: String) -> Result<bool, String> {
    let normalized = label.trim().to_lowercase();
    if normalized.is_empty() {
        return Ok(false);
    }
    Ok(ignore_labels()?.contains(&normalized))
}

/// Port of `get_available_conditions` (`decision/rules_engine.py:62`).
pub fn get_available_conditions(label: String) -> Result<Vec<String>, String> {
    let normalized_label = label.trim().to_lowercase();
    if normalized_label.is_empty() {
        return Ok(Vec::new());
    }

    let Some(object_rule) = rules()?.get(&normalized_label) else {
        return Ok(Vec::new());
    };

    Ok(object_rule.available_conditions.clone())
}

/// Port of `get_recommendation` (`decision/rules_engine.py:78`).
///
/// `location` defaults to `"bengaluru"` in the source.
pub fn get_recommendation(
    label: String,
    condition: Option<String>,
    location: String,
) -> Result<serde_json::Value, String> {
    let _ = location;

    let normalized_label = label.trim().to_lowercase();
    if normalized_label.is_empty() {
        return Ok(unknown_fallback());
    }

    let rules_map = rules()?;
    let Some(object_rule) = rules_map.get(&normalized_label) else {
        return Ok(unknown_fallback());
    };

    let Some(resolved_condition) = resolve_condition(normalized_label, condition)? else {
        return Ok(unknown_fallback());
    };

    let Some(recommendation) = object_rule.conditions.get(&resolved_condition) else {
        return Ok(unknown_fallback());
    };

    Ok(recommendation.clone())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_rules_and_conditions() -> Result<(), String> {
        assert_eq!(
            resolve_condition(" Bottle ".to_string(), Some(" EMPTY ".to_string()))?,
            Some("empty".to_string())
        );
        assert_eq!(
            resolve_condition("bottle".to_string(), None)?,
            Some("unknown".to_string())
        );
        assert!(is_ignored_label("Dining Table".to_string())?);
        assert!(!is_ignored_label("bottle".to_string())?);
        assert_eq!(
            get_available_conditions("bottle".to_string())?,
            vec!["empty".to_string(), "contaminated".to_string()]
        );
        assert!(get_available_conditions("book".to_string())?.is_empty());
        let rec = get_recommendation(
            "battery".to_string(),
            Some("damaged".to_string()),
            "bengaluru".to_string(),
        )?;
        assert_eq!(rec["bin_type"], "red_hazardous");
        let unknown =
            get_recommendation("unknown_widget".to_string(), None, "bengaluru".to_string())?;
        assert_eq!(unknown["action"], "manual_check");
        Ok(())
    }
}
