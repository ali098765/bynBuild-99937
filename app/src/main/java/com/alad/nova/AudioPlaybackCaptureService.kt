package com.alad.nova

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.util.Base64
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Captures eligible playback audio from other apps (Android 10+) after explicit system consent. */
class AudioPlaybackCaptureService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var recorder: AudioRecord? = null
    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT < 29) {
            sendStatus("التقاط صوت التطبيقات يحتاج Android 10 أو أحدث")
            stopSelf()
            return START_NOT_STICKY
        }
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val resultData = intent?.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        val apiKey = intent?.getStringExtra(EXTRA_API_KEY).orEmpty()
        val dialect = intent?.getStringExtra(EXTRA_DIALECT) ?: "ar"
        val sourceLanguage = intent?.getStringExtra(EXTRA_SOURCE_LANGUAGE) ?: "en-US"
        val mode = intent?.getStringExtra(EXTRA_MODE) ?: "Balanced"
        val sensitivity = intent?.getFloatExtra(EXTRA_SENSITIVITY, 0.65f) ?: 0.65f
        val noise = intent?.getFloatExtra(EXTRA_NOISE, 0.35f) ?: 0.35f
        if (resultData == null || resultCode == 0 || apiKey.isBlank()) {
            sendStatus("أدخل مفتاح Gemini واسمح بالتقاط الشاشة/الصوت أولاً")
            stopSelf()
            return START_NOT_STICKY
        }

        startCaptureForeground()
        serviceScope.launch {
            try {
                val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                projection = manager.getMediaProjection(resultCode, resultData)
                val activeProjection = projection ?: throw IllegalStateException("تعذر بدء جلسة التقاط صوت النظام")
                projectionCallback = object : MediaProjection.Callback() {
                    override fun onStop() {
                        sendStatus("تم إيقاف إذن التقاط صوت التطبيقات من النظام")
                        stopSelf()
                    }
                }
                activeProjection.registerCallback(projectionCallback!!, Handler(Looper.getMainLooper()))
                captureLoop(apiKey, dialect, sourceLanguage, mode, sensitivity, noise)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                sendStatus("توقف التقاط صوت التطبيقات: ${error.message ?: "خطأ غير معروف"}")
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startCaptureForeground() {
        val channelId = "alad_audio_capture"
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(channelId, "ALAD audio capture", NotificationManager.IMPORTANCE_LOW))
        }
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("ALAD Nova")
            .setContentText("يلتقط الصوت المسموح من التطبيقات لترجمته")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private suspend fun captureLoop(apiKey: String, dialect: String, sourceLanguage: String, mode: String, sensitivity: Float, noise: Float) {
        val chunkSeconds = when (mode) { "Fast" -> 3; "Accurate" -> 8; else -> 5 }
        val chunkBytes = SAMPLE_RATE * 2 * chunkSeconds
        val projectionInstance = projection ?: error("MediaProjection unavailable")
        val config = AudioPlaybackCaptureConfiguration.Builder(projectionInstance)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufferSize = max(minBuffer * 2, SAMPLE_RATE * 2)
        val audioRecord = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferSize)
            .setAudioPlaybackCaptureConfig(config)
            .build()
        if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
            audioRecord.release()
            error("تعذر تهيئة AudioRecord")
        }
        recorder = audioRecord
        val chunks = Channel<ByteArray>(capacity = 5)
        val worker = serviceScope.launch {
            for (wav in chunks) {
                val result = requestGeminiAudioTranslation(wav, apiKey, dialect, sourceLanguage)
                if (result != null) {
                    val update = Intent(ACTION_UPDATE).setPackage(packageName)
                        .putExtra(EXTRA_TRANSCRIPT, result.first)
                        .putExtra(EXTRA_TRANSLATION, result.second)
                    sendBroadcast(update)
                } else {
                    sendStatus("لم تصل نتيجة من Gemini؛ تحقق من المفتاح والإنترنت")
                }
            }
        }

        try {
            audioRecord.startRecording()
            sendStatus("يتم التقاط صوت التطبيقات المتاح…")
            val readBuffer = ShortArray(4096)
            val chunkStream = ByteArrayOutputStream(chunkBytes)
            var hasSignal = false
            while (serviceScope.coroutineContext[kotlinx.coroutines.Job]?.isActive == true) {
                val count = audioRecord.read(readBuffer, 0, readBuffer.size)
                if (count < 0) error("AudioRecord read error: $count")
                for (i in 0 until count) {
                    val raw = readBuffer[i].toInt()
                    val gate = (noise.coerceIn(0f, 1.5f) * 200f).roundToInt()
                    val gained = if (abs(raw) < gate) 0 else (raw * (0.8f + sensitivity.coerceIn(0f, 1.5f) * 0.55f)).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    if (abs(gained) > 12) hasSignal = true
                    chunkStream.write(gained and 0xff)
                    chunkStream.write((gained shr 8) and 0xff)
                }
                if (chunkStream.size() >= chunkBytes) {
                    val pcm = chunkStream.toByteArray()
                    chunkStream.reset()
                    if (hasSignal) {
                        val queued = chunks.trySend(wrapPcmAsWav(pcm))
                        if (queued.isFailure) sendStatus("تأخرت معالجة Gemini؛ تم تجاوز دفعة صوت لتجنب تراكم التأخير")
                    }
                    hasSignal = false
                }
            }
        } finally {
            try { audioRecord.stop() } catch (_: Exception) { }
            audioRecord.release()
            recorder = null
            chunks.close()
            worker.cancel()
        }
    }

    private fun wrapPcmAsWav(pcm: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(pcm.size + 44)
        fun writeInt(value: Int) { repeat(4) { out.write((value shr (8 * it)) and 0xff) } }
        fun writeShort(value: Int) { out.write(value and 0xff); out.write((value shr 8) and 0xff) }
        out.write("RIFF".toByteArray()); writeInt(36 + pcm.size); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); writeInt(16); writeShort(1); writeShort(1); writeInt(SAMPLE_RATE)
        writeInt(SAMPLE_RATE * 2); writeShort(2); writeShort(16); out.write("data".toByteArray()); writeInt(pcm.size)
        out.write(pcm)
        return out.toByteArray()
    }

    private fun requestGeminiAudioTranslation(wav: ByteArray, apiKey: String, dialect: String, sourceLanguage: String): Pair<String, String>? {
        var connection: HttpURLConnection? = null
        return try {
            val prompt = "Listen to this audio. The expected source language is ${sourceLanguage}. Return ONLY valid JSON with two string fields: transcript (verbatim source speech) and translation (natural ${dialectName(dialect)} Arabic translation). If no intelligible speech is present, return empty strings. Do not add markdown."
            val parts = JSONArray()
                .put(JSONObject().put("text", prompt))
                .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "audio/wav").put("data", Base64.encodeToString(wav, Base64.NO_WRAP))))
            val body = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
                .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent")
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; doOutput = true; connectTimeout = 20000; readTimeout = 60000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("x-goog-api-key", apiKey)
            }
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val stream = if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream
            val response = stream.bufferedReader().use { it.readText() }
            val content = JSONObject(response).optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)?.optString("text")?.trim().orEmpty()
            val cleaned = content.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            val parsed = JSONObject(cleaned)
            val transcript = parsed.optString("transcript").trim()
            val translation = parsed.optString("translation").trim()
            if (transcript.isBlank() && translation.isBlank()) null else transcript to translation
        } catch (_: Exception) {
            null
        } finally { connection?.disconnect() }
    }

    private fun dialectName(id: String): String = when (id) {
        "ar-IQ" -> "Iraqi"; "ar-SA" -> "Saudi"; "ar-AE" -> "Emirati"; "ar-KW" -> "Kuwaiti"; "ar-QA" -> "Qatari"; "ar-BH" -> "Bahraini"; "ar-OM" -> "Omani";
        "ar-EG" -> "Egyptian"; "ar-SY" -> "Syrian"; "ar-LB" -> "Lebanese"; "ar-JO" -> "Jordanian"; "ar-PS" -> "Palestinian"; "ar-YE" -> "Yemeni"; "ar-SD" -> "Sudanese";
        "ar-MA" -> "Moroccan Darija"; "ar-DZ" -> "Algerian Darija"; "ar-TN" -> "Tunisian"; "ar-LY" -> "Libyan"; "ar-MR" -> "Mauritanian"; "ar-DJ" -> "Djiboutian Arabic"; "ar-SO" -> "Somali Arabic"; "ar-KM" -> "Comorian Arabic"; "ar-ER" -> "Eritrean Arabic"; else -> "Modern Standard"
    }

    private fun sendStatus(message: String) {
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra(EXTRA_STATUS, message))
    }

    override fun onDestroy() {
        try { recorder?.stop() } catch (_: Exception) { }
        recorder?.release(); recorder = null
        try { projectionCallback?.let { projection?.unregisterCallback(it) } } catch (_: Exception) { }
        projectionCallback = null
        projection?.stop(); projection = null
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_UPDATE = "com.alad.nova.AUDIO_TRANSLATION_UPDATE"
        const val ACTION_STATUS = "com.alad.nova.AUDIO_CAPTURE_STATUS"
        const val ACTION_STOP = "com.alad.nova.STOP_AUDIO_CAPTURE"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_API_KEY = "api_key"
        const val EXTRA_DIALECT = "dialect"
        const val EXTRA_SOURCE_LANGUAGE = "source_language"
        const val EXTRA_MODE = "mode"
        const val EXTRA_SENSITIVITY = "sensitivity"
        const val EXTRA_NOISE = "noise"
        const val EXTRA_TRANSCRIPT = "transcript"
        const val EXTRA_TRANSLATION = "translation"
        const val EXTRA_STATUS = "status"
        const val NOTIFICATION_ID = 7431
        private const val SAMPLE_RATE = 16000
    }
}
