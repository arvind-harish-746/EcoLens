//! YOLOv8n ONNX object detection module for EcoLens.

use std::path::Path;
use std::sync::{Arc, Mutex, OnceLock};

use image::imageops::FilterType;
use image::{DynamicImage, RgbImage};
use ort::environment::Environment;
use ort::session::Session;
use ort::value::Tensor;
use serde::Serialize;

const INPUT_SIZE: u32 = 640;
const NUM_CLASSES: usize = 80;
const DEFAULT_IOU_THRESHOLD: f32 = 0.7;

const COCO_LABELS: [&str; NUM_CLASSES] = [
    "person",
    "bicycle",
    "car",
    "motorcycle",
    "airplane",
    "bus",
    "train",
    "truck",
    "boat",
    "traffic light",
    "fire hydrant",
    "stop sign",
    "parking meter",
    "bench",
    "bird",
    "cat",
    "dog",
    "horse",
    "sheep",
    "cow",
    "elephant",
    "bear",
    "zebra",
    "giraffe",
    "backpack",
    "umbrella",
    "handbag",
    "tie",
    "suitcase",
    "frisbee",
    "skis",
    "snowboard",
    "sports ball",
    "kite",
    "baseball bat",
    "baseball glove",
    "skateboard",
    "surfboard",
    "tennis racket",
    "bottle",
    "wine glass",
    "cup",
    "fork",
    "knife",
    "spoon",
    "bowl",
    "banana",
    "apple",
    "sandwich",
    "orange",
    "broccoli",
    "carrot",
    "hot dog",
    "pizza",
    "donut",
    "cake",
    "chair",
    "couch",
    "potted plant",
    "bed",
    "dining table",
    "toilet",
    "tv",
    "laptop",
    "mouse",
    "remote",
    "keyboard",
    "cell phone",
    "microwave",
    "oven",
    "toaster",
    "sink",
    "refrigerator",
    "book",
    "clock",
    "vase",
    "scissors",
    "teddy bear",
    "hair drier",
    "toothbrush",
];

/// Single object detection output matching the Python detector schema.
#[derive(Debug, Clone, Serialize)]
pub struct Detection {
    pub label: String,
    pub confidence: f64,
    pub bbox: [f64; 4],
}

#[derive(Debug, Clone)]
struct Candidate {
    class_id: usize,
    confidence: f32,
    bbox: [f32; 4],
}

static ORT_ENV: OnceLock<Result<Arc<Environment>, String>> = OnceLock::new();

fn ort_environment() -> Result<Arc<Environment>, String> {
    let cached = ORT_ENV.get_or_init(|| {
        ort::init()
            .build()
            .map(Arc::new)
            .map_err(|err| format!("failed to initialize ONNX Runtime environment: {err}"))
    });
    cached.as_ref().map(Arc::clone).map_err(Clone::clone)
}

/// Thread-safe ONNX Runtime YOLOv8 detector.
pub struct YoloDetector {
    _env: Arc<Environment>,
    session: Mutex<Session>,
}

impl YoloDetector {
    /// Load a YOLOv8 ONNX model from `model_path`.
    pub fn load(model_path: &Path) -> Result<Self, String> {
        let env = ort_environment()?;
        let session = Session::builder(&env)
            .map_err(|err| format!("failed to create ort session builder: {err}"))?
            .commit_from_file(model_path)
            .map_err(|err| {
                format!(
                    "failed to load ONNX model at {}: {err}",
                    model_path.display()
                )
            })?;
        Ok(Self {
            _env: env,
            session: Mutex::new(session),
        })
    }

    /// Run YOLOv8 inference on an RGB image and return detections sorted by confidence.
    pub fn detect(
        &self,
        image: &DynamicImage,
        confidence_threshold: f32,
    ) -> Result<Vec<Detection>, String> {
        if !(0.0..=1.0).contains(&confidence_threshold) {
            return Err(format!(
                "confidence_threshold must be between 0.0 and 1.0, got {confidence_threshold}"
            ));
        }

        let rgb = image.to_rgb8();
        let (orig_w, orig_h) = rgb.dimensions();
        if orig_w == 0 || orig_h == 0 {
            return Err("image has zero width or height".to_string());
        }

        let (tensor_data, scale, pad_left, pad_top) = preprocess_letterbox(&rgb);
        let input_tensor = Tensor::from_array((
            [1usize, 3, INPUT_SIZE as usize, INPUT_SIZE as usize],
            tensor_data.into_boxed_slice(),
        ))
        .map_err(|err| format!("failed to build input tensor: {err}"))?;

        let mut session = self
            .session
            .lock()
            .map_err(|_| "detector mutex poisoned".to_string())?;
        let outputs = session
            .run(ort::inputs![input_tensor])
            .map_err(|err| format!("ONNX inference failed: {err}"))?;

        let (shape, data) = outputs[0]
            .try_extract_tensor::<f32>()
            .map_err(|err| format!("failed to extract output tensor: {err}"))?;

        let dims: &[i64] = shape;
        if dims.len() != 3 || dims[0] != 1 || dims[1] != (4 + NUM_CLASSES) as i64 {
            return Err(format!("unexpected YOLOv8 output tensor shape: {dims:?}"));
        }
        let num_anchors = usize::try_from(dims[2])
            .map_err(|_| format!("invalid anchor count in shape: {dims:?}"))?;

        let candidates = extract_candidates(
            data,
            num_anchors,
            confidence_threshold,
            orig_w as f32,
            orig_h as f32,
            scale,
            pad_left as f32,
            pad_top as f32,
        );

        let kept = nms_per_class(candidates, DEFAULT_IOU_THRESHOLD);

        let detections = kept
            .into_iter()
            .map(|c| Detection {
                label: COCO_LABELS[c.class_id].to_string(),
                confidence: round_to(f64::from(c.confidence), 4),
                bbox: [
                    round_to(f64::from(c.bbox[0]), 2),
                    round_to(f64::from(c.bbox[1]), 2),
                    round_to(f64::from(c.bbox[2]), 2),
                    round_to(f64::from(c.bbox[3]), 2),
                ],
            })
            .collect();

        Ok(detections)
    }
}

