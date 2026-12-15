//! Integration tests for the EcoLens Rust backend (`/health`, `/api/analyze`, YOLOv8 ONNX).

use std::io::Cursor;
use std::path::{Path, PathBuf};
use std::sync::{Arc, OnceLock};

use axum::Router;
use axum::body::Body;
use axum::http::{Request, StatusCode};
use http_body_util::BodyExt;
use image::{ImageFormat, Rgb, RgbImage};
use serde_json::Value;
use tower::ServiceExt;

use ecolens_server::decision::RulesEngine;
use ecolens_server::detector::YoloDetector;
use ecolens_server::routes::{AppState, build_router};

fn fixtures_dir() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("../backend/tests/fixtures")
        .to_path_buf()
}

fn shared_state() -> AppState {
    static STATE: OnceLock<AppState> = OnceLock::new();
    STATE
        .get_or_init(|| {
            let model_path = Path::new(env!("CARGO_MANIFEST_DIR")).join("models/yolov8n.onnx");
            let data_dir = Path::new(env!("CARGO_MANIFEST_DIR")).join("data");
            let detector = YoloDetector::load(&model_path).expect("load yolov8n.onnx");
            let rules = RulesEngine::load(Some(&data_dir)).expect("load rules");
            AppState {
                detector: Arc::new(detector),
                rules: Arc::new(rules),
            }
        })
        .clone()
}

fn test_app() -> Router {
    build_router(shared_state())
}

fn build_multipart_body(
    boundary: &str,
    fields: &[(&str, &str)],
    file: Option<(&str, &str, &[u8])>,
) -> Vec<u8> {
    let mut body = Vec::new();
    for (name, value) in fields {
        body.extend_from_slice(format!("--{boundary}\r\n").as_bytes());
        body.extend_from_slice(
            format!("Content-Disposition: form-data; name=\"{name}\"\r\n\r\n").as_bytes(),
        );
        body.extend_from_slice(value.as_bytes());
        body.extend_from_slice(b"\r\n");
    }
    if let Some((field_name, filename, bytes)) = file {
        body.extend_from_slice(format!("--{boundary}\r\n").as_bytes());
        body.extend_from_slice(
            format!(
                "Content-Disposition: form-data; name=\"{field_name}\"; filename=\"{filename}\"\r\n"
            )
            .as_bytes(),
        );
        body.extend_from_slice(b"Content-Type: application/octet-stream\r\n\r\n");
        body.extend_from_slice(bytes);
        body.extend_from_slice(b"\r\n");
    }
    body.extend_from_slice(format!("--{boundary}--\r\n").as_bytes());
    body
}

async fn send_multipart(
    fields: &[(&str, &str)],
    file: Option<(&str, &str, &[u8])>,
) -> (StatusCode, Value) {
    let boundary = "EcoLensTestBoundary12345";
    let body = build_multipart_body(boundary, fields, file);
    let req = Request::builder()
        .method("POST")
        .uri("/api/analyze")
        .header(
            "content-type",
            format!("multipart/form-data; boundary={boundary}"),
        )
        .body(Body::from(body))
        .expect("build request");

    let resp = test_app().oneshot(req).await.expect("execute request");
    let status = resp.status();
    let bytes = resp
        .into_body()
        .collect()
        .await
        .expect("collect body")
        .to_bytes();
    let json: Value = serde_json::from_slice(&bytes).expect("parse JSON response");
    (status, json)
}

#[tokio::test]
async fn test_health_endpoint() {
    let req = Request::builder()
        .method("GET")
        .uri("/health")
        .body(Body::empty())
        .expect("build request");
    let resp = test_app().oneshot(req).await.expect("execute request");
    assert_eq!(resp.status(), StatusCode::OK);
    let bytes = resp
        .into_body()
        .collect()
        .await
        .expect("collect body")
        .to_bytes();
    let json: Value = serde_json::from_slice(&bytes).expect("parse JSON");
    assert_eq!(json, serde_json::json!({"status": "ok"}));
}

