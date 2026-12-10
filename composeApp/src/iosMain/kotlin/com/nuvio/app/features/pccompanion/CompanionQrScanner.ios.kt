package com.nuvio.app.features.pccompanion

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.interop.UIKitView
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.DialogSurface
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFoundation.AVAuthorizationStatusAuthorized
import platform.AVFoundation.AVAuthorizationStatusNotDetermined
import platform.AVFoundation.AVCaptureConnection
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVCaptureDeviceInput
import platform.AVFoundation.AVCaptureMetadataOutput
import platform.AVFoundation.AVCaptureMetadataOutputObjectsDelegateProtocol
import platform.AVFoundation.AVCaptureOutput
import platform.AVFoundation.AVCaptureSession
import platform.AVFoundation.AVCaptureVideoPreviewLayer
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVMetadataMachineReadableCodeObject
import platform.AVFoundation.AVMetadataObjectTypeQRCode
import platform.AVFoundation.authorizationStatusForMediaType
import platform.AVFoundation.requestAccessForMediaType
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIColor
import platform.UIKit.UIView
import platform.darwin.DISPATCH_QUEUE_PRIORITY_DEFAULT
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_get_main_queue

@Composable
internal actual fun CompanionQrScannerDialog(
    visible: Boolean,
    onScanned: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return

    var cameraPermissionGranted by remember {
        mutableStateOf(
            AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo) == AVAuthorizationStatusAuthorized,
        )
    }
    var permissionDenied by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        val status = AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo)
        if (status == AVAuthorizationStatusNotDetermined) {
            AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { granted ->
                dispatch_async(dispatch_get_main_queue()) {
                    cameraPermissionGranted = granted
                    permissionDenied = !granted
                }
            }
        } else if (status != AVAuthorizationStatusAuthorized) {
            permissionDenied = true
        }
        onDispose {}
    }

    DialogSurface(
        onDismissRequest = onDismiss,
        title = "Scan PC QR Code",
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when {
                cameraPermissionGranted -> {
                    Text(
                        text = "Point your camera at the QR code shown by Anivio PC Companion.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val holder = remember {
                        IosQrScannerHolder(onQrDetected = onScanned)
                    }
                    DisposableEffect(holder) {
                        onDispose { holder.stopCapture() }
                    }
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(260.dp)
                            .clip(RoundedCornerShape(12.dp)),
                    ) {
                        val widthPt = maxWidth.value.toDouble()
                        val heightPt = maxHeight.value.toDouble()
                        @OptIn(ExperimentalForeignApi::class)
                        UIKitView(
                            factory = { holder.createPreviewView(widthPt, heightPt) },
                            update = { view -> holder.updateBounds(view, widthPt, heightPt) },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                permissionDenied -> {
                    Text(
                        text = "Camera access is disabled. Allow camera access in iOS Settings or paste the pairing link instead.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                else -> {
                    Text(
                        text = "Requesting camera access...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Button(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Cancel")
            }
        }
    }
}

@OptIn(ExperimentalForeignApi::class)
private class IosQrScannerHolder(
    private val onQrDetected: (String) -> Unit,
) {
    private val captureSession = AVCaptureSession()
    private var previewLayer: AVCaptureVideoPreviewLayer? = null
    private var started = false
    private var hasHandledResult = false

    private val metadataDelegate = object : NSObject(), AVCaptureMetadataOutputObjectsDelegateProtocol {
        override fun captureOutput(
            output: AVCaptureOutput,
            didOutputMetadataObjects: List<*>,
            fromConnection: AVCaptureConnection,
        ) {
            if (hasHandledResult) return
            val qrObj = didOutputMetadataObjects
                .filterIsInstance<AVMetadataMachineReadableCodeObject>()
                .firstOrNull { it.type == AVMetadataObjectTypeQRCode }
            val value = qrObj?.stringValue?.trim()?.takeIf { it.isNotBlank() } ?: return
            hasHandledResult = true
            stopCapture()
            onQrDetected(value)
        }
    }

    fun createPreviewView(widthPt: Double, heightPt: Double): UIView {
        val view = UIView(frame = CGRectMake(0.0, 0.0, widthPt, heightPt))
        view.backgroundColor = UIColor.blackColor
        view.clipsToBounds = true
        if (!started) {
            started = true
            val device = AVCaptureDevice.defaultDeviceWithMediaType(AVMediaTypeVideo)
            if (device != null) {
                val input = runCatching {
                    AVCaptureDeviceInput.deviceInputWithDevice(device, error = null)
                }.getOrNull()
                if (input != null && captureSession.canAddInput(input)) {
                    captureSession.addInput(input)
                }
                val output = AVCaptureMetadataOutput()
                if (captureSession.canAddOutput(output)) {
                    captureSession.addOutput(output)
                    output.setMetadataObjectsDelegate(metadataDelegate, queue = dispatch_get_main_queue())
                    output.metadataObjectTypes = listOf(AVMetadataObjectTypeQRCode)
                }
                val layer = AVCaptureVideoPreviewLayer(session = captureSession).apply {
                    videoGravity = AVLayerVideoGravityResizeAspectFill
                    frame = CGRectMake(0.0, 0.0, widthPt, heightPt)
                }
                view.layer.addSublayer(layer)
                previewLayer = layer
                dispatch_async(dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT.toLong(), 0uL)) {
                    if (!captureSession.running) {
                        captureSession.startRunning()
                    }
                }
            }
        }
        return view
    }

    fun updateBounds(view: UIView, widthPt: Double, heightPt: Double) {
        val bounds = view.bounds
        previewLayer?.frame = bounds
        previewLayer?.let { layer ->
            layer.frame = CGRectMake(0.0, 0.0, widthPt, heightPt)
        }
    }

    fun stopCapture() {
        dispatch_async(dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT.toLong(), 0uL)) {
            if (captureSession.running) {
                captureSession.stopRunning()
            }
        }
    }
}
