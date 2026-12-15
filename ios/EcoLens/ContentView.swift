import AVFoundation
import SwiftUI

struct ContentView: View {
    @StateObject private var camera = CameraController()
    private let apiClient = EcoLensApiClient()

    @AppStorage("ecolens_server_url") private var serverUrl = ServerUrlNormalizer.defaultUrl
    @AppStorage("ecolens_location") private var location = "bengaluru"

    @State private var isScanning = true
    @State private var pinnedCondition: String?
    @State private var showSettings = false

    @State private var connectionStatus: ConnectionStatus = .idle
    @State private var lastLatencyMs = 0
    @State private var lastError: String?

    @State private var trackedItems: [TrackedOverlayItem] = []
    @State private var analyzedWidth = 0
    @State private var analyzedHeight = 0

    @State private var inFlight = false

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()

            if camera.authorizationStatus == .authorized {
                CameraPreviewView(session: camera.session)
                    .ignoresSafeArea()

                ArOverlayView(
                    items: trackedItems,
                    analyzedWidth: analyzedWidth,
                    analyzedHeight: analyzedHeight,
                    pinnedCondition: pinnedCondition,
                    onSelectCondition: { chosen in
                        pinnedCondition = chosen
                    }
                )
                .ignoresSafeArea()
            } else {
                permissionPrompt
            }

