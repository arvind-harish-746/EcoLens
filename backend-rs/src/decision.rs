//! Waste disposal rules engine and condition resolution for EcoLens.

use std::collections::{HashMap, HashSet};
use std::path::Path;

use serde_json::json;

const DEFAULT_RULES_JSON: &str = include_str!("../data/waste_rules.json");
const DEFAULT_IGNORE_LABELS_JSON: &str = include_str!("../data/ignore_labels.json");

#[derive(Debug, Clone)]
struct ObjectRule {
    default_condition: Option<String>,
    available_conditions: Vec<String>,
    conditions: HashMap<String, serde_json::Value>,
}

/// In-memory waste disposal rules and ignored background labels.
#[derive(Debug, Clone)]
pub struct RulesEngine {
    rules: HashMap<String, ObjectRule>,
    ignore_labels: HashSet<String>,
}

impl RulesEngine {
    /// Load rules and ignore labels from `data_dir` if present, otherwise use embedded defaults.
    pub fn load(data_dir: Option<&Path>) -> Result<Self, String> {
        let rules_raw = load_text_or_default(data_dir, "waste_rules.json", DEFAULT_RULES_JSON)?;
        let ignore_raw =
            load_text_or_default(data_dir, "ignore_labels.json", DEFAULT_IGNORE_LABELS_JSON)?;

        let rules = parse_rules(&rules_raw)?;
        let ignore_labels = parse_ignore_labels(&ignore_raw)?;
        Ok(Self {
            rules,
            ignore_labels,
        })
    }

    /// Return `true` if `label` is a non-waste background class to filter out.
    pub fn is_ignored_label(&self, label: &str) -> bool {
        let normalized = label.trim().to_lowercase();
        !normalized.is_empty() && self.ignore_labels.contains(&normalized)
    }

    /// Return UI condition chips for `label`, or `[]` if none/unknown.
    pub fn get_available_conditions(&self, label: &str) -> Vec<String> {
        let normalized_label = label.trim().to_lowercase();
        if normalized_label.is_empty() {
            return Vec::new();
        }
        self.rules
            .get(&normalized_label)
            .map(|rule| rule.available_conditions.clone())
            .unwrap_or_default()
    }

    /// Resolve effective condition for `label`, falling back to `default_condition`.
    pub fn resolve_condition(
        &self,
        label: &str,
        provided_condition: Option<&str>,
    ) -> Option<String> {
        let normalized_label = label.trim().to_lowercase();
        if normalized_label.is_empty() {
            return None;
        }

        let object_rule = self.rules.get(&normalized_label)?;

        if let Some(cond) = provided_condition {
            let normalized_cond = cond.trim().to_lowercase();
            if !normalized_cond.is_empty() && object_rule.conditions.contains_key(&normalized_cond)
            {
                return Some(normalized_cond);
            }
        }

        if let Some(default_cond) = object_rule.default_condition.as_ref()
            && object_rule.conditions.contains_key(default_cond)
        {
            return Some(default_cond.clone());
        }

        None
    }

    /// Look up disposal recommendation for `label` and `condition` in `location`.
    pub fn get_recommendation(
        &self,
        label: &str,
        condition: Option<&str>,
        location: &str,
    ) -> serde_json::Value {
        // Single-location scope for now; multi-location rule sets will branch here later.
        let _ = location;

        let normalized_label = label.trim().to_lowercase();
        if normalized_label.is_empty() {
            return unknown_fallback();
        }

        let Some(object_rule) = self.rules.get(&normalized_label) else {
            return unknown_fallback();
        };

        let Some(resolved_condition) = self.resolve_condition(&normalized_label, condition) else {
            return unknown_fallback();
        };

        object_rule
            .conditions
            .get(&resolved_condition)
            .cloned()
            .unwrap_or_else(unknown_fallback)
    }
}

fn load_text_or_default(
    data_dir: Option<&Path>,
    filename: &str,
    fallback: &str,
) -> Result<String, String> {
    if let Some(dir) = data_dir {
        let path = dir.join(filename);
        if path.is_file() {
            return std::fs::read_to_string(&path)
                .map_err(|err| format!("failed to read {}: {err}", path.display()));
        }
    }
    Ok(fallback.to_string())
}

fn parse_rules(raw: &str) -> Result<HashMap<String, ObjectRule>, String> {
    let root = serde_json::from_str::<serde_json::Value>(raw)
        .map_err(|err| format!("failed to parse waste_rules.json: {err}"))?;
    let obj = root
        .as_object()
        .ok_or_else(|| "waste_rules.json root must be a JSON object".to_string())?;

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
}

fn parse_ignore_labels(raw: &str) -> Result<HashSet<String>, String> {
    let items = serde_json::from_str::<Vec<serde_json::Value>>(raw)
        .map_err(|err| format!("failed to parse ignore_labels.json: {err}"))?;
    let set = items
        .into_iter()
        .filter_map(|item| {
            let text = match item {
                serde_json::Value::String(s) => s,
                other => other.to_string(),
            };
            let normalized = text.trim().to_lowercase();
            if normalized.is_empty() {
                None
            } else {
                Some(normalized)
            }
        })
        .collect();
    Ok(set)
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_rules_engine_parity() {
        let engine = RulesEngine::load(None).expect("embedded rules should parse");
        assert!(engine.is_ignored_label("Dining Table"));
        assert!(engine.is_ignored_label("Potted Plant"));
        assert!(!engine.is_ignored_label("bottle"));

        assert_eq!(
            engine.resolve_condition(" Bottle ", Some(" EMPTY ")),
            Some("empty".to_string())
        );
        assert_eq!(
            engine.resolve_condition("bottle", None),
            Some("unknown".to_string())
        );
        assert_eq!(
            engine.resolve_condition("bottle", Some("melted")),
            Some("unknown".to_string())
        );
        assert_eq!(
            engine.resolve_condition("book", None),
            Some("default".to_string())
        );
        assert_eq!(
            engine.resolve_condition("dining table", Some("empty")),
            None
        );

        assert_eq!(
            engine.get_available_conditions("bottle"),
            vec!["empty".to_string(), "contaminated".to_string()]
        );
        assert!(engine.get_available_conditions("book").is_empty());

        let rec = engine.get_recommendation("battery", Some("damaged"), "bengaluru");
        assert_eq!(rec["category"], "hazardous_waste");
        assert_eq!(rec["bin_type"], "red_hazardous");

        let fallback = engine.get_recommendation("unknown_widget", None, "bengaluru");
        assert_eq!(fallback["action"], "manual_check");

        let scissors = engine.get_recommendation("scissors", Some("broken"), "bengaluru");
        assert_eq!(scissors["bin_type"], "blue_dry");

        let laptop = engine.get_recommendation("laptop", Some("broken"), "bengaluru");
        assert_eq!(laptop["bin_type"], "red_hazardous");

        let pen = engine.get_recommendation("pen", Some("empty"), "bengaluru");
        assert_eq!(pen["bin_type"], "grey_general");

        assert!(engine.is_ignored_label("traffic light"));
    }
}
