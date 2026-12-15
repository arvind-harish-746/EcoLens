import AVFoundation
import CoreImage
import SwiftUI
import UIKit

struct EncodedCameraFrame {
    let jpegData: Data
    let width: Int
    let height: Int
}

final class CameraController: NSObject, ObservableObject {
    @Published var authorizationStatus: AVAuthorizationStatus = AVCaptureDevice.authorizationStatus(for: .video)

    let session = AVCaptureSession()
    private let sessionQueue = DispatchQueue(label: "com.ecolens.ar.camera.session")
    private let videoOutputQueue = DispatchQueue(label: "com.ecolens.ar.camera.frames")
    private let ciContext = CIContext()
    private var isConfigured = false

    var onEncodedFrame: ((EncodedCameraFrame) -> Void)?
    var shouldCaptureFrame: (() -> Bool)?

    private let stateLock = NSLock()
    private var lastFrameSentAt: CFAbsoluteTime = 0
    private let minIntervalSeconds: CFAbsoluteTime = 0.22

    func requestAccessAndStart() {
        let current = AVCaptureDevice.authorizationStatus(for: .video)
        authorizationStatus = current
        switch current {
        case .authorized:
            configureAndStart()
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { [weak self] granted in
                DispatchQueue.main.async {
                    self?.authorizationStatus = granted ? .authorized : .denied
                    if granted {
                        self?.configureAndStart()
                    }
                }
            }
        default:
            break
        }
    }

    func stop() {
        sessionQueue.async { [weak self] in
            guard let self, self.session.isRunning else { return }
            self.session.stopRunning()
        }
    }

    private func configureAndStart() {
        sessionQueue.async { [weak self] in
            guard let self else { return }
            if !self.isConfigured {
                self.configureSession()
                self.isConfigured = true
            }
            if !self.session.isRunning {
                self.session.startRunning()
            }
        }
    }

    private func configureSession() {
        session.beginConfiguration()
        session.sessionPreset = .vga640x480

        defer { session.commitConfiguration() }

        guard
            let device = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back),
            let input = try? AVCaptureDeviceInput(device: device),
            session.canAddInput(input)
        else {
            return
        }
        session.addInput(input)

        let output = AVCaptureVideoDataOutput()
        output.videoSettings = [
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
        ]
        output.alwaysDiscardsLateVideoFrames = true
        output.setSampleBufferDelegate(self, queue: videoOutputQueue)

        guard session.canAddOutput(output) else { return }
        session.addOutput(output)

        if let connection = output.connection(with: .video) {
            if #available(iOS 17.0, *) {
                if connection.isVideoRotationAngleSupported(90) {
                    connection.videoRotationAngle = 90
                }
            } else if connection.isVideoOrientationSupported {
                connection.videoOrientation = .portrait
            }
        }
    }
}

extension CameraController: AVCaptureVideoDataOutputSampleBufferDelegate {
    func captureOutput(
        _ output: AVCaptureOutput,
        didOutput sampleBuffer: CMSampleBuffer,
        from connection: AVCaptureConnection
    ) {
        let now = CFAbsoluteTimeGetCurrent()
        stateLock.lock()
        let elapsed = now - lastFrameSentAt
        if elapsed < minIntervalSeconds {
            stateLock.unlock()
            return
        }
        let allow = shouldCaptureFrame?() ?? true
        if !allow {
            stateLock.unlock()
            return
        }
        lastFrameSentAt = now
        stateLock.unlock()

        guard let pixelBuffer = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        let ciImage = CIImage(cvPixelBuffer: pixelBuffer)
        let extent = ciImage.extent
        guard let cgImage = ciContext.createCGImage(ciImage, from: extent) else { return }

        let rawWidth = CGFloat(cgImage.width)
        let rawHeight = CGFloat(cgImage.height)
        let maxEdge: CGFloat = 720.0
        let scale = max(rawWidth, rawHeight) > maxEdge ? maxEdge / max(rawWidth, rawHeight) : 1.0
        let targetSize = CGSize(
            width: (rawWidth * scale).rounded(),
            height: (rawHeight * scale).rounded()
        )

        let uiImage = UIImage(cgImage: cgImage)
        let format = UIGraphicsImageRendererFormat.default()
        format.scale = 1.0
        let resized = UIGraphicsImageRenderer(size: targetSize, format: format).image { _ in
            uiImage.draw(in: CGRect(origin: .zero, size: targetSize))
        }

        guard let jpegData = resized.jpegData(compressionQuality: 0.78) else { return }
        onEncodedFrame?(
            EncodedCameraFrame(
                jpegData: jpegData,
                width: Int(targetSize.width),
                height: Int(targetSize.height)
            )
        )
    }
}

final class CameraPreviewContainerView: UIView {
    override class var layerClass: AnyClass {
        AVCaptureVideoPreviewLayer.self
    }

    var previewLayer: AVCaptureVideoPreviewLayer {
        // swiftlint:disable:next force_cast
        layer as! AVCaptureVideoPreviewLayer
    }
}

struct CameraPreviewView: UIViewRepresentable {
    let session: AVCaptureSession

    func makeUIView(context: Context) -> CameraPreviewContainerView {
        let view = CameraPreviewContainerView()
        view.backgroundColor = .black
        view.previewLayer.session = session
        view.previewLayer.videoGravity = .resizeAspectFill
        return view
    }

    func updateUIView(_ uiView: CameraPreviewContainerView, context: Context) {
        if uiView.previewLayer.session !== session {
            uiView.previewLayer.session = session
        }
    }
}
