package com.ecolens.ar

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                EcoLensArScreen()
            }
        }
    }
}

private const val PREFS_NAME = "ecolens_prefs"
private const val KEY_SERVER_URL = "server_url"
private const val KEY_LOCATION = "location"
private const val MIN_SCAN_INTERVAL_MS = 220L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EcoLensArScreen() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    val apiClient = remember { EcoLensApiClient() }
    val scope = rememberCoroutineScope()

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    var serverUrl by remember {
        mutableStateOf(
            prefs.getString(KEY_SERVER_URL, ServerUrlNormalizer.DEFAULT_URL)
                ?: ServerUrlNormalizer.DEFAULT_URL,
        )
    }
    var location by remember {
        mutableStateOf(prefs.getString(KEY_LOCATION, "bengaluru") ?: "bengaluru")
    }
    var isScanning by remember { mutableStateOf(true) }
    var pinnedCondition by remember { mutableStateOf<String?>(null) }
    var showSettings by remember { mutableStateOf(false) }

    var connectionStatus by remember { mutableStateOf(ConnectionStatus.IDLE) }
    var lastLatencyMs by remember { mutableLongStateOf(0L) }
    var lastError by remember { mutableStateOf<String?>(null) }

    var trackedItems by remember { mutableStateOf<List<TrackedOverlayItem>>(emptyList()) }
    var analyzedWidth by remember { mutableIntStateOf(0) }
    var analyzedHeight by remember { mutableIntStateOf(0) }

    val inFlight = remember { AtomicBoolean(false) }
    var lastSentElapsedMs by remember { mutableLongStateOf(0L) }

    val currentServerUrl by rememberUpdatedState(serverUrl)
    val currentLocation by rememberUpdatedState(location)
    val currentScanning by rememberUpdatedState(isScanning)
    val currentPinnedCondition by rememberUpdatedState(pinnedCondition)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        if (hasCameraPermission) {
            CameraFeedView(
                onFrame = { imageProxy ->
                    val nowElapsed = SystemClock.elapsedRealtime()
                    if (
                        !currentScanning ||
                        nowElapsed - lastSentElapsedMs < MIN_SCAN_INTERVAL_MS ||
                        !inFlight.compareAndSet(false, true)
                    ) {
                        imageProxy.close()
                        return@CameraFeedView
                    }

                    lastSentElapsedMs = nowElapsed
                    val encoded = try {
                        CameraFrameEncoder.encodeUprightJpeg(imageProxy)
                    } catch (_: Throwable) {
                        imageProxy.close()
                        inFlight.set(false)
                        return@CameraFeedView
                    }
                    imageProxy.close()

                    scope.launch {
                        try {
                            val res = apiClient.analyzeFrame(
                                baseUrl = currentServerUrl,
                                jpegBytes = encoded.jpegBytes,
                                condition = currentPinnedCondition,
                                location = currentLocation,
                            )
                            val nowWall = SystemClock.elapsedRealtime()
                            res.onSuccess { response ->
                                connectionStatus = ConnectionStatus.CONNECTED
                                lastLatencyMs = response.latencyMs
                                lastError = null
                                analyzedWidth = if (response.imageWidth > 0) response.imageWidth else encoded.width
                                analyzedHeight = if (response.imageHeight > 0) response.imageHeight else encoded.height
                                trackedItems = OverlayGeometry.smoothAndMergeDetections(
                                    existing = trackedItems,
                                    incoming = response.results,
                                    nowMs = nowWall,
                                )
                            }.onFailure { err ->
                                connectionStatus = ConnectionStatus.ERROR
                                lastError = err.message ?: "Connection failed"
                                trackedItems = OverlayGeometry.smoothAndMergeDetections(
                                    existing = trackedItems,
                                    incoming = emptyList(),
                                    nowMs = nowWall,
                                )
                            }
                        } finally {
                            inFlight.set(false)
                        }
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )

            ArOverlayLayer(
                items = trackedItems,
                analyzedWidth = analyzedWidth,
                analyzedHeight = analyzedHeight,
                pinnedCondition = pinnedCondition,
                onSelectCondition = { chosen -> pinnedCondition = chosen },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            PermissionPrompt(
                onRequestPermission = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // Translucent Top HUD
        TopStatusHud(
            serverUrl = serverUrl,
            connectionStatus = connectionStatus,
            latencyMs = lastLatencyMs,
            isScanning = isScanning,
            onOpenSettings = { showSettings = true },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
        )

        // Translucent Bottom Control Pill
        BottomControlsHud(
            isScanning = isScanning,
            detectedCount = trackedItems.size,
            pinnedCondition = pinnedCondition,
            lastError = lastError,
            onToggleScan = { isScanning = !isScanning },
            onClearCondition = { pinnedCondition = null },
            onOpenSettings = { showSettings = true },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
        )
    }

    if (showSettings) {
        ServerSettingsSheet(
            initialUrl = serverUrl,
            initialLocation = location,
            apiClient = apiClient,
            onDismiss = { showSettings = false },
            onSave = { newUrl, newLocation ->
                val normalized = ServerUrlNormalizer.normalize(newUrl)
                val cleanLoc = newLocation.trim().ifEmpty { "bengaluru" }
                serverUrl = normalized
                location = cleanLoc
                prefs.edit()
                    .putString(KEY_SERVER_URL, normalized)
                    .putString(KEY_LOCATION, cleanLoc)
                    .apply()
                connectionStatus = ConnectionStatus.IDLE
                lastError = null
                showSettings = false
            },
        )
    }
}

@Composable
private fun CameraFeedView(
    onFrame: (androidx.camera.core.ImageProxy) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
        }
    }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(lifecycleOwner) {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        val listener = Runnable {
            val cameraProvider = cameraProviderFuture.get()
            val preview = Preview.Builder().build().apply {
                surfaceProvider = previewView.surfaceProvider
            }

            val resolutionSelector = ResolutionSelector.Builder()
                .setResolutionStrategy(
                    ResolutionStrategy(
                        Size(640, 480),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                    ),
                )
                .build()

            val imageAnalysis = ImageAnalysis.Builder()
                .setResolutionSelector(resolutionSelector)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .apply {
                    setAnalyzer(analysisExecutor) { proxy ->
                        onFrame(proxy)
                    }
                }

            cameraProvider.unbindAll()
            cameraProvider.bindToLifecycle(
                lifecycleOwner,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                imageAnalysis,
            )
        }

        cameraProviderFuture.addListener(listener, ContextCompat.getMainExecutor(context))

        onDispose {
            runCatching { cameraProviderFuture.get().unbindAll() }
            analysisExecutor.shutdown()
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = modifier,
    )
}

@Composable
private fun TopStatusHud(
    serverUrl: String,
    connectionStatus: ConnectionStatus,
    latencyMs: Long,
    isScanning: Boolean,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dotColor = when {
        !isScanning -> Color(0xFF94A3B8)
        connectionStatus == ConnectionStatus.CONNECTED -> Color(0xFF22C55E)
        connectionStatus == ConnectionStatus.ERROR -> Color(0xFFEF4444)
        else -> Color(0xFFF59E0B)
    }

    val statusText = when {
        !isScanning -> "Paused"
        connectionStatus == ConnectionStatus.CONNECTED -> "${latencyMs}ms"
        connectionStatus == ConnectionStatus.ERROR -> "Offline"
        else -> "Connecting"
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(999.dp),
        color = Color(0xB30F172A),
    ) {
        Row(
            modifier = Modifier
                .clickable { onOpenSettings() }
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "EcoLens AR · $statusText",
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                )
                Text(
                    text = serverUrl,
                    color = Color(0xFFCBD5E1),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "Server Settings",
                    tint = Color.White,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

@Composable
private fun BottomControlsHud(
    isScanning: Boolean,
    detectedCount: Int,
    pinnedCondition: String?,
    lastError: String?,
    onToggleScan: () -> Unit,
    onClearCondition: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (lastError != null && isScanning) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Color(0xCC7F1D1D),
                modifier = Modifier.clickable { onOpenSettings() },
            ) {
                Text(
                    text = "Laptop unreachable — tap to set hotspot IP",
                    color = Color(0xFFFEE2E2),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color(0xB30F172A),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = when {
                            !isScanning -> "Scan paused"
                            detectedCount == 0 -> "Point camera at an item"
                            detectedCount == 1 -> "1 item detected"
                            else -> "$detectedCount items detected"
                        },
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    IconButton(
                        onClick = onToggleScan,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = if (isScanning) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isScanning) "Pause" else "Resume",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            if (!pinnedCondition.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xCC1D4ED8),
                    modifier = Modifier.clickable { onClearCondition() },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = pinnedCondition,
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Clear condition",
                            tint = Color.White,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionPrompt(
    onRequestPermission: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.CameraAlt,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(48.dp),
        )
        Text(
            text = "Camera Access Needed",
            color = Color.White,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = "EcoLens AR needs your camera to identify waste items and display disposal instructions.",
            color = Color(0xFFCBD5E1),
            fontSize = 14.sp,
        )
        Button(onClick = onRequestPermission) {
            Text("Grant Camera Permission")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServerSettingsSheet(
    initialUrl: String,
    initialLocation: String,
    apiClient: EcoLensApiClient,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var urlInput by remember { mutableStateOf(initialUrl) }
    var locationInput by remember { mutableStateOf(initialLocation) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Laptop Server (Hotspot)",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Connect your laptop to your phone's hotspot, run ecolens-server on port 5001, and enter the laptop's IP address below.",
                fontSize = 13.sp,
                color = Color(0xFF94A3B8),
            )

            OutlinedTextField(
                value = urlInput,
                onValueChange = { urlInput = it },
                label = { Text("Server IP or URL") },
                placeholder = { Text("192.168.43.100:5001") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = locationInput,
                onValueChange = { locationInput = it },
                label = { Text("Municipal Location") },
                placeholder = { Text("bengaluru") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            if (testResult != null) {
                Text(
                    text = testResult!!,
                    fontSize = 13.sp,
                    color = if (testResult!!.startsWith("OK")) Color(0xFF4ADE80) else Color(0xFFF87171),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    enabled = !testing,
                    onClick = {
                        testing = true
                        testResult = null
                        scope.launch {
                            val res = apiClient.checkHealth(urlInput)
                            testResult = res.fold(
                                onSuccess = { ms -> "OK: /health responded in ${ms}ms" },
                                onFailure = { err -> "Failed: ${err.message}" },
                            )
                            testing = false
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (testing) "Testing..." else "Test /health")
                }

                Button(
                    onClick = { onSave(urlInput, locationInput) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Save")
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}
