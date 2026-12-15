//! EcoLens Rust backend server entrypoint.

use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::Arc;

use tower_http::cors::{Any, CorsLayer};
use tower_http::trace::TraceLayer;
use tracing_subscriber::EnvFilter;

use ecolens_server::decision::RulesEngine;
use ecolens_server::detector::YoloDetector;
use ecolens_server::routes::{AppState, build_router};

fn resolve_model_path() -> PathBuf {
    if let Ok(path) = std::env::var("ECOLENS_MODEL_PATH") {
        return PathBuf::from(path);
    }
    let candidates = [
        PathBuf::from("models/yolov8n.onnx"),
        PathBuf::from("backend-rs/models/yolov8n.onnx"),
        PathBuf::from("../backend-rs/models/yolov8n.onnx"),
    ];
    for candidate in candidates {
        if candidate.is_file() {
            return candidate;
        }
    }
    PathBuf::from("models/yolov8n.onnx")
}

fn resolve_data_dir() -> Option<PathBuf> {
    if let Ok(path) = std::env::var("ECOLENS_DATA_DIR") {
        let p = PathBuf::from(path);
        if p.is_dir() {
            return Some(p);
        }
    }
    let candidates = [
        PathBuf::from("data"),
        PathBuf::from("backend-rs/data"),
        PathBuf::from("../backend/data"),
    ];
    candidates.into_iter().find(|p| p.is_dir())
}

#[tokio::main]
async fn main() {
    tracing_subscriber::fmt()
        .with_env_filter(
            EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| EnvFilter::new("ecolens_server=info,tower_http=info,ort=warn")),
        )
        .init();

    let model_path = resolve_model_path();
    let data_dir = resolve_data_dir();

    tracing::info!("Loading YOLOv8n ONNX model from {}", model_path.display());
    let detector = YoloDetector::load(&model_path).unwrap_or_else(|err| {
        tracing::error!("{err}");
        std::process::exit(1);
    });

    let rules = RulesEngine::load(data_dir.as_deref()).unwrap_or_else(|err| {
        tracing::error!("Failed to load rules engine: {err}");
        std::process::exit(1);
    });

    let state = AppState {
        detector: Arc::new(detector),
        rules: Arc::new(rules),
    };

    let cors = CorsLayer::new()
        .allow_origin(Any)
        .allow_methods(Any)
        .allow_headers(Any);

    let app = build_router(state)
        .layer(cors)
        .layer(TraceLayer::new_for_http());

    let host = std::env::var("HOST").unwrap_or_else(|_| "0.0.0.0".to_string());
    let port: u16 = std::env::var("PORT")
        .ok()
        .and_then(|p| p.parse().ok())
        .unwrap_or(5001);

    let addr: SocketAddr = format!("{host}:{port}").parse().unwrap_or_else(|err| {
        tracing::error!("Invalid bind address {host}:{port}: {err}");
        std::process::exit(1);
    });

    let listener = tokio::net::TcpListener::bind(addr)
        .await
        .unwrap_or_else(|err| {
            tracing::error!("Failed to bind to {addr}: {err}");
            std::process::exit(1);
        });

    tracing::info!("EcoLens Rust backend listening on http://{addr}");
    if let Err(err) = axum::serve(listener, app).await {
        tracing::error!("Server error: {err}");
        std::process::exit(1);
    }
}
