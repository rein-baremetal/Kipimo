package app.kipimo.sensors

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Range
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import app.kipimo.core.Dsp
import app.kipimo.core.Probe
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** All times are SystemClock.elapsedRealtime() in milliseconds so every source shares one clock. */
fun nowMs(): Double = SystemClock.elapsedRealtimeNanos() / 1e6

interface Source { fun stop() }

class SensorError(msg: String) : Exception(msg)

// ---------------- motion ----------------
class ImuSource(private val sm: SensorManager, private val accel: Sensor, private val gyroS: Sensor?) : Source, SensorEventListener {
    val ts = ArrayList<Double>(); val ax = ArrayList<Double>(); val ay = ArrayList<Double>(); val az = ArrayList<Double>()
    val gx = ArrayList<Double>(); val gy = ArrayList<Double>(); val gz = ArrayList<Double>()
    @Volatile var hasGyro = false
    private var lastG = DoubleArray(3)
    private val lock = Any()
    private val thread = HandlerThread("kipimo-imu").also { it.start() }

    fun start() {
        val h = Handler(thread.looper)
        sm.registerListener(this, accel, SensorManager.SENSOR_DELAY_FASTEST, h)
        if (gyroS != null) { sm.registerListener(this, gyroS, SensorManager.SENSOR_DELAY_FASTEST, h); hasGyro = true }
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (e.sensor.type == Sensor.TYPE_GYROSCOPE) { lastG = doubleArrayOf(Math.toDegrees(e.values[0].toDouble()), Math.toDegrees(e.values[1].toDouble()), Math.toDegrees(e.values[2].toDouble())); return }
        synchronized(lock) {
            ts.add(e.timestamp / 1e6); ax.add(e.values[0].toDouble()); ay.add(e.values[1].toDouble()); az.add(e.values[2].toDouble())
            gx.add(lastG[0]); gy.add(lastG[1]); gz.add(lastG[2])
        }
    }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    /** Copy of the buffers. */
    fun snapshot(): Snap = synchronized(lock) { Snap(ts.toDoubleArray(), ax.toDoubleArray(), ay.toDoubleArray(), az.toDoubleArray(), gx.toDoubleArray(), gy.toDoubleArray(), gz.toDoubleArray(), hasGyro) }
    fun size(): Int = synchronized(lock) { ts.size }
    fun clear() = synchronized(lock) { ts.clear(); ax.clear(); ay.clear(); az.clear(); gx.clear(); gy.clear(); gz.clear() }
    override fun stop() { sm.unregisterListener(this); thread.quitSafely() }

    class Snap(val ts: DoubleArray, val ax: DoubleArray, val ay: DoubleArray, val az: DoubleArray, val gx: DoubleArray, val gy: DoubleArray, val gz: DoubleArray, val gyro: Boolean)

    companion object {
        fun open(ctx: Context): ImuSource {
            val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
            val a = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: throw SensorError("No motion sensor on this phone")
            val s = ImuSource(sm, a, sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE))
            s.start()
            return s
        }
    }
}

// ---------------- microphone ----------------
class MicSource(val sr: Int) : Source {
    private val env = ArrayList<Dsp.Env>()
    private val lock = Any()
    @Volatile private var alive = true
    private var rec: AudioRecord? = null
    private var th: Thread? = null
    private val ring = FloatArray(8192)
    private var ringPos = 0
    private val ringLock = Any()

    @SuppressLint("MissingPermission")
    fun start(): MicSource {
        val min = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) throw SensorError("Microphone not available")
        // UNPROCESSED avoids gain control and noise suppression. Fall back to MIC where a phone does not offer it.
        val size = max(min, sr / 2)
        val use: AudioRecord = try {
            val r = AudioRecord(MediaRecorder.AudioSource.UNPROCESSED, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
            if (r.state == AudioRecord.STATE_INITIALIZED) r else { r.release(); AudioRecord(MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size) }
        } catch (e: Exception) {
            AudioRecord(MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
        }
        if (use.state != AudioRecord.STATE_INITIALIZED) { use.release(); throw SensorError("Another app is using the microphone") }
        rec = use
        use.startRecording()
        val frame = max(256, sr / 62)           // about 16 ms like the prototype
        th = Thread {
            val buf = ShortArray(frame)
            while (alive) {
                val n = use.read(buf, 0, frame)
                if (n <= 0) continue
                var s = 0.0; var pk = 0.0
                synchronized(ringLock) {
                    for (i in 0 until n) {
                        val f = buf[i] / 32768.0
                        s += f * f; val a = abs(f); if (a > pk) pk = a
                        ring[ringPos] = f.toFloat(); ringPos = (ringPos + 1) % ring.size
                    }
                }
                synchronized(lock) { env.add(Dsp.Env(nowMs(), sqrt(s / n), if (pk >= 0.98) 1 else 0)); if (env.size > 20000) env.subList(0, 5000).clear() }
            }
        }.also { it.isDaemon = true; it.name = "kipimo-mic"; it.start() }
        return this
    }

    fun last(): Dsp.Env? = synchronized(lock) { env.lastOrNull() }
    fun slice(from: Double, to: Double? = null): List<Dsp.Env> = synchronized(lock) { env.filter { it.t >= from && (to == null || it.t <= to) } }
    fun clipShare(from: Double): Double = synchronized(lock) {
        var n = 0; var c = 0
        var i = env.size - 1
        while (i >= 0 && env[i].t >= from) { n++; c += env[i].c; i-- }
        if (n > 0) c.toDouble() / n else 0.0
    }
    /** Most recent n samples for spectrum analysis. */
    fun recent(n: Int): FloatArray = synchronized(ringLock) { FloatArray(n) { ring[(ringPos - n + it + ring.size * 2) % ring.size] } }
    override fun stop() { alive = false; try { rec?.stop() } catch (_: Exception) {}; rec?.release(); rec = null }
}

// ---------------- camera ----------------
class CamFrame(val t: Double, val r: Double, val g: Double, val b: Double, val clip: Double)
class CamInfo { @Volatile var torch = false; @Volatile var ae = false; @Volatile var awb = false; @Volatile var w = 0; @Volatile var h = 0; @Volatile var maxFps = 0 }

@OptIn(ExperimentalCamera2Interop::class)
class CamSource(private val provider: ProcessCameraProvider, private val camera: Camera, val info: CamInfo, private val pupilMode: Boolean = false) : Source {
    private val frames = ArrayList<CamFrame>()
    private val pframes = ArrayList<app.kipimo.core.PF>()
    private val lock = Any()
    @Volatile var seq = 0
    private val exec = Executors.newSingleThreadExecutor()
    private lateinit var analysis: ImageAnalysis

