package app.kipimo.sensors

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.PointF
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.media.FaceDetector
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import app.kipimo.core.Pd
import app.kipimo.core.PdCal
import app.kipimo.core.PdVision
import java.util.concurrent.Executors
import kotlin.math.hypot
import kotlin.math.max

/** One analysed frame in upright image pixels. Nothing here is an image: only numbers. Frames are processed in memory and dropped. */
class Obs(val t: Double, val eyeR: DoubleArray, val eyeL: DoubleArray, val irisR: Double, val irisL: Double, val arc: Double, val card: List<DoubleArray>?, val cardConf: Double,
          val light: Double, val sharp: Double, val motion: Double, val screen: Double, val gates: Int, val eyesOk: Boolean, val eyesDist: Double, val w: Int, val h: Int)

/**
 * Front-camera capture for pupillary distance. Face search uses the platform FaceDetector on a small greyscale copy; the eyes are then found by a
 * limbus ring fit and tracked. Experimental: it has not been validated on real faces, and the engine refuses whatever it cannot trust.
 */
@OptIn(ExperimentalCamera2Interop::class)
class PdCapture(private val provider: ProcessCameraProvider, private val camera: Camera, val preview: PreviewView) : Source {
    @Volatile var latest: Obs? = null
    @Volatile var cam: Pd.Cam? = null
    @Volatile var modeSig = ""
    private val exec = Executors.newSingleThreadExecutor()
    private lateinit var analysis: ImageAnalysis
    private var seedR: DoubleArray? = null; private var seedL: DoubleArray? = null; private var ed = 0.0; private var misses = 0; private var frameNo = 0
    private val bright = ArrayList<Double>(); private var prevMid: DoubleArray? = null; private var aeLocked = false

    internal fun attach(a: ImageAnalysis) { analysis = a; a.setAnalyzer(exec) { img -> try { onFrame(img) } catch (_: Exception) {} finally { img.close() } } }

    @SuppressLint("UnsafeOptInUsageError")
    private fun buildCam(img: ImageProxy, w: Int, h: Int) {
        val c2 = Camera2CameraInfo.from(camera.cameraInfo)
        val intr = c2.getCameraCharacteristic(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
        val active = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)
        val fl = c2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        val phys = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val sw = img.width.toDouble()
        val c = Pd.Cam(); c.cx = w / 2.0; c.cy = h / 2.0; c.mirrored = false
        if (intr != null && active != null && intr.size >= 4 && intr[0] > 0) { c.fx = intr[0] * sw / active.width(); c.fy = c.fx; c.focalSource = "intrinsics"; c.trusted = true; c.calibResid = 0.004 }
        else if (fl != null && phys != null && phys.width > 0) { c.fx = fl * sw / phys.width; c.fy = c.fx; c.focalSource = "exif"; c.trusted = false; c.calibResid = 0.01 }
        modeSig = "front|${img.width}x${img.height}|1.0|0"; c.modeSig = modeSig; c.calibModeSig = modeSig
        // A phone calibration made with a card replaces the guessed focal length, unless the device's own numbers are already trusted and the calibration is not better.
        val prof = PdCal.decode(app.kipimo.data.AppStore.state.prefs.pdCal)
        if (PdCal.usable(prof, modeSig, PdCal.today()) && (!c.trusted || prof!!.resid <= 0.004)) {
            c.fx = prof!!.fPx; c.fy = prof.fPx; c.focalSource = "phone_calibration"; c.trusted = true; c.calibResid = max(prof.resid, 0.003)
        } else if (prof != null && prof.modeSig == modeSig && prof.fPx > 0 && !c.trusted) {
            c.fx = prof.fPx; c.fy = prof.fPx; c.focalSource = "phone_calibration"; c.trusted = false; c.calibResid = max(prof.resid, 0.01); c.calibExpired = !PdCal.valid(prof, modeSig, PdCal.today())
        }
        cam = c
    }

