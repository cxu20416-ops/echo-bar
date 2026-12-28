package com.echobar.app

import android.app.*
import android.content.*
import android.content.res.Configuration
import android.media.*
import android.media.projection.*
import android.os.*
import android.provider.Settings
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.core.content.IntentCompat
import java.util.concurrent.Executors

class CaptureService : Service() {
    companion object {
        const val ACTION_START = "com.echobar.app.action.START"
        const val ACTION_STOP = "com.echobar.app.action.STOP"
        const val ACTION_REFRESH_STYLE = "com.echobar.app.action.REFRESH_STYLE"
        const val ACTION_UNLOCK = "com.echobar.app.action.UNLOCK"
        const val ACTION_PAUSE = "com.echobar.app.action.PAUSE"
        const val EXTRA_PROJECTION_CODE = "projection_code"
        const val EXTRA_PROJECTION_DATA = "projection_data"
        @Volatile
        var isRunning = false
            private set

        var statusListener: ((Boolean, String) -> Unit)? = null
        var historyVisible = false
            set(value) {
                field = value
                visibility?.invoke(value)
            }

        private var visibility: ((Boolean) -> Unit)? = null
        var state = "未运行"
            private set
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var overlay: CaptionOverlay? = null
    private var session: TranslationSession? = null
    private var projection: MediaProjection? = null
    private var speech: SystemSpeech? = null
    private var pipe: Array<ParcelFileDescriptor>? = null
    private var engine = ""
    private var internal = false
    private var started = 0L
    private var errors = 0
    private var device = ""
    @Volatile private var record: AudioRecord? = null
    @Volatile
    var paused = false
        private set

    @Volatile private var finished = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            when (intent?.action) {
                ACTION_START -> if (!isRunning) start(intent)
                ACTION_STOP -> stopSelf()
                ACTION_PAUSE -> toggle()
                ACTION_UNLOCK,
                ACTION_REFRESH_STYLE -> {
                    if (intent.action == ACTION_UNLOCK) AppPrefs.setOverlayLocked(this, false)
                    overlay?.applyOverlayModeAndStyle()
                }
                else -> stopSelf()
            }
            if (!isRunning) stopSelf()
        } catch (e: Exception) {
            fail("启动失败，请检查权限及音源 · " + e.javaClass.simpleName)
        }
        return START_NOT_STICKY
    }

    private fun start(intent: Intent) {
        engine = AppPrefs.engineMode(this)
        internal = AppPrefs.audioSource(this) == AppPrefs.SOURCE_INTERNAL
        if (!Settings.canDrawOverlays(this)) return fail("请先授权悬浮窗")
        if (
            checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
        )
            return fail("缺少录音权限")
        if (engine == AppPrefs.ENGINE_FREE_SYSTEM && !SpeechRecognizer.isRecognitionAvailable(this))
            return fail("没有系统识别服务，请选本地西语或 Gemini")
        if (engine == AppPrefs.ENGINE_GEMINI && AppPrefs.geminiApiKey(this).isBlank())
            return fail("请填写 Gemini Key")
        NotificationBar(this).show(internal, if (internal) "系统内录" else "麦克风")
        if (internal) {
            val data =
                IntentCompat.getParcelableExtra(intent, EXTRA_PROJECTION_DATA, Intent::class.java)
            if (data == null || Build.VERSION.SDK_INT < 29) return fail("内录未获授权，已停止")
            projection =
                getSystemService(MediaProjectionManager::class.java)
                    .getMediaProjection(
                        intent.getIntExtra(EXTRA_PROJECTION_CODE, Activity.RESULT_CANCELED),
                        data,
                    ) ?: return fail("无法获取内录授权")
            projection!!.registerCallback(
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        if (!finished) stopSelf()
                    }
                },
                main,
            )
        }
        isRunning = true
        Metrics.latency.set(0)
        started = SystemClock.elapsedRealtime()
        overlay =
            CaptionOverlay(this, { stopSelf() }, ::toggle).also { it.applyOverlayModeAndStyle() }
        visibility = { overlay?.hide(it) }
        val mode = if (internal) "internal" else "mic"
        session =
            TranslationSession(
                applicationContext,
                mode,
                false,
                { msg ->
                    if (!finished) {
                        update(msg)
                        if (engine == AppPrefs.ENGINE_GEMINI && ++errors >= 4) fail("连续四次翻译失败，已停止")
                    }
                },
                { if (!finished && !paused) overlay?.draft(it) },
                { line ->
                    if (!finished && !paused) {
                        if (line.error == null) errors = 0
                        overlay?.present(line)
                        update(line.error ?: "${line.provider} · ${Metrics.latency.get()} ms")
                    }
                },
            )
        resumeInput()
    }

    private fun update(message: String) {
        if (finished) return
        state = if (paused) "已暂停" else message
        overlay?.status(state)
        statusListener?.invoke(true, if (device.isBlank()) state else "$state · $device")
    }

    private fun fail(msg: String) {
        if (!finished) Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        stopSelf()
    }

    private fun toggle() {
        if (finished || !isRunning) return
        paused = !paused
        if (paused) {
            stopInput()
            update("已暂停")
        } else resumeInput()
    }

    @Volatile private var generation = 0

    private fun preferBluetooth(recorder: AudioRecord) {
        if (internal || !AppPrefs.sp(this).getBoolean("bluetooth", false)) return
        val audio = getSystemService(AudioManager::class.java)
        // The system can decline a preference. Always report the actual route.
        try {
            audio
                .getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
                }
                ?.let { recorder.setPreferredDevice(it) }
        } catch (_: SecurityException) {
            // Keep the default input if the device restricts route selection.
        }
    }

    private fun resumeInput() {
        val token = ++generation
        val sink = session ?: return
        val system = engine == AppPrefs.ENGINE_FREE_SYSTEM
        update("准备识别…")
        if (system) {
            if (internal) pipe = ParcelFileDescriptor.createPipe()
            speech = SystemSpeech(this, sink, started, pipe?.get(0), ::update, ::fail)
            speech!!.listen()
            if (!internal) return
        }
        val write = pipe?.get(1)
        worker.execute {
            try {
                val local = engine == AppPrefs.LOCAL
                if (local) SpanishModel.open(applicationContext)
                if (token != generation) return@execute
                val recorder = Recorder.open(projection)
                try {
                    record = recorder
                    if (token != generation) return@execute
                    preferBluetooth(recorder)
                    recorder.startRecording()
                    check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                    main.post {
                        if (token == generation) {
                            device =
                                if (internal) "内录"
                                else if (Build.VERSION.SDK_INT >= 24)
                                    recorder.routedDevice?.productName?.toString() ?: "麦克风"
                                else "麦克风"
                            update("聆听中")
                        }
                    }
                    val pipeline =
                        if (system) null
                        else
                            AudioPipeline(
                                applicationContext,
                                local,
                                AppPrefs.pace(this),
                                SystemClock.elapsedRealtime() - started,
                                sink,
                            ) { level ->
                                if (!AppPrefs.low(this))
                                    main.post {
                                        if (generation == token && errors == 0)
                                            update(
                                                "▏" +
                                                    "▆".repeat(level) +
                                                    if (Metrics.latency.get() > 0)
                                                        " · ${Metrics.latency.get()} ms"
                                                    else " · 聆听中"
                                            )
                                    }
                            }
                    val output = write?.let { ParcelFileDescriptor.AutoCloseOutputStream(it) }
                    pipeline.use {
                        val frame = ByteArray(640)
                        while (generation == token) {
                            val n = recorder.read(frame, 0, frame.size)
                            if (n < 0) error("采集器失去连接")
                            if (n > 0) {
                                if (output != null) output.write(frame, 0, n)
                                else pipeline!!.feed(frame, n)
                            }
                        }
                    }
                } finally {
                    record = null
                    recorder.release()
                }
            } catch (e: Throwable) {
                main.post { if (token == generation) fail("采集失败 · " + e.javaClass.simpleName) }
            }
        }
    }

    private fun stopInput() {
        generation++
        speech?.close()
        speech = null
        runCatching { record?.stop() }
        pipe?.forEach { runCatching { it.close() } }
        pipe = null
    }

    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config)
        overlay?.resize()
    }

    override fun onDestroy() {
        finished = true
        stopInput()
        projection?.stop()
        visibility = null
        overlay?.close()
        worker.execute { session?.drain() }
        worker.shutdown()
        isRunning = false
        state = "已停止"
        statusListener?.invoke(false, state)
        super.onDestroy()
    }
}

object Recorder {
    @android.annotation.SuppressLint("MissingPermission")
    fun open(projection: MediaProjection?): AudioRecord {
        val fmt =
            AudioFormat.Builder()
                .setSampleRate(16000)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()
        val builder =
            AudioRecord.Builder()
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(
                    maxOf(
                        16000,
                        AudioRecord.getMinBufferSize(
                            16000,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                        ) * 2,
                    )
                )
        if (projection != null && Build.VERSION.SDK_INT >= 29) {
            builder.setAudioPlaybackCaptureConfig(
                AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
            )
        } else builder.setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        return builder.build()
    }
}