    internal fun attach(a: ImageAnalysis) {
        analysis = a
        a.setAnalyzer(exec) { img -> onFrame(img) }
    }

    private fun onFrame(img: ImageProxy) {
        try {
            if (pupilMode) { onPupilFrame(img); return }
            val plane = img.planes[0]
            val buf = plane.buffer
            val rowStride = plane.rowStride; val px = plane.pixelStride
            val w = img.width; val h = img.height
            val x0 = (w * 0.2).toInt(); val x1 = (w * 0.8).toInt(); val y0 = (h * 0.2).toInt(); val y1 = (h * 0.8).toInt()
            val sx = max(1, (x1 - x0) / 24); val sy = max(1, (y1 - y0) / 18)
            var r = 0.0; var g = 0.0; var b = 0.0; var n = 0; var cl = 0
            var y = y0
            while (y < y1) {
                var x = x0
                while (x < x1) {
                    val i = y * rowStride + x * px
                    val R = buf.get(i).toInt() and 0xFF; val G = buf.get(i + 1).toInt() and 0xFF; val B = buf.get(i + 2).toInt() and 0xFF
                    r += R; g += G; b += B; n++
                    if (R >= 250 || G >= 250 || B >= 250) cl++
                    x += sx
                }
                y += sy
            }
            if (n > 0) synchronized(lock) {
                frames.add(CamFrame(nowMs(), r / n, g / n, b / n, cl.toDouble() / n)); seq++
                if (frames.size > 900) frames.subList(0, 300).clear()
                if (info.w == 0) { info.w = w; info.h = h }
            }
        } catch (_: Exception) {
        } finally { img.close() }
    }

    /** Pupil mode: luma of the eye region, then segmentation, entirely on the phone. */
    private fun onPupilFrame(img: ImageProxy) {
        val plane = img.planes[0]; val buf = plane.buffer; val rs = plane.rowStride; val px = plane.pixelStride
        val w = img.width; val h = img.height
        val x0 = app.kipimo.core.Pupil.gridX0(w); val y0 = app.kipimo.core.Pupil.gridY0(h); val gw = app.kipimo.core.Pupil.gridW(w); val gh = app.kipimo.core.Pupil.gridH(h)
        val st = app.kipimo.core.Pupil.STEP
        val g = IntArray(gw * gh)
        for (j in 0 until gh) for (i in 0 until gw) {
            val o = (y0 + j * st) * rs + (x0 + i * st) * px
            val r = buf.get(o).toInt() and 0xFF; val gr = buf.get(o + 1).toInt() and 0xFF; val b = buf.get(o + 2).toInt() and 0xFF
            g[j * gw + i] = (r * 77 + gr * 150 + b * 29) shr 8
        }
        val sg = app.kipimo.core.Pupil.segmentGrid(g, gw, gh)
        synchronized(lock) {
            pframes.add(app.kipimo.core.PF(nowMs(), sg.d, sg.lum, sg.ok)); seq++
            if (pframes.size > 600) pframes.subList(0, 200).clear()
            if (info.w == 0) { info.w = w; info.h = h }
        }
    }
    fun pupilFrames(): List<app.kipimo.core.PF> = synchronized(lock) { ArrayList(pframes) }
    fun pupilCount(): Int = synchronized(lock) { pframes.size }

    /** Switches the torch on and returns the time of the command on the frame clock. The analysis finds the real onset in the frames. */
    fun flash(): Double { val t = nowMs(); try { camera.cameraControl.enableTorch(true) } catch (_: Exception) {}; return t }