    private fun seedFromFaceDetector(l: PdVision.Luma) {
        val sw = 480; val sh = max(2, (l.h * sw / l.w) and 1.inv())
        val bmp = Bitmap.createBitmap(sw, sh, Bitmap.Config.RGB_565)
        val px = IntArray(sw * sh); for (y in 0 until sh) for (x in 0 until sw) { val v = l.at(x * l.w / sw, y * l.h / sh); px[y * sw + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
        bmp.setPixels(px, 0, sw, 0, 0, sw, sh)
        val faces = arrayOfNulls<FaceDetector.Face>(1); val n = FaceDetector(sw, sh, 1).findFaces(bmp, faces); bmp.recycle()
        if (n < 1 || faces[0] == null) return
        val mid = PointF(); faces[0]!!.getMidPoint(mid); val scale = l.w.toDouble() / sw; val dd = faces[0]!!.eyesDistance() * scale
        if (dd < l.w * 0.08) return
        seedR = doubleArrayOf(mid.x * scale - dd / 2, mid.y * scale * (l.h.toDouble() / (sh * scale))); seedL = doubleArrayOf(mid.x * scale + dd / 2, seedR!![1]); ed = dd
    }

    private fun onFrame(img: ImageProxy) {
        val plane = img.planes[0]; val rot = img.imageInfo.rotationDegrees
        val l = PdVision.Luma(plane.buffer, img.width, img.height, plane.rowStride, plane.pixelStride, rot)
        if (cam == null) buildCam(img, l.w, l.h)
        val t = nowMs(); frameNo++
        if (seedR == null && frameNo % 6 == 0) seedFromFaceDetector(l)
        val sr = seedR; val sl = seedL
        if (sr == null || sl == null) { latest = Obs(t, doubleArrayOf(0.0, 0.0), doubleArrayOf(0.0, 0.0), 0.0, 0.0, 0.0, null, 0.0, 0.0, 0.0, 0.0, 0.0, 0, false, 0.0, l.w, l.h); return }
        val rMin = 0.06 * ed; val rMax = 0.13 * ed
        var cr = PdVision.limbus(l, sr[0], sr[1], rMin, rMax); var cl = PdVision.limbus(l, sl[0], sl[1], rMin, rMax)
        if (cr != null) cr = PdVision.limbus(l, cr.cx, cr.cy, rMin, rMax) ?: cr
        if (cl != null) cl = PdVision.limbus(l, cl.cx, cl.cy, rMin, rMax) ?: cl
        val ok = cr != null && cl != null
        if (ok) { seedR = doubleArrayOf(cr!!.cx, cr.cy); seedL = doubleArrayOf(cl!!.cx, cl.cy); ed = hypot(cl.cx - cr.cx, cl.cy - cr.cy); misses = 0 } else if (++misses > 6) { seedR = null; seedL = null }
        val mx = (sr[0] + sl[0]) / 2; val my = (sr[1] + sl[1]) / 2
        val box = PdVision.findCard(l, (mx - 2.4 * ed).toInt().coerceAtLeast(0), (my - 3.4 * ed).toInt().coerceAtLeast(0), (mx + 2.4 * ed).toInt().coerceAtMost(l.w - 1), (my - 0.5 * ed).toInt().coerceAtLeast(1))
        val fx = (mx - 1.6 * ed).toInt().coerceAtLeast(0); val fy = (my - 1.2 * ed).toInt().coerceAtLeast(0)
        val li = PdVision.lighting(l, fx, fy, (3.2 * ed).toInt().coerceAtMost(l.w - fx), (2.4 * ed).toInt().coerceAtMost(l.h - fy), bright)
        bright.add(li.face); if (bright.size > 12) bright.removeAt(0)
        val sharp = PdVision.sharpness(l, (mx - 1.2 * ed).toInt().coerceAtLeast(1), (my - 0.5 * ed).toInt().coerceAtLeast(1), (2.4 * ed).toInt().coerceAtMost(l.w - 2), (ed).toInt().coerceAtMost(l.h - 2))
        val pm = prevMid; val motion = if (pm == null) 0.0 else hypot(mx - pm[0], my - pm[1]); prevMid = doubleArrayOf(mx, my)
        val screen = PdVision.screenScore(l, (mx - 0.8 * ed).toInt().coerceAtLeast(0), (my - 2.0 * ed).toInt().coerceIn(0, l.h - 1), (1.6 * ed).toInt().coerceAtMost(l.w - 1))
        val gates = li.gates or (if (!ok) 0 else 0)
        latest = Obs(t, doubleArrayOf(cr?.cx ?: sr[0], cr?.cy ?: sr[1]), doubleArrayOf(cl?.cx ?: sl[0], cl?.cy ?: sl[1]), (cr?.r ?: 0.0) * 2, (cl?.r ?: 0.0) * 2, minOf(cr?.coverage ?: 0.0, cl?.coverage ?: 0.0) * 2.0,
            box?.corners, box?.conf ?: 0.0, li.score, sharp, motion, screen, gates, ok, ed, l.w, l.h)
        // exposure and white balance stay frozen once the face is found, where the phone allows it
        if (ok && !aeLocked) { aeLocked = true; lockExposure() }
    }

    @SuppressLint("UnsafeOptInUsageError")
    private fun lockExposure() {
        try {
            val c2 = Camera2CameraInfo.from(camera.cameraInfo)
            val ae = c2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true; val awb = c2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true
            val b = CaptureRequestOptions.Builder(); if (ae) b.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true); if (awb) b.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
            if (ae || awb) Camera2CameraControl.from(camera.cameraControl).addCaptureRequestOptions(b.build())
        } catch (_: Exception) {}
    }

    override fun stop() {
        try { analysis.clearAnalyzer() } catch (_: Exception) {}
        try { ContextCompat.getMainExecutor(CamSource.appCtx).execute { try { provider.unbindAll() } catch (_: Exception) {} } } catch (_: Exception) {}
        exec.shutdown(); latest = null
    }

    companion object {
        fun open(onReady: (PdCapture) -> Unit, onError: (String) -> Unit) {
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
                    val c = provider.bindToLifecycle(lo, CameraSelector.DEFAULT_FRONT_CAMERA, preview, a)
                    val cap = PdCapture(provider, c, pv); cap.attach(a); onReady(cap)
                } catch (e: Exception) { onError(if (e is SecurityException) "Permission was refused" else e.message ?: "Camera not available") }
            }, ContextCompat.getMainExecutor(CamSource.appCtx))
        }
    }
}
