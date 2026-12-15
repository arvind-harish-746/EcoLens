//! HTTP routes for EcoLens Rust backend (`GET /health`, `POST /api/analyze`).

use std::io::Cursor;
use std::sync::Arc;

use axum::extract::{Multipart, State};
use axum::http::StatusCode;
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use image::{DynamicImage, ImageDecoder, ImageReader};
use serde::Serialize;

use crate::decision::RulesEngine;
use crate::detector::{Detection, YoloDetector};

const DEFAULT_LOCATION: &str = "bengaluru";
const DEFAULT_CONFIDENCE_THRESHOLD: f32 = 0.4;

/// Shared server state holding the cached YOLO detector and waste rules engine.
#[derive(Clone)]
pub struct AppState {
    pub detector: Arc<YoloDetector>,
    pub rules: Arc<RulesEngine>,
}

#[derive(Serialize)]
struct ErrorResponse {
    success: bool,
    error: String,
}

#[derive(Serialize)]
struct ImageSize {
    width: u32,
    height: u32,
}

#[derive(Serialize)]
struct ObjectPayload {
    label: String,
    confidence: f64,
    bbox: [f64; 4],
    bbox_normalized: [f64; 4],
}

#[derive(Serialize)]
struct AnalyzeResultItem {
    object: ObjectPayload,
    condition: Option<String>,
    available_conditions: Vec<String>,
    recommendation: serde_json::Value,
}

#[derive(Serialize)]
struct AnalyzeResponse {
    success: bool,
    location: String,
    image_size: ImageSize,
    results: Vec<AnalyzeResultItem>,
}

/// Build the Axum router with `/health` and `/api/analyze`.
pub fn build_router(state: AppState) -> Router {
    Router::new()
        .route("/health", get(health))
        .route("/api/analyze", post(analyze))
        .with_state(state)
}

async fn health() -> impl IntoResponse {
    (StatusCode::OK, Json(serde_json::json!({ "status": "ok" })))
}

async fn analyze(State(state): State<AppState>, mut multipart: Multipart) -> Response {
    let mut image_field_present = false;
    let mut image_filename: Option<String> = None;
    let mut image_bytes: Option<Vec<u8>> = None;
    let mut provided_condition: Option<String> = None;
    let mut provided_location: Option<String> = None;

    while let Some(field) = match multipart.next_field().await {
        Ok(f) => f,
        Err(_) => {
            return error_response(
                StatusCode::BAD_REQUEST,
                "Invalid multipart form data payload.",
            );
        }
    } {
        let Some(name) = field.name().map(str::to_string) else {
            continue;
        };

        match name.as_str() {
            "image" => {
                image_field_present = true;
                image_filename = field.file_name().map(str::to_string);
                match field.bytes().await {
                    Ok(bytes) => image_bytes = Some(bytes.to_vec()),
                    Err(_) => {
                        return error_response(
                            StatusCode::BAD_REQUEST,
                            "Failed to read uploaded 'image' bytes.",
                        );
                    }
                }
            }
            "condition" => {
                if let Ok(text) = field.text().await {
                    provided_condition = normalize_optional_field(Some(&text));
                }
            }
            "location" => {
                if let Ok(text) = field.text().await {
                    provided_location = normalize_optional_field(Some(&text));
                }
            }
            _ => {}
        }
    }

    if !image_field_present {
        return error_response(
            StatusCode::BAD_REQUEST,
            "Missing required 'image' file in multipart form data.",
        );
    }

    if image_filename.as_deref().unwrap_or("").is_empty() {
        return error_response(
            StatusCode::BAD_REQUEST,
            "No image file selected for upload.",
        );
    }

    let raw_bytes = match image_bytes {
        Some(bytes) if !bytes.is_empty() => bytes,
        _ => {
            return error_response(StatusCode::BAD_REQUEST, "Uploaded image file is empty.");
        }
    };

    let image = match decode_uploaded_image(&raw_bytes) {
        Ok(img) => img,
        Err(msg) => return error_response(StatusCode::BAD_REQUEST, msg),
    };

    let width = image.width();
    let height = image.height();
    let location = provided_location.unwrap_or_else(|| DEFAULT_LOCATION.to_string());

    let detector = Arc::clone(&state.detector);
    let detections = match tokio::task::spawn_blocking(move || {
        detector.detect(&image, DEFAULT_CONFIDENCE_THRESHOLD)
    })
    .await
    {
        Ok(Ok(dets)) => dets,
        Ok(Err(err)) => {
            tracing::error!("Object detection failed: {err}");
            return error_response(
                StatusCode::INTERNAL_SERVER_ERROR,
                "Internal error during object detection.",
            );
        }
        Err(err) => {
            tracing::error!("Detection task panicked or cancelled: {err}");
            return error_response(
                StatusCode::INTERNAL_SERVER_ERROR,
                "Internal error during object detection.",
            );
        }
    };

    let results = build_results(
        &state.rules,
        detections,
        width,
        height,
        provided_condition.as_deref(),
        &location,
    );

    (
        StatusCode::OK,
        Json(AnalyzeResponse {
            success: true,
            location,
            image_size: ImageSize { width, height },
            results,
        }),
    )
        .into_response()
}