    fun frames(): List<CamFrame> = synchronized(lock) { ArrayList(frames) }
    fun last(n: Int): List<CamFrame> = synchronized(lock) { frames.takeLast(n) }
    fun count(): Int = synchronized(lock) { frames.size }

    /** Freeze exposure and white balance where the hardware allows it. */
    fun lock(): CamInfo {
        try {
            val c2 = Camera2CameraInfo.from(camera.cameraInfo)
            val aeOk = c2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true
            val awbOk = c2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true
            val b = androidx.camera.camera2.interop.CaptureRequestOptions.Builder()
            if (aeOk) b.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
            if (awbOk) b.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
            if (aeOk || awbOk) { Camera2CameraControl.from(camera.cameraControl).addCaptureRequestOptions(b.build()); info.ae = aeOk; info.awb = awbOk }
        } catch (_: Exception) {}
        return info
    }

    override fun stop() {
        try { camera.cameraControl.enableTorch(false) } catch (_: Exception) {}
        try { analysis.clearAnalyzer() } catch (_: Exception) {}
        try { ContextCompat.getMainExecutor(appCtx).execute { try { provider.unbindAll() } catch (_: Exception) {} } } catch (_: Exception) {}
        exec.shutdown()
    }

    companion object {
        lateinit var appCtx: Context
        var owner: LifecycleOwner? = null

        /** Must be called on any thread; callbacks arrive on the main thread. */
        @SuppressLint("UnsafeOptInUsageError")
        fun open(fps: Int, big: Boolean, onReady: (CamSource) -> Unit, onError: (String) -> Unit, torch: Boolean = true, pupil: Boolean = false) {
            val lo = owner ?: return onError("Camera is not ready")
            val fut = ProcessCameraProvider.getInstance(appCtx)
            fut.addListener({
                try {
                    val provider = fut.get()
                    provider.unbindAll()
                    val ib = ImageAnalysis.Builder()
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setTargetResolution(if (big) Size(640, 480) else Size(320, 240))
                    Camera2Interop.Extender(ib).setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(fps, fps))
                    val analysis = ib.build()
                    val cam = provider.bindToLifecycle(lo, CameraSelector.DEFAULT_BACK_CAMERA, analysis)
                    val info = CamInfo()
                    info.torch = cam.cameraInfo.hasFlashUnit()
                    if (info.torch && torch) cam.cameraControl.enableTorch(true)
                    val src = CamSource(provider, cam, info, pupil)
                    src.attach(analysis)
                    onReady(src)
                } catch (e: Exception) { onError(if (e is SecurityException) "Permission was refused" else e.message ?: "Camera not available") }
            }, ContextCompat.getMainExecutor(appCtx))
        }
    }
}

// ---------------- probe ----------------
object Probes {
    /** Measures what this phone really delivers and suggests a tier. Calls back on the main thread. */
    fun run(ctx: Context, onDone: (Probe) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        var camOk = false; var torch = false; var ae = false; var awb = false; var fps = 0.0; var w = 0; var h = 0
        var accelOk = false; var accelHz = 0; var gyro = false; var micOk = false; var floorDb = 0
        val err = StringBuilder()
        fun finish() {
            val full = camOk && ae && awb
            val tier = if (!camOk) "entry" else if (full && fps >= 50) "high" else if ((full && fps >= 24) || ((ae || awb) && fps >= 24)) "mid" else "entry"
            onDone(Probe(System.currentTimeMillis(), camOk, torch, ae, awb, Math.round(fps * 10) / 10.0, w, h, accelOk, accelHz, gyro, micOk, floorDb, tier, err.toString()))
        }
        fun mic() {
            try {
                val m = MicSource(16000).start()
                main.postDelayed({
                    val st = Dsp.envStats(m.slice(0.0)); micOk = true; floorDb = Math.round(st.floorDb).toInt(); m.stop(); finish()
                }, 900)
            } catch (e: Exception) { err.append("Microphone: ").append(e.message).append(". "); finish() }
        }
        fun imu() {
            try {
                val s = ImuSource.open(ctx)
                main.postDelayed({
                    val sn = s.snapshot(); val tm = Dsp.timing(sn.ts, 50.0)
                    accelOk = true; accelHz = Math.round(tm.hz).toInt(); gyro = sn.gyro; s.stop(); mic()
                }, 1600)
            } catch (e: Exception) { err.append("Motion sensor: ").append(e.message).append(". "); mic() }
        }
        CamSource.open(30, false, { c ->
            main.postDelayed({
                c.lock(); val tm = Dsp.timing(c.frames().map { it.t }.toDoubleArray(), 30.0)
                camOk = true; torch = c.info.torch; ae = c.info.ae; awb = c.info.awb; fps = if (tm.hz.isFinite()) tm.hz else 0.0; w = c.info.w; h = c.info.h
                c.stop(); imu()
            }, 1600)
        }, { e -> err.append("Camera: ").append(e).append(". "); imu() })
    }
}