fn preprocess_letterbox(rgb: &RgbImage) -> (Vec<f32>, f32, u32, u32) {
    let (orig_w, orig_h) = rgb.dimensions();
    let target = INPUT_SIZE as f32;
    let scale = (target / orig_w as f32).min(target / orig_h as f32);
    let new_w = ((orig_w as f32 * scale).round() as u32).clamp(1, INPUT_SIZE);
    let new_h = ((orig_h as f32 * scale).round() as u32).clamp(1, INPUT_SIZE);

    let pad_left = (INPUT_SIZE - new_w) / 2;
    let pad_top = (INPUT_SIZE - new_h) / 2;

    let resized = image::imageops::resize(rgb, new_w, new_h, FilterType::Triangle);

    let plane_len = (INPUT_SIZE * INPUT_SIZE) as usize;
    let pad_val = 114.0_f32 / 255.0_f32;
    let mut data = vec![pad_val; 3 * plane_len];

    let stride = INPUT_SIZE as usize;
    for y in 0..new_h {
        let dst_y = (y + pad_top) as usize;
        for x in 0..new_w {
            let dst_x = (x + pad_left) as usize;
            let idx = dst_y * stride + dst_x;
            let pixel = resized.get_pixel(x, y);
            data[idx] = f32::from(pixel[0]) / 255.0;
            data[plane_len + idx] = f32::from(pixel[1]) / 255.0;
            data[2 * plane_len + idx] = f32::from(pixel[2]) / 255.0;
        }
    }

    (data, scale, pad_left, pad_top)
}

#[allow(clippy::too_many_arguments)]
fn extract_candidates(
    data: &[f32],
    num_anchors: usize,
    confidence_threshold: f32,
    orig_w: f32,
    orig_h: f32,
    scale: f32,
    pad_left: f32,
    pad_top: f32,
) -> Vec<Candidate> {
    let mut candidates = Vec::new();
    for a in 0..num_anchors {
        let mut best_class = 0usize;
        let mut best_conf = 0.0_f32;
        for c in 0..NUM_CLASSES {
            let score = data[(4 + c) * num_anchors + a];
            if score > best_conf {
                best_conf = score;
                best_class = c;
            }
        }
        if best_conf < confidence_threshold {
            continue;
        }

        let cx = data[a];
        let cy = data[num_anchors + a];
        let w = data[2 * num_anchors + a];
        let h = data[3 * num_anchors + a];

        let x1 = (((cx - w * 0.5) - pad_left) / scale).clamp(0.0, orig_w);
        let y1 = (((cy - h * 0.5) - pad_top) / scale).clamp(0.0, orig_h);
        let x2 = (((cx + w * 0.5) - pad_left) / scale).clamp(0.0, orig_w);
        let y2 = (((cy + h * 0.5) - pad_top) / scale).clamp(0.0, orig_h);

        if x2 <= x1 || y2 <= y1 {
            continue;
        }

        candidates.push(Candidate {
            class_id: best_class,
            confidence: best_conf,
            bbox: [x1, y1, x2, y2],
        });
    }

    candidates.sort_by(|a, b| b.confidence.total_cmp(&a.confidence));
    candidates
}

fn nms_per_class(candidates: Vec<Candidate>, iou_threshold: f32) -> Vec<Candidate> {
    let mut kept: Vec<Candidate> = Vec::new();
    for cand in candidates {
        let suppressed = kept
            .iter()
            .any(|k| k.class_id == cand.class_id && iou(&k.bbox, &cand.bbox) > iou_threshold);
        if !suppressed {
            kept.push(cand);
        }
    }
    kept
}

fn iou(a: &[f32; 4], b: &[f32; 4]) -> f32 {
    let ix1 = a[0].max(b[0]);
    let iy1 = a[1].max(b[1]);
    let ix2 = a[2].min(b[2]);
    let iy2 = a[3].min(b[3]);

    let iw = (ix2 - ix1).max(0.0);
    let ih = (iy2 - iy1).max(0.0);
    let inter = iw * ih;
    if inter <= 0.0 {
        return 0.0;
    }

    let area_a = (a[2] - a[0]).max(0.0) * (a[3] - a[1]).max(0.0);
    let area_b = (b[2] - b[0]).max(0.0) * (b[3] - b[1]).max(0.0);
    let union = area_a + area_b - inter;
    if union <= 0.0 { 0.0 } else { inter / union }
}

fn round_to(value: f64, decimals: u32) -> f64 {
    let factor = 10_f64.powi(decimals as i32);
    (value * factor).round() / factor
}