fn build_results(
    rules: &RulesEngine,
    detections: Vec<Detection>,
    width: u32,
    height: u32,
    provided_condition: Option<&str>,
    location: &str,
) -> Vec<AnalyzeResultItem> {
    let mut results = Vec::new();
    for det in detections {
        if rules.is_ignored_label(&det.label) {
            continue;
        }
        let resolved_condition = rules.resolve_condition(&det.label, provided_condition);
        let recommendation =
            rules.get_recommendation(&det.label, resolved_condition.as_deref(), location);
        let available_conditions = rules.get_available_conditions(&det.label);
        let bbox_normalized = normalize_bbox(&det.bbox, width, height);

        results.push(AnalyzeResultItem {
            object: ObjectPayload {
                label: det.label,
                confidence: det.confidence,
                bbox: det.bbox,
                bbox_normalized,
            },
            condition: resolved_condition,
            available_conditions,
            recommendation,
        });
    }
    results
}

fn decode_uploaded_image(raw_bytes: &[u8]) -> Result<DynamicImage, &'static str> {
    let reader = ImageReader::new(Cursor::new(raw_bytes))
        .with_guessed_format()
        .map_err(|_| "Uploaded file is not a valid or readable image.")?;

    let mut decoder = reader
        .into_decoder()
        .map_err(|_| "Uploaded file is not a valid or readable image.")?;
    let orientation = decoder.orientation().ok();

    let mut image = DynamicImage::from_decoder(decoder)
        .map_err(|_| "Uploaded file is not a valid or readable image.")?;

    if let Some(orient) = orientation {
        image.apply_orientation(orient);
    }

    Ok(DynamicImage::ImageRgb8(image.into_rgb8()))
}

fn normalize_optional_field(raw_value: Option<&str>) -> Option<String> {
    let cleaned = raw_value?.trim();
    if cleaned.is_empty() {
        None
    } else {
        Some(cleaned.to_string())
    }
}

fn normalize_bbox(bbox: &[f64; 4], width: u32, height: u32) -> [f64; 4] {
    let w = f64::from(width.max(1));
    let h = f64::from(height.max(1));
    [
        round4((bbox[0] / w).clamp(0.0, 1.0)),
        round4((bbox[1] / h).clamp(0.0, 1.0)),
        round4((bbox[2] / w).clamp(0.0, 1.0)),
        round4((bbox[3] / h).clamp(0.0, 1.0)),
    ]
}

fn round4(val: f64) -> f64 {
    (val * 10_000.0).round() / 10_000.0
}

fn error_response(status: StatusCode, message: impl Into<String>) -> Response {
    (
        status,
        Json(ErrorResponse {
            success: false,
            error: message.into(),
        }),
    )
        .into_response()
}
