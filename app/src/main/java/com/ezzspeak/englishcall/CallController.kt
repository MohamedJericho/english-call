package com.ezzspeak.englishcall

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.sqrt

enum class CallPhase { IDLE, CONNECTING, SPEAKING, LISTENING, THINKING, ENDED }

data class Line(val fromUser: Boolean, val text: String)

class CallController(private val app: Context) {

    private val main = Handler(Looper.getMainLooper())
    private val prefs = app.getSharedPreferences("english_call", Context.MODE_PRIVATE)

    var phase by mutableStateOf(CallPhase.IDLE)
        private set
    var lines by mutableStateOf<List<Line>>(emptyList())
        private set
    var partial by mutableStateOf("")
        private set
    var seconds by mutableStateOf(0)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var micDenied by mutableStateOf(false)
        private set
    var fatal by mutableStateOf<String?>(null)
        private set
    var level by mutableStateOf(prefs.getString("level", "auto") ?: "auto")
        private set
    var rate by mutableStateOf(prefs.getFloat("rate", 1.0f))
        private set
    var voiceChoice by mutableStateOf(prefs.getString("voice_choice", "best") ?: "best")
        private set
    var voices by mutableStateOf<List<Pair<String, String>>>(emptyList())
        private set
    var useDeviceStt by mutableStateOf(prefs.getBoolean("device_stt", true))
    var usingServerStt by mutableStateOf(false)
        private set
    var pushActive by mutableStateOf(false)
        private set

    var onRequestPermission: (() -> Unit)? = null

    private var voiceName = prefs.getString("voice", "") ?: ""
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsFailed = false
    private var pendingSpeak: String? = null
    private var speakAfter: (() -> Unit)? = null

    private var recognizer: SpeechRecognizer? = null
    private var deviceSttAvailable = false
    private var deviceErrors = 0
    private var listeningWanted = false
    private var silenceStrikes = 0
    private var nudged = false
    private var busy = false
    private var retried = false

    private var recorder: AudioRecord? = null
    private var recordThread: Thread? = null
    private var stopRequested = false
    private var feedPath: String? = null
    private var feedUsed = false

    private val timer = object : Runnable {
        override fun run() {
            seconds += 1
            if (phase != CallPhase.IDLE && phase != CallPhase.ENDED) main.postDelayed(this, 1000)
        }
    }

    fun warmUp() {
        initTts()
    }

    fun hasMicPermission(): Boolean =
        app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    fun setFeed(path: String?) {
        feedPath = path
    }

    fun startCall() {
        if (!hasMicPermission()) {
            micDenied = false
            onRequestPermission?.invoke()
            return
        }
        micDenied = false
        fatal = null
        lines = emptyList()
        partial = ""
        notice = null
        seconds = 0
        silenceStrikes = 0
        deviceErrors = 0
        nudged = false
        busy = false
        retried = false
        feedUsed = false
        deviceSttAvailable = try { SpeechRecognizer.isRecognitionAvailable(app) } catch (e: Exception) { false }
        usingServerStt = false
        hardFails = 0
        lastStartAt = 0L
        if (ttsFailed) {
            fatal = "الموبايل مش لاقي صوت إنجليزي. نزّل Speech Services by Google من Play Store وجرب تاني."
            phase = CallPhase.IDLE
            return
        }
        phase = CallPhase.CONNECTING
        initTts()
        CallService.start(app)
        main.postDelayed(timer, 1000)
        askBrain(firstTurn = true)
    }

    fun onPermissionResult(granted: Boolean) {
        if (granted) startCall() else micDenied = true
    }

    fun endCall() {
        listeningWanted = false
        stopRequested = true
        stopDeviceListening()
        stopRecorder()
        try { tts?.stop() } catch (e: Exception) { }
        speakAfter = null
        pushActive = false
        phase = CallPhase.ENDED
        main.removeCallbacks(timer)
        CallService.stop(app)
        main.postDelayed({ if (phase == CallPhase.ENDED) phase = CallPhase.IDLE }, 900)
    }

    fun interrupt() {
        if (phase == CallPhase.SPEAKING) {
            try { tts?.stop() } catch (e: Exception) { }
            speakAfter = null
            beginListening()
        }
    }

