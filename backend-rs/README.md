# EcoLens Rust Backend (`ecolens-server`)

Rust implementation of the EcoLens waste object detection and disposal guidance API (`GET /health`, `POST /api/analyze`), using `axum`, `ort` (ONNX Runtime with `yolov8n.onnx`), and `image`.

## Run

```bash
cd backend-rs
cargo run --release
```

By default, the server listens on `0.0.0.0:5001`.

### Environment Variables

- `HOST`: Bind IP (default `0.0.0.0`)
- `PORT`: Bind port (default `5001`)
- `ECOLENS_MODEL_PATH`: Path to ONNX model (defaults to `models/yolov8n.onnx`)
- `ECOLENS_DATA_DIR`: Path to JSON rules directory (`waste_rules.json`, `ignore_labels.json`; falls back to embedded rules)
- `RUST_LOG`: Tracing log filter (default `ecolens_server=info,tower_http=info,ort=warn`)

## Test

```bash
cd backend-rs
cargo test
cargo clippy --all-targets -- -D warnings
```
