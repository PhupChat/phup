@file:OptIn(ExperimentalForeignApi::class)

package br.com.kobbo.phup.media

import kotlinx.cinterop.ExperimentalForeignApi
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
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIView
import platform.darwin.NSObject
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_async

/** A câmera de trás, procurando QR codes. Quem lê o código é o próprio iPhone. */
internal class Scanner(onRead: (String) -> Unit) {
    private val session = AVCaptureSession()

    // Ligar a câmera demora e travaria a tela.
    private val worker = dispatch_queue_create("camera", null)

    private val reader = object : NSObject(), AVCaptureMetadataOutputObjectsDelegateProtocol {
        override fun captureOutput(output: AVCaptureOutput, didOutputMetadataObjects: List<*>, fromConnection: AVCaptureConnection) {
            didOutputMetadataObjects.firstNotNullOfOrNull { (it as? AVMetadataMachineReadableCodeObject)?.stringValue }?.let(onRead)
        }
    }

    private val picture = AVCaptureVideoPreviewLayer(session = session).apply { videoGravity = AVLayerVideoGravityResizeAspectFill }

    val view: UIView = object : UIView(CGRectMake(0.0, 0.0, 0.0, 0.0)) {
        override fun layoutSubviews() {
            super.layoutSubviews()
            picture.frame = bounds
        }
    }.apply {
        layer.addSublayer(picture)
        clipsToBounds = true
    }

    /** `false` se este aparelho não tem câmera ou ela não abriu. */
    fun start(): Boolean {
        val camera = AVCaptureDevice.defaultDeviceWithMediaType(AVMediaTypeVideo) ?: return false
        val input = AVCaptureDeviceInput.deviceInputWithDevice(camera, null) ?: return false
        val output = AVCaptureMetadataOutput()
        if (!session.canAddInput(input) || !session.canAddOutput(output)) return false
        session.addInput(input)
        session.addOutput(output)
        output.setMetadataObjectsDelegate(reader, dispatch_get_main_queue())
        output.metadataObjectTypes = listOf(AVMetadataObjectTypeQRCode)
        dispatch_async(worker) { session.startRunning() }
        return true
    }

    fun stop() = dispatch_async(worker) { session.stopRunning() }
}