    fun beginPushToTalk() {
        if (phase == CallPhase.SPEAKING) {
            try { tts?.stop() } catch (e: Exception) { }
            speakAfter = null
        }
        if (phase == CallPhase.IDLE || phase == CallPhase.ENDED) return
        pushActive = true
        startCapture(push = true)
    }

    fun endPushToTalk() {
        if (!pushActive) return
        pushActive = false
        stopRequested = true
    }

    fun chooseLevel(value: String) {
        level = value
        prefs.edit().putString("level", value).apply()
    }

    fun chooseRate(value: Float) {
        rate = value
        prefs.edit().putFloat("rate", value).apply()
    }

    fun chooseVoiceSlot(slot: String) {
        voiceChoice = slot
        prefs.edit().putString("voice_choice", slot).apply()
        val idx = if (slot == "alt") 1 else 0
        val pick = voices.getOrNull(idx) ?: voices.firstOrNull() ?: return
        voiceName = pick.first
        prefs.edit().putString("voice", voiceName).apply()
        applyVoice(voiceName)
    }

    fun toggleDeviceStt(value: Boolean) {
        useDeviceStt = value
        prefs.edit().putBoolean("device_stt", value).apply()
    }

    fun clearFatal() {
        fatal = null
        phase = CallPhase.IDLE
    }

    fun introSeen(): Boolean = prefs.getBoolean("intro_seen", false)

    fun markIntroSeen() {
        prefs.edit().putBoolean("intro_seen", true).apply()
    }

    fun shutdown() {
        listeningWanted = false
        stopRequested = true
        stopDeviceListening()
        stopRecorder()
        try { recognizer?.destroy() } catch (e: Exception) { }
        recognizer = null
        try { tts?.stop() } catch (e: Exception) { }
        try { tts?.shutdown() } catch (e: Exception) { }
        tts = null
    }

    fun demoCall() {
        phase = CallPhase.LISTENING
        seconds = 74
        lines = listOf(
            Line(false, "Hey Mohamed, good to hear your voice. How was your day at the workshop?"),
            Line(true, "It was very busy, we fix six cars today"),
            Line(false, "Six cars, that is a full day. Which one gave you the most trouble?")
        )
    }

    // ---------------- speech out ----------------