            VStack {
                topStatusHud
                Spacer()
                bottomControlsHud
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
        }
        .onAppear {
            camera.shouldCaptureFrame = { [self] in
                self.isScanning && !self.inFlight
            }
            camera.onEncodedFrame = { encoded in
                DispatchQueue.main.async {
                    handleEncodedFrame(encoded)
                }
            }
            camera.requestAccessAndStart()
        }
        .onDisappear {
            camera.stop()
        }
        .sheet(isPresented: $showSettings) {
            ServerSettingsSheet(
                initialUrl: serverUrl,
                initialLocation: location,
                apiClient: apiClient,
                onSave: { newUrl, newLoc in
                    serverUrl = ServerUrlNormalizer.normalize(newUrl)
                    let cleanLoc = newLoc.trimmingCharacters(in: .whitespacesAndNewlines)
                    location = cleanLoc.isEmpty ? "bengaluru" : cleanLoc
                    connectionStatus = .idle
                    lastError = nil
                    showSettings = false
                }
            )
        }
    }

    private func handleEncodedFrame(_ encoded: EncodedCameraFrame) {
        guard isScanning, !inFlight else { return }
        inFlight = true
        let targetUrl = serverUrl
        let targetCondition = pinnedCondition
        let targetLocation = location

        Task {
            defer {
                Task { @MainActor in
                    inFlight = false
                }
            }
            do {
                let response = try await apiClient.analyzeFrame(
                    baseUrl: targetUrl,
                    jpegData: encoded.jpegData,
                    condition: targetCondition,
                    location: targetLocation
                )
                await MainActor.run {
                    connectionStatus = .connected
                    lastLatencyMs = response.latencyMs
                    lastError = nil
                    analyzedWidth = response.imageWidth > 0 ? response.imageWidth : encoded.width
                    analyzedHeight = response.imageHeight > 0 ? response.imageHeight : encoded.height
                    trackedItems = OverlayGeometry.smoothAndMergeDetections(
                        existing: trackedItems,
                        incoming: response.results,
                        nowTimestamp: CFAbsoluteTimeGetCurrent()
                    )
                }
            } catch {
                await MainActor.run {
                    connectionStatus = .error
                    lastError = error.localizedDescription
                    trackedItems = OverlayGeometry.smoothAndMergeDetections(
                        existing: trackedItems,
                        incoming: [],
                        nowTimestamp: CFAbsoluteTimeGetCurrent()
                    )
                }
            }
        }
    }

    private var topStatusHud: some View {
        let dotColor: Color = {
            if !isScanning { return .gray }
            switch connectionStatus {
            case .connected: return .green
            case .error: return .red
            case .idle: return .orange
            }
        }()

        let statusLabel: String = {
            if !isScanning { return "Paused" }
            switch connectionStatus {
            case .connected: return "\(lastLatencyMs)ms"
            case .error: return "Offline"
            case .idle: return "Connecting"
            }
        }()

        return Button {
            showSettings = true
        } label: {
            HStack(spacing: 10) {
                Circle()
                    .fill(dotColor)
                    .frame(width: 10, height: 10)
                VStack(alignment: .leading, spacing: 1) {
                    Text("EcoLens AR · \(statusLabel)")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(.white)
                    Text(serverUrl)
                        .font(.system(size: 11))
                        .foregroundColor(Color(white: 0.8))
                        .lineLimit(1)
                }
                Spacer()
                Image(systemName: "gearshape.fill")
                    .font(.system(size: 16))
                    .foregroundColor(.white)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 9)
            .background(Color(red: 0.06, green: 0.09, blue: 0.16).opacity(0.75))
            .clipShape(Capsule())
        }
        .buttonStyle(.plain)
    }

    private var bottomControlsHud: some View {
        VStack(spacing: 8) {
            if let _ = lastError, isScanning {
                Button {
                    showSettings = true
                } label: {
                    Text("Laptop unreachable — tap to set hotspot IP")
                        .font(.system(size: 12))
                        .foregroundColor(Color(red: 1.0, green: 0.89, blue: 0.89))
                        .padding(.horizontal, 12)
                        .padding(.vertical, 6)
                        .background(Color.red.opacity(0.68))
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                }
                .buttonStyle(.plain)
            }

            HStack(spacing: 8) {
                HStack(spacing: 10) {
                    Text(
                        !isScanning ? "Scan paused" :
                            trackedItems.isEmpty ? "Point camera at an item" :
                            trackedItems.count == 1 ? "1 item detected" :
                            "\(trackedItems.count) items detected"
                    )
                    .font(.system(size: 13, weight: .medium))
                    .foregroundColor(.white)

                    Button {
                        isScanning.toggle()
                    } label: {
                        Image(systemName: isScanning ? "pause.fill" : "play.fill")
                            .font(.system(size: 14, weight: .bold))
                            .foregroundColor(.white)
                    }
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 9)
                .background(Color(red: 0.06, green: 0.09, blue: 0.16).opacity(0.75))
                .clipShape(Capsule())

                if let pinned = pinnedCondition, !pinned.isEmpty {
                    Button {
                        pinnedCondition = nil
                    } label: {
                        HStack(spacing: 4) {
                            Text(pinned)
                                .font(.system(size: 12, weight: .semibold))
                            Image(systemName: "xmark")
                                .font(.system(size: 10, weight: .bold))
                        }
                        .foregroundColor(.white)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 9)
                        .background(Color.blue.opacity(0.85))
                        .clipShape(Capsule())
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    private var permissionPrompt: some View {
        VStack(spacing: 12) {
            Image(systemName: "camera.fill")
                .font(.system(size: 42))
                .foregroundColor(.white)
            Text("Camera Access Needed")
                .font(.system(size: 18, weight: .semibold))
                .foregroundColor(.white)
            Text("EcoLens AR needs camera access to identify waste items and show disposal instructions.")
                .font(.system(size: 14))
                .foregroundColor(Color(white: 0.8))
                .multilineTextAlignment(.center)
                .padding(.horizontal, 24)
            Button("Allow Camera") {
                camera.requestAccessAndStart()
            }
            .buttonStyle(.borderedProminent)
        }
    }
}

private struct ServerSettingsSheet: View {
    @Environment(\.dismiss) private var dismiss

    @State private var urlInput: String
    @State private var locationInput: String
    @State private var testStatus: String?
    @State private var isTesting = false

    let apiClient: EcoLensApiClient
    let onSave: (String, String) -> Void

    init(
        initialUrl: String,
        initialLocation: String,
        apiClient: EcoLensApiClient,
        onSave: @escaping (String, String) -> Void
    ) {
        _urlInput = State(initialValue: initialUrl)
        _locationInput = State(initialValue: initialLocation)
        self.apiClient = apiClient
        self.onSave = onSave
    }

    var body: some View {
        NavigationStack {
            Form {
                Section(header: Text("Laptop Server (Personal Hotspot)")) {
                    TextField("172.20.10.2:5001", text: $urlInput)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled(true)
                    TextField("bengaluru", text: $locationInput)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled(true)
                }

                Section {
                    Button(isTesting ? "Testing..." : "Test /health") {
                        isTesting = true
                        testStatus = nil
                        Task {
                            do {
                                let ms = try await apiClient.checkHealth(baseUrl: urlInput)
                                testStatus = "OK: /health responded in \(ms)ms"
                            } catch {
                                testStatus = "Failed: \(error.localizedDescription)"
                            }
                            isTesting = false
                        }
                    }
                    .disabled(isTesting)

                    if let status = testStatus {
                        Text(status)
                            .font(.footnote)
                            .foregroundColor(status.hasPrefix("OK") ? .green : .red)
                    }
                }
            }
            .navigationTitle("Server Settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        onSave(urlInput, locationInput)
                    }
                }
            }
        }
    }
}
