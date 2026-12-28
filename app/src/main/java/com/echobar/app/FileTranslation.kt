package com.echobar.app

import android.app.*
import android.content.Intent
import android.media.*
import android.net.Uri
import android.os.*
import android.widget.Toast
import androidx.core.app.NotificationCompat
import java.nio.ByteOrder
import java.util.concurrent.Executors

class FileTranslation : Service() {
    companion object {
        @Volatile var busy = false
        @Volatile var progress = ""
    }

    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var cancel = false
    private val ui = Handler(Looper.getMainLooper())
    private var last = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "cancel") {
            cancel = true
            return START_NOT_STICKY
        }
        if (busy) return START_NOT_STICKY
        val uri =
            intent?.data
                ?: run {
                    stopSelf()
                    return START_NOT_STICKY
                }
        busy = true
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26)
            manager.createNotificationChannel(
                NotificationChannel("file", "文件翻译", NotificationManager.IMPORTANCE_LOW)
            )
        val stop =
            PendingIntent.getService(
                this,
                22,
                Intent(this, javaClass).setAction("cancel"),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val note =
            NotificationCompat.Builder(this, "file")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("声幕 · 文件翻译")
                .addAction(0, "停止", stop)
                .setOngoing(true)
        progress = "读取音轨…"
        startForeground(301, note.setContentText(progress).build())
        val local = AppPrefs.engineMode(this) != AppPrefs.ENGINE_GEMINI
        val sink = TranslationSession(applicationContext, "file", true, {}, {}, {})
        worker.execute {
            var message = ""
            try {
                AudioPipeline(applicationContext, local, AppPrefs.pace(this), 0, sink) {}
                    .use { pipe ->
                        decode(uri, pipe) { pct ->
                            if (SystemClock.elapsedRealtime() - last > 900) {
                                last = SystemClock.elapsedRealtime()
                                progress = "文件 $pct% · 已存 ${sink.saved} 句"
                                manager.notify(301, note.setContentText(progress).build())
                            }
                        }
                    }
            } catch (e: Throwable) {
                message = "音轨处理失败 · ${e.javaClass.simpleName}"
            } finally {
                sink.drain()
                ui.post {
                    progress =
                        message.ifEmpty {
                            (if (cancel) "已中止" else "文件完成") +
                                " · 已存 ${sink.saved} 句，异常 ${sink.failures} 次，请查看翻译历史"
                        }
                    Toast.makeText(this, progress, Toast.LENGTH_LONG).show()
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun decode(uri: Uri, sink: AudioPipeline, report: (Long) -> Unit) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(this, uri, null)
            val index =
                (0 until extractor.trackCount).first {
                    extractor
                        .getTrackFormat(it)
                        .getString(MediaFormat.KEY_MIME)
                        ?.startsWith("audio/") == true
                }
            extractor.selectTrack(index)
            val format = extractor.getTrackFormat(index)
            val duration =
                if (format.containsKey(MediaFormat.KEY_DURATION))
                    format.getLong(MediaFormat.KEY_DURATION)
                else 0
            val decoder =
                MediaCodec.createDecoderByType(
                    requireNotNull(format.getString(MediaFormat.KEY_MIME))
                )
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            var done = false
            val info = MediaCodec.BufferInfo()
            var phase = 0L
            val frame = ByteArray(640)
            var cursor = 0
            var first = true
            while (!cancel) {
                if (!done) {
                    val slot = decoder.dequeueInputBuffer(10000)
                    if (slot >= 0) {
                        val input = decoder.getInputBuffer(slot)!!
                        input.clear()
                        val size = extractor.readSampleData(input, 0)
                        done = size < 0
                        decoder.queueInputBuffer(
                            slot,
                            0,
                            maxOf(size, 0),
                            maxOf(0L, extractor.sampleTime),
                            if (done) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0,
                        )
                        if (!done) extractor.advance()
                    }
                }
                val out = decoder.dequeueOutputBuffer(info, 10000)
                if (out < 0) continue
                try {
                    if (info.size > 0) {
                        val fmt = decoder.outputFormat
                        val rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        val channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        require(rate > 0 && channels in 1..16)
                        val floatPcm =
                            fmt.containsKey("pcm-encoding") &&
                                fmt.getInteger("pcm-encoding") == AudioFormat.ENCODING_PCM_FLOAT
                        val b = decoder.getOutputBuffer(out)!!.order(ByteOrder.LITTLE_ENDIAN)
                        b.position(info.offset)
                        b.limit(info.offset + info.size)
                        if (first) {
                            sink.offset(maxOf(0, info.presentationTimeUs / 1000))
                            first = false
                        }
                        while (b.remaining() >= channels * (if (floatPcm) 4 else 2)) {
                            var sample = 0
                            repeat(channels) {
                                sample +=
                                    if (floatPcm) (b.float.coerceIn(-1f, 1f) * 32767).toInt()
                                    else b.short.toInt()
                            }
                            sample /= channels
                            phase += 16000
                            while (phase >= rate) {
                                phase -= rate
                                frame[cursor++] = sample.toByte()
                                frame[cursor++] = (sample shr 8).toByte()
                                if (cursor == frame.size) {
                                    sink.feed(frame, cursor)
                                    cursor = 0
                                }
                            }
                        }
                        if (duration > 0)
                            report((info.presentationTimeUs * 100 / duration).coerceIn(0, 100))
                    }
                } finally {
                    decoder.releaseOutputBuffer(out, false)
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            if (cursor > 0) sink.feed(frame, cursor)
        } finally {
            codec?.release()
            extractor.release()
        }
    }

    override fun onDestroy() {
        cancel = true
        busy = false
        worker.shutdown()
        super.onDestroy()
    }
}