#[tokio::test]
async fn test_analyze_valid_bottle_defaults() {
    let bottle_path = fixtures_dir().join("bottle.jpg");
    let raw = std::fs::read(&bottle_path).expect("read bottle.jpg");
    let img = image::open(&bottle_path).expect("open bottle.jpg");
    let (expected_w, expected_h) = (img.width(), img.height());

    let (status, payload) = send_multipart(&[], Some(("image", "bottle.jpg", &raw))).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(payload["success"], true);
    assert_eq!(payload["location"], "bengaluru");
    assert_eq!(
        payload["image_size"],
        serde_json::json!({"width": expected_w, "height": expected_h})
    );

    let results = payload["results"].as_array().expect("results array");
    assert_eq!(results.len(), 1, "unexpected detections: {results:?}");

    let item = &results[0];
    let obj = &item["object"];
    assert_eq!(obj["label"], "bottle");

    let bbox = obj["bbox"].as_array().expect("bbox array");
    let norm = obj["bbox_normalized"]
        .as_array()
        .expect("bbox_normalized array");
    assert_eq!(bbox.len(), 4);
    assert_eq!(norm.len(), 4);

    let x1 = bbox[0].as_f64().unwrap();
    let y1 = bbox[1].as_f64().unwrap();
    let x2 = bbox[2].as_f64().unwrap();
    let y2 = bbox[3].as_f64().unwrap();
    let nx1 = norm[0].as_f64().unwrap();
    let ny1 = norm[1].as_f64().unwrap();
    let nx2 = norm[2].as_f64().unwrap();
    let ny2 = norm[3].as_f64().unwrap();
    assert!(nx2 > nx1 && ny2 > ny1);
    for v in [nx1, ny1, nx2, ny2] {
        assert!((0.0..=1.0).contains(&v));
    }
    assert!((nx1 - (x1 / f64::from(expected_w))).abs() <= 1e-3);
    assert!((ny1 - (y1 / f64::from(expected_h))).abs() <= 1e-3);
    assert!((nx2 - (x2 / f64::from(expected_w))).abs() <= 1e-3);
    assert!((ny2 - (y2 / f64::from(expected_h))).abs() <= 1e-3);

    assert_eq!(item["condition"], "unknown");
    assert_eq!(
        item["available_conditions"],
        serde_json::json!(["empty", "contaminated"])
    );
    assert_eq!(item["recommendation"]["category"], "dry_waste");
    assert_eq!(item["recommendation"]["action"], "recycle");
    assert_eq!(item["recommendation"]["bin_type"], "blue_dry");
}

#[tokio::test]
async fn test_analyze_with_condition_and_location() {
    let raw = std::fs::read(fixtures_dir().join("bottle.jpg")).expect("read bottle.jpg");
    let (status, payload) = send_multipart(
        &[("condition", "contaminated"), ("location", "san_francisco")],
        Some(("image", "bottle.jpg", &raw)),
    )
    .await;

    assert_eq!(status, StatusCode::OK);
    assert_eq!(payload["success"], true);
    assert_eq!(payload["location"], "san_francisco");

    let results = payload["results"].as_array().expect("results array");
    assert_eq!(results.len(), 1);
    assert_eq!(results[0]["object"]["label"], "bottle");
    assert_eq!(results[0]["condition"], "contaminated");
    assert_eq!(results[0]["recommendation"]["category"], "general_waste");
    assert_eq!(results[0]["recommendation"]["action"], "discard");
    assert_eq!(results[0]["recommendation"]["bin_type"], "grey_general");
}

#[tokio::test]
async fn test_analyze_cup_and_book_fixtures() {
    for (filename, expected_label, expected_cond) in [
        ("cup.jpg", "cup", "unknown"),
        ("book.jpg", "book", "default"),
    ] {
        let raw = std::fs::read(fixtures_dir().join(filename)).expect("read fixture");
        let (status, payload) = send_multipart(&[], Some(("image", filename, &raw))).await;
        assert_eq!(status, StatusCode::OK);
        let results = payload["results"].as_array().expect("results array");
        let labels: Vec<&str> = results
            .iter()
            .filter_map(|r| r["object"]["label"].as_str())
            .collect();
        assert!(
            labels.contains(&expected_label),
            "expected {expected_label} in {labels:?} for {filename}"
        );
        assert!(!labels.contains(&"potted plant"));
        assert!(!labels.contains(&"dining table"));

        let matched = results
            .iter()
            .find(|r| r["object"]["label"] == expected_label)
            .expect("matched item");
        assert_eq!(matched["condition"], expected_cond);
        assert_eq!(matched["recommendation"]["bin_type"], "blue_dry");
    }
}

#[tokio::test]
async fn test_analyze_zero_detections_returns_200() {
    let blank = RgbImage::from_pixel(256, 256, Rgb([240, 240, 240]));
    let mut buf = Cursor::new(Vec::new());
    blank
        .write_to(&mut buf, ImageFormat::Jpeg)
        .expect("encode blank jpeg");

    let (status, payload) =
        send_multipart(&[], Some(("image", "blank.jpg", &buf.into_inner()))).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(
        payload,
        serde_json::json!({
            "success": true,
            "location": "bengaluru",
            "image_size": {"width": 256, "height": 256},
            "results": []
        })
    );
}

#[tokio::test]
async fn test_analyze_error_cases_return_400() {
    // Missing image field
    let (status, payload) = send_multipart(&[("condition", "empty")], None).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert_eq!(payload["success"], false);
    assert!(
        payload["error"]
            .as_str()
            .unwrap()
            .to_lowercase()
            .contains("image")
    );

    // Empty file
    let (status, payload) = send_multipart(&[], Some(("image", "empty.jpg", b""))).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert_eq!(payload["success"], false);
    assert!(
        payload["error"]
            .as_str()
            .unwrap()
            .to_lowercase()
            .contains("empty")
    );

    // Corrupt image bytes
    for bad in [
        b"not-a-real-jpeg-file".as_slice(),
        b"\xff\xd8\xff\xe0\x00\x10JFIF".as_slice(),
    ] {
        let (status, payload) = send_multipart(&[], Some(("image", "corrupt.jpg", bad))).await;
        assert_eq!(status, StatusCode::BAD_REQUEST);
        assert_eq!(payload["success"], false);
        assert!(payload.get("error").is_some());
    }
}