    private fun initTts() {
        if (tts != null) return
        tts = TextToSpeech(app) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ttsReady = true
                try { tts?.language = Locale.US } catch (e: Exception) { }
                loadVoices()
                pendingSpeak?.let { text ->
                    pendingSpeak = null
                    speakNow(text)
                }
            } else {
                ttsFailed = true
            }
        }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                main.post { onSpeechFinished() }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                main.post { onSpeechFinished() }
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                main.post { onSpeechFinished() }
            }
        })
    }

    private fun loadVoices() {
        val all = try { tts?.voices?.toList() ?: emptyList() } catch (e: Exception) { emptyList() }
        val english = all
            .filter { it.locale.language.equals("en", true) }
            .sortedWith(compareBy({ if (it.locale.country.equals("US", true)) 0 else 1 }, { -it.quality }))
        voices = english.map { it.name to it.name }
        if (english.isEmpty()) {
            ttsFailed = true
            return
        }
        val wanted = if (voiceChoice == "alt") english.getOrNull(1) else english.firstOrNull()
        val chosen = english.firstOrNull { it.name == voiceName } ?: wanted ?: english.first()
        voiceName = chosen.name
        applyVoice(voiceName)
    }

    private fun applyVoice(name: String) {
        val v = try { tts?.voices?.firstOrNull { it.name == name } } catch (e: Exception) { null }
        if (v != null) try { tts?.voice = v } catch (e: Exception) { }
    }

    private fun speak(text: String) {
        if (tts == null) initTts()
        if (!ttsReady) {
            pendingSpeak = text
            phase = CallPhase.SPEAKING
            return
        }
        speakNow(text)
    }

    private fun speakNow(text: String) {
        stopDeviceListening()
        stopRecorder()
        phase = CallPhase.SPEAKING
        partial = ""
        val clean = cleanForSpeech(text)
        if (clean.isBlank()) {
            beginListening()
            return
        }
        val id = "line-" + System.currentTimeMillis()
        val params = Bundle().apply { putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, id) }
        try {
            tts?.setSpeechRate(rate)
            tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, params, id)
        } catch (e: Exception) {
            beginListening()
        }
    }

    private fun onSpeechFinished() {
        val after = speakAfter
        speakAfter = null
        if (after != null) after() else if (phase == CallPhase.SPEAKING) beginListening()
    }

    private fun cleanForSpeech(raw: String): String {
        var t = raw
        t = t.replace("*", "").replace("#", "").replace("`", "").replace("_", " ")
        t = t.replace(Regex("\\[(.*?)\\]"), "")
        t = t.replace(Regex("\\s+"), " ")
        return t.trim()
    }

    // ---------------- speech in ----------------

    private fun beginListening() {
        if (phase == CallPhase.IDLE || phase == CallPhase.ENDED) return
        listeningWanted = true
        partial = ""
        if (useDeviceStt && deviceSttAvailable && deviceErrors < 3) listenDevice() else startCapture(push = false)
    }

    private fun startCapture(push: Boolean) {
        stopRecorder()
        stopRequested = false
        listeningWanted = true
        phase = CallPhase.LISTENING
        recordThread = Thread { captureAndSend(push) }.also { it.start() }
    }

    private fun stopRecorder() {
        stopRequested = true
        try { recorder?.stop() } catch (e: Exception) { }
    }

    private fun captureAndSend(push: Boolean) {
        feedPath?.let { path ->
            if (!feedUsed && !push) {
                feedUsed = true
                val wav = try { File(path).readBytes() } catch (e: Exception) { null }
                if (wav != null) {
                    main.post { phase = CallPhase.THINKING }
                    sendForTranscription(wav)
                    return
                }
            }
        }

        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSamples = maxOf(minBuf / 2, 1600)
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                bufSamples * 2
            )
        } catch (e: Exception) {
            main.post { notice = "مش قادر أفتح المايك. اقفل التطبيق وافتحه تاني." }
            return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            main.post { notice = "مش قادر أفتح المايك. اقفل التطبيق وافتحه تاني." }
            return
        }
        recorder = rec
        val out = ByteArrayOutputStream()
        val buf = ShortArray(bufSamples)
        var spoke = false
        var silenceMs = 0
        var voicedMs = 0
        var noise = 0.0
        var noiseFrames = 0
        val started = System.currentTimeMillis()
        val maxMs = if (push) 30000L else 22000L
        try {
            rec.startRecording()
            while (listeningWanted && !stopRequested && System.currentTimeMillis() - started < maxMs) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                var sum = 0.0
                for (i in 0 until n) {
                    val s = buf[i].toDouble()
                    sum += s * s
                }
                val rms = sqrt(sum / n)
                val chunkMs = n * 1000 / sampleRate
                if (!spoke) {
                    noise += rms
                    noiseFrames += 1
                }
                val threshold = maxOf(noise / maxOf(noiseFrames, 1) * 2.2, 700.0)
                if (rms > threshold) {
                    if (!spoke) main.post { silenceStrikes = 0 }
                    spoke = true
                    voicedMs += chunkMs
                    silenceMs = 0
                } else if (spoke) {
                    silenceMs += chunkMs
                }
                if (spoke) {
                    for (i in 0 until n) {
                        val v = buf[i].toInt()
                        out.write(v and 0xFF)
                        out.write((v shr 8) and 0xFF)
                    }
                }
                if (!push && spoke && silenceMs > 850) break
                if (!push && !spoke && System.currentTimeMillis() - started > 8000) break
            }
        } catch (e: Exception) {
            // fall through
        } finally {
            try { rec.stop() } catch (e: Exception) { }
            try { rec.release() } catch (e: Exception) { }
            recorder = null
        }
        if (phase == CallPhase.ENDED || phase == CallPhase.IDLE) return
        if (!spoke || voicedMs < 300 || out.size() < 6400) {
            main.post { onEmptyTurn() }
            return
        }
        main.post { phase = CallPhase.THINKING }
        sendForTranscription(wavBytes(out.toByteArray(), sampleRate))
    }

    private fun onEmptyTurn() {
        silenceStrikes += 1
        if (silenceStrikes >= 2 && !nudged) {
            nudged = true
            speakWithCallback("Take your time. Are you still there?")
        } else {
            notice = "مسمعتش حاجة… قول تاني"
            main.postDelayed({ if (phase == CallPhase.LISTENING || phase == CallPhase.THINKING) beginListening() }, 500)
        }
    }

    private fun sendForTranscription(wav: ByteArray) {
        Thread {
            try {
                val payload = JSONObject().put("audio", android.util.Base64.encodeToString(wav, android.util.Base64.NO_WRAP))
                val res = postJson("/api/stt", payload.toString(), 45000)
                val text = JSONObject(res).optString("text").trim()
                main.post {
                    if (phase == CallPhase.ENDED || phase == CallPhase.IDLE) return@post
                    if (text.isNotBlank()) {
                        silenceStrikes = 0
                        nudged = false
                        onHeard(text)
                    } else {
                        onEmptyTurn()
                    }
                }
            } catch (e: QuotaException) {
                main.post { quotaStop() }
            } catch (e: Exception) {
                main.post {
                    if (phase == CallPhase.ENDED || phase == CallPhase.IDLE) return@post
                    notice = "النت واقف شوية…"
                    speakWithCallback("Sorry, I lost you for a second there. Say that again?")
                }
            }
        }.start()
    }

    private fun wavBytes(pcm: ByteArray, sampleRate: Int): ByteArray {
        val header = ByteArray(44)
        fun put(i: Int, v: Int) {
            header[i] = (v and 0xFF).toByte()
            header[i + 1] = ((v shr 8) and 0xFF).toByte()
            header[i + 2] = ((v shr 16) and 0xFF).toByte()
            header[i + 3] = ((v shr 24) and 0xFF).toByte()
        }
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        put(4, 36 + pcm.size)
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        put(16, 16); put(20, 1); put(22, 1)
        put(24, sampleRate); put(28, sampleRate * 2); put(32, 2); put(34, 16)
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        put(40, pcm.size)
        val all = ByteArrayOutputStream()
        all.write(header)
        all.write(pcm)
        return all.toByteArray()
    }

    private fun onHeard(text: String) {
        lines = lines + Line(true, text)
        askBrain(firstTurn = false)
    }

    // ---------------- optional device recognizer ----------------

    private var lastStartAt = 0L
    private var hardFails = 0

    private fun listenDevice() {
        val now = System.currentTimeMillis()
        if (now - lastStartAt < 1000) {
            main.postDelayed({ if (listeningWanted) listenDevice() }, 1000)
            return
        }
        val r = ensureRecognizer()
        if (r == null) {
            fallbackToServer()
            return
        }
        lastStartAt = now
        listeningWanted = true
        phase = CallPhase.LISTENING
        main.post {
            try {
                r.cancel()
                r.startListening(recognizerIntent())
            } catch (e: Exception) {
                deviceFail()
            }
        }
    }

    private fun restartDevice(delay: Long) {
        if (!listeningWanted) return
        main.postDelayed({ if (listeningWanted) listenDevice() }, delay)
    }

    private fun deviceFail() {
        hardFails += 1
        if (hardFails >= 2) fallbackToServer() else restartDevice(1200L * hardFails)
    }

    private fun fallbackToServer() {
        usingServerStt = true
        notice = "بسمعك بالطريقة الاحتياطية"
        startCapture(push = false)
    }

    private fun recognizerIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {
            silenceStrikes = 0
        }
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {
            val t = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (t.isNotBlank()) partial = t
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
        override fun onResults(results: Bundle?) {
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim().orEmpty()
            partial = ""
            if (!listeningWanted) return
            if (text.isBlank()) {
                restartDevice(700)
                return
            }
            hardFails = 0
            deviceErrors = 0
            silenceStrikes = 0
            nudged = false
            onHeard(text)
        }
        override fun onError(error: Int) {
            if (!listeningWanted) return
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    silenceStrikes += 1
                    if (silenceStrikes >= 3 && !nudged) {
                        nudged = true
                        speakWithCallback("Take your time. Are you still there?")
                    } else {
                        restartDevice(700)
                    }
                }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    listeningWanted = false
                    micDenied = true
                    phase = CallPhase.IDLE
                }
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> deviceFail()
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    recreateRecognizer()
                    deviceFail()
                }
                else -> deviceFail()
            }
        }
    }

    private fun ensureRecognizer(): SpeechRecognizer? {
        deviceSttAvailable = try { SpeechRecognizer.isRecognitionAvailable(app) } catch (e: Exception) { false }
        if (!deviceSttAvailable) return null
        if (recognizer == null) {
            recognizer = try {
                SpeechRecognizer.createSpeechRecognizer(app).also { it.setRecognitionListener(listener) }
            } catch (e: Exception) {
                deviceSttAvailable = false
                null
            }
        }
        return recognizer
    }

    private fun recreateRecognizer() {
        try { recognizer?.destroy() } catch (e: Exception) { }
        recognizer = null
        ensureRecognizer()
    }

    private fun stopDeviceListening() {
        try { recognizer?.cancel() } catch (e: Exception) { }
    }

    private fun speakWithCallback(text: String) {
        speakAfter = { beginListening() }
        speak(text)
    }

    // ---------------- brain ----------------

    private fun askBrain(firstTurn: Boolean) {
        if (busy) return
        busy = true
        stopDeviceListening()
        stopRecorder()
        phase = CallPhase.THINKING
        notice = null
        val payload = buildPayload(firstTurn)
        Thread {
            try {
                val res = postJson("/api/chat", payload, 30000)
                val reply = JSONObject(res).optString("reply")
                main.post {
                    busy = false
                    if (phase == CallPhase.ENDED || phase == CallPhase.IDLE) return@post
                    if (reply.isNotBlank()) {
                        retried = false
                        lines = lines + Line(false, reply)
                        speak(reply)
                    } else {
                        fallbackLine(firstTurn)
                    }
                }
            } catch (e: QuotaException) {
                main.post { busy = false; quotaStop() }
            } catch (e: Exception) {
                main.post {
                    busy = false
                    if (phase == CallPhase.ENDED || phase == CallPhase.IDLE) return@post
                    fallbackLine(firstTurn)
                }
            }
        }.start()
    }

    private fun fallbackLine(firstTurn: Boolean) {
        if (!retried) {
            retried = true
            main.postDelayed({ askBrain(firstTurn) }, 900)
        } else {
            retried = false
            notice = "النت واقف شوية…"
            speakWithCallback("Sorry, I lost you for a second there. Say that again?")
        }
    }

    private fun quotaStop() {
        listeningWanted = false
        stopRequested = true
        stopDeviceListening()
        stopRecorder()
        try { tts?.stop() } catch (e: Exception) { }
        phase = CallPhase.ENDED
        main.removeCallbacks(timer)
        CallService.stop(app)
        fatal = "رصيد المكالمات المجاني النهارده خلص. بيرجع تاني الساعة ٢ بعد منتصف الليل. نكمل بكرة."
    }

    private fun buildPayload(firstTurn: Boolean): String {
        val arr = JSONArray()
        for (l in lines.takeLast(14)) {
            val o = JSONObject()
            o.put("role", if (l.fromUser) "user" else "assistant")
            o.put("content", l.text)
            arr.put(o)
        }
        val root = JSONObject()
        root.put("level", level)
        root.put("messages", arr)
        if (firstTurn) root.put("first", true)
        return root.toString()
    }

    private class QuotaException : Exception("quota")

    private fun postJson(path: String, body: String, timeoutMs: Int): String {
        val url = URL(BuildConfig.BRAIN_URL.replace("/api/chat", path))
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12000
            readTimeout = timeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-app-key", BuildConfig.APP_KEY)
        }
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
            if (code == 429) throw QuotaException()
            if (code !in 200..299) throw RuntimeException("http_$code")
            return text
        } finally {
            try { conn.disconnect() } catch (e: Exception) { }
        }
    }
}
