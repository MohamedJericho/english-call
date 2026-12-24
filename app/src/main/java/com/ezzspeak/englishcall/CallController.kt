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
    var rate by mutableStateOf(prefs.getFloat("rate", 0.92f))
        private set
    var voiceName by mutableStateOf(prefs.getString("voice", "") ?: "")
        private set
    var voices by mutableStateOf<List<Pair<String, String>>>(emptyList())
        private set
    var serverVoice by mutableStateOf(prefs.getBoolean("server_voice", false))
        private set

    var onRequestPermission: (() -> Unit)? = null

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

    private val timer = object : Runnable {
        override fun run() {
            seconds += 1
            if (phase != CallPhase.IDLE && phase != CallPhase.ENDED) main.postDelayed(this, 1000)
        }
    }

    fun hasMicPermission(): Boolean =
        app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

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
        deviceSttAvailable = try { SpeechRecognizer.isRecognitionAvailable(app) } catch (e: Exception) { false }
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
        stopDeviceListening()
        stopRecorder()
        try { tts?.stop() } catch (e: Exception) { }
        speakAfter = null
        phase = CallPhase.ENDED
        main.removeCallbacks(timer)
        CallService.stop(app)
        main.postDelayed({ if (phase == CallPhase.ENDED) phase = CallPhase.IDLE }, 900)
    }

    fun interrupt() {
        if (phase != CallPhase.SPEAKING) return
        try { tts?.stop() } catch (e: Exception) { }
        speakAfter = null
        beginListening()
    }

    fun chooseLevel(value: String) {
        level = value
        prefs.edit().putString("level", value).apply()
    }

    fun chooseRate(value: Float) {
        rate = value
        prefs.edit().putFloat("rate", value).apply()
    }

    fun chooseVoice(name: String) {
        voiceName = name
        prefs.edit().putString("voice", name).apply()
        applyVoice(name)
    }

    fun useServerVoice(value: Boolean) {
        serverVoice = value
        prefs.edit().putBoolean("server_voice", value).apply()
    }

    fun shutdown() {
        listeningWanted = false
        stopDeviceListening()
        stopRecorder()
        try { recognizer?.destroy() } catch (e: Exception) { }
        recognizer = null
        try { tts?.stop() } catch (e: Exception) { }
        try { tts?.shutdown() } catch (e: Exception) { }
        tts = null
    }

    fun clearFatal() {
        fatal = null
        phase = CallPhase.IDLE
    }

    fun introSeen(): Boolean = prefs.getBoolean("intro_seen", false)

    fun markIntroSeen() {
        prefs.edit().putBoolean("intro_seen", true).apply()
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
                fatal = "الموبايل مش لاقي محرك صوت إنجليزي. نزّل Speech Services by Google من Play Store وجرب تاني."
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
            .sortedBy { v ->
                when {
                    v.locale.country.equals("US", true) && !v.isNetworkConnectionRequired -> 0
                    v.locale.country.equals("US", true) -> 1
                    !v.isNetworkConnectionRequired -> 2
                    else -> 3
                }
            }
        voices = english.map { it.name to prettyVoice(it.locale.displayName, it.name) }
        val chosen = english.firstOrNull { it.name == voiceName } ?: english.firstOrNull()
        if (chosen != null) {
            applyVoice(chosen.name)
            if (voiceName.isBlank()) voiceName = chosen.name
        } else {
            ttsFailed = true
            fatal = "الموبايل مش لاقي صوت إنجليزي. نزّل Speech Services by Google من Play Store وجرب تاني."
        }
    }

    private fun prettyVoice(display: String, name: String): String {
        val short = display.split(" ").take(2).joinToString(" ")
        val tail = name.split("-").lastOrNull() ?: ""
        return if (tail.length in 2..5) "$short · $tail" else short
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
        phase = CallPhase.LISTENING
        partial = ""
        if (deviceSttAvailable && deviceErrors < 3) listenDevice() else listenServer()
    }

    private fun listenDevice() {
        val r = ensureRecognizer() ?: run { listenServer(); return }
        listeningWanted = true
        phase = CallPhase.LISTENING
        main.post {
            try {
                r.cancel()
                r.startListening(recognizerIntent())
            } catch (e: Exception) {
                deviceErrors = 3
                listenServer()
            }
        }
    }

    private fun restartDevice(delay: Long) {
        if (!listeningWanted) return
        main.postDelayed({
            if (!listeningWanted) return@postDelayed
            try {
                ensureRecognizer()?.startListening(recognizerIntent())
            } catch (e: Exception) {
                deviceErrors = 3
                listenServer()
            }
        }, delay)
    }

    private fun recognizerIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-US")
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1300)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1300)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 700)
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
                restartDevice(300)
                return
            }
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
                        return
                    }
                    restartDevice(400)
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    recreateRecognizer()
                    restartDevice(600)
                }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    listeningWanted = false
                    micDenied = true
                    phase = CallPhase.IDLE
                }
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> {
                    notice = "النت قطع لحظة… بجرب تاني"
                    restartDevice(1200)
                }
                else -> {
                    deviceErrors += 1
                    if (deviceErrors >= 3) listenServer() else restartDevice(600)
                }
            }
        }
    }

    private fun ensureRecognizer(): SpeechRecognizer? {
        if (recognizer == null) {
            if (!deviceSttAvailable) return null
            try {
                recognizer = SpeechRecognizer.createSpeechRecognizer(app).also { it.setRecognitionListener(listener) }
            } catch (e: Exception) {
                deviceSttAvailable = false
                return null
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
        listeningWanted = false
        try { recognizer?.cancel() } catch (e: Exception) { }
    }

    private fun speakWithCallback(text: String) {
        speakAfter = { beginListening() }
        speak(text)
    }

    private fun onHeard(text: String) {
        lines = lines + Line(true, text)
        askBrain(firstTurn = false)
    }

    // ---------------- server speech fallback ----------------

    private fun listenServer() {
        stopRecorder()
        phase = CallPhase.LISTENING
        listeningWanted = true
        recordThread = Thread { recordLoop() }.also { it.start() }
    }

    private fun stopRecorder() {
        listeningWanted = false
        try { recorder?.stop() } catch (e: Exception) { }
    }

    private fun recordLoop() {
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
            main.post { fatal = "مش قادر أفتح المايك. اقفل التطبيق وافتحه تاني." }
            return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            main.post { fatal = "مش قادر أفتح المايك. اقفل التطبيق وافتحه تاني." }
            return
        }
        recorder = rec
        val out = ByteArrayOutputStream()
        val buf = ShortArray(bufSamples)
        var spoke = false
        var silenceMs = 0
        var voicedMs = 0
        val started = System.currentTimeMillis()
        try {
            rec.startRecording()
            while (listeningWanted && System.currentTimeMillis() - started < 25000) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                var sum = 0.0
                for (i in 0 until n) {
                    val s = buf[i].toDouble()
                    sum += s * s
                }
                val rms = sqrt(sum / n)
                val chunkMs = n * 1000 / sampleRate
                if (rms > 1400) {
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
                if (spoke && silenceMs > 900) break
                if (!spoke && System.currentTimeMillis() - started > 9000) break
            }
        } catch (e: Exception) {
            // fall through
        } finally {
            try { rec.stop() } catch (e: Exception) { }
            try { rec.release() } catch (e: Exception) { }
            recorder = null
        }
        if (!listeningWanted) return
        if (!spoke || voicedMs < 350 || out.size() < 6400) {
            silenceStrikes += 1
            if (silenceStrikes >= 2 && !nudged) {
                nudged = true
                main.post { speakWithCallback("Take your time. Are you still there?") }
            } else {
                main.postDelayed({ if (listeningWanted) listenServer() }, 400)
            }
            return
        }
        val wav = wavBytes(out.toByteArray(), sampleRate)
        postStt(wav) { text, err ->
            if (!listeningWanted && phase != CallPhase.THINKING) return@postStt
            if (!text.isNullOrBlank()) {
                silenceStrikes = 0
                nudged = false
                onHeard(text.trim())
            } else if (err == "quota") {
                quotaStop()
            } else {
                notice = "النت واقف شوية…"
                speakWithCallback("Sorry, I lost you for a second there. Say that again?")
            }
        }
    }

    private fun wavBytes(pcm: ByteArray, sampleRate: Int): ByteArray {
        val header = ByteArray(44)
        val total = 36 + pcm.size
        fun put(i: Int, v: Int) {
            header[i] = (v and 0xFF).toByte()
            header[i + 1] = ((v shr 8) and 0xFF).toByte()
            header[i + 2] = ((v shr 16) and 0xFF).toByte()
            header[i + 3] = ((v shr 24) and 0xFF).toByte()
        }
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        put(4, total)
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        put(16, 16)
        put(20, 1)
        put(22, 1)
        put(24, sampleRate)
        put(28, sampleRate * 2)
        put(32, 2)
        put(34, 16)
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        put(40, pcm.size)
        val all = ByteArrayOutputStream()
        all.write(header)
        all.write(pcm)
        return all.toByteArray()
    }

    private fun postStt(wav: ByteArray, cb: (String?, String?) -> Unit) {
        Thread {
            try {
                val payload = JSONObject().put("audio", android.util.Base64.encodeToString(wav, android.util.Base64.NO_WRAP))
                val res = postJson("/api/stt", payload.toString(), 45000)
                val text = JSONObject(res).optString("text")
                main.post { cb(text, null) }
            } catch (e: QuotaException) {
                main.post { cb(null, "quota") }
            } catch (e: Exception) {
                main.post { cb(null, e.message ?: "network") }
            }
        }.start()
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
