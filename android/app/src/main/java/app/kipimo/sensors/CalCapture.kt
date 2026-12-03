package app.kipimo.sensors

import android.util.Size
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import app.kipimo.core.PdVision
import java.util.concurrent.Executors
import kotlin.math.hypot

/** What the calibration wizard sees in one frame: the card's long-edge width and its centre, in upright image pixels. Numbers only, no image is kept. */
class CalObs(val t: Double, val widthPx: Double, val cx: Double, val cy: Double, val conf: Double, val w: Int, val h: Int)

/** Front-camera source for the per-phone calibration. It only looks for the card; it does not look for a face. */
class CalCapture(private val provider: ProcessCameraProvider, val preview: PreviewView) : Source {
    @Volatile var latest: CalObs? = null
    @Volatile var modeSig = ""
    private val exec = Executors.newSingleThreadExecutor()
    private lateinit var analysis: ImageAnalysis

    internal fun attach(a: ImageAnalysis) { analysis = a; a.setAnalyzer(exec) { img -> try { onFrame(img) } catch (_: Exception) {} finally { img.close() } } }

    private fun onFrame(img: ImageProxy) {
        val plane = img.planes[0]; val rot = img.imageInfo.rotationDegrees
        val l = PdVision.Luma(plane.buffer, img.width, img.height, plane.rowStride, plane.pixelStride, rot)
        // Same signature the PD capture writes, so a saved calibration matches the PD mode exactly.
        modeSig = "front|${img.width}x${img.height}|1.0|0"
        val q = PdVision.findCard(l, (l.w * 0.06).toInt(), (l.h * 0.10).toInt(), (l.w * 0.94).toInt(), (l.h * 0.94).toInt())
        val t = nowMs()
        if (q == null || q.corners.size != 4) { latest = CalObs(t, 0.0, 0.0, 0.0, 0.0, l.w, l.h); return }
        val c = q.corners
        val e = DoubleArray(4) { hypot(c[(it + 1) % 4][0] - c[it][0], c[(it + 1) % 4][1] - c[it][1]) }
        val a = (e[0] + e[2]) / 2; val b = (e[1] + e[3]) / 2
        val width = maxOf(a, b)
        // The card must be held long side across: reject a card that is clearly upright or not a card shape.
        val ratio = width / minOf(a, b).coerceAtLeast(1.0)
        val horizontal = if (a >= b) Math.abs(c[1][1] - c[0][1]) < 0.35 * e[0] else Math.abs(c[2][1] - c[1][1]) < 0.35 * e[1]
        val ok = ratio in 1.35..1.75 && horizontal
        latest = CalObs(t, if (ok) width else 0.0, c.sumOf { it[0] } / 4, c.sumOf { it[1] } / 4, if (ok) q.conf else 0.0, l.w, l.h)
    }

    override fun stop() {
        try { analysis.clearAnalyzer() } catch (_: Exception) {}
        try { ContextCompat.getMainExecutor(CamSource.appCtx).execute { try { provider.unbindAll() } catch (_: Exception) {} } } catch (_: Exception) {}
        exec.shutdown(); latest = null
    }

    companion object {
        fun open(onReady: (CalCapture) -> Unit, onError: (String) -> Unit) {
            val lo = CamSource.owner ?: return onError("Camera is not ready")
            val fut = ProcessCameraProvider.getInstance(CamSource.appCtx)
            fut.addListener({
                try {
                    val provider = fut.get(); provider.unbindAll()
                    if (!provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) return@addListener onError("This phone has no selfie camera")
                    val pv = PreviewView(CamSource.appCtx).also { it.scaleType = PreviewView.ScaleType.FIT_CENTER; it.implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
                    val preview = Preview.Builder().build().also { it.setSurfaceProvider(pv.surfaceProvider) }
                    val rs = ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
                    val a = ImageAnalysis.Builder().setResolutionSelector(rs).setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    provider.bindToLifecycle(lo, CameraSelector.DEFAULT_FRONT_CAMERA, preview, a)
                    val cap = CalCapture(provider, pv); cap.attach(a); onReady(cap)
                } catch (e: Exception) { onError(if (e is SecurityException) "Permission was refused" else e.message ?: "Camera not available") }
            }, ContextCompat.getMainExecutor(CamSource.appCtx))
        }
    }
}
