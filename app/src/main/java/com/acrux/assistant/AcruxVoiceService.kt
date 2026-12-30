package com.acrux.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import androidx.core.app.NotificationCompat
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Foreground microphone service: wake phrase -> persistent voice command session. */
class AcruxVoiceService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val commandScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var commandJob: kotlinx.coroutines.Job? = null
    private var recognizer: SpeechRecognizer? = null
    private var sessionActive = false
    private var stopping = false
    private var listening = false
    private var restartQueued = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var speechOutputActive = false
    private var voiceTts: TextToSpeech? = null
    private var voiceTtsReady = false
    private var pendingSpeech: String? = null
    private val speechUtteranceId = "acrux-service-voice"

    override fun onCreate() {
        super.onCreate()
        createChannel()
        voiceTts = TextToSpeech(applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                voiceTtsReady = true
                voiceTts?.language = Locale.getDefault()
                voiceTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) { }
                    override fun onDone(utteranceId: String?) { if (utteranceId == speechUtteranceId) handler.post { finishSpeech() } }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { if (utteranceId == speechUtteranceId) handler.post { finishSpeech() } }
                    override fun onError(utteranceId: String?, errorCode: Int) { if (utteranceId == speechUtteranceId) handler.post { finishSpeech() } }
                })
                pendingSpeech?.let { queued -> pendingSpeech = null; speakWithServiceTts(queued) }
            } else {
                voiceTtsReady = false
                speechOutputActive = false
                scheduleRestart(900)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopServiceNow(); return START_NOT_STICKY }
            ACTION_FREEZE -> { commandJob?.cancel(); commandJob = null; try { voiceTts?.stop() } catch (_: Exception) { }; speechOutputActive = false; sessionActive = false; updateNotification("Standby — say ARISE or ACRUX"); say("Standby. Say ARISE or ACRUX."); }
            ACTION_START, null -> { stopping = false; startForegroundSafely(); acquireWakeLock(); beginRecognizer() }
        }
        return START_STICKY
    }

    private fun startForegroundSafely() {
        val notification = buildNotification(if (sessionActive) "Listening for commands" else "Waiting for ARISE / ACRUX")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else startForeground(NOTIFICATION_ID, notification)
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock?.isHeld != true) {
                val power = getSystemService(POWER_SERVICE) as PowerManager
                wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ACRUX::VoiceKeepAlive").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (_: Exception) { }
    }

    private fun releaseWakeLock() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) { }
        wakeLock = null
    }

    private fun beginRecognizer() {
        if (stopping) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            updateNotification("Speech recognition unavailable")
            Toast.makeText(this, "Android speech recognition unavailable", Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }
        try {
            startListening()
        } catch (_: Exception) {
            scheduleRestart(900)
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: android.os.Bundle?) { listening = true }
        override fun onBeginningOfSpeech() { }
        override fun onRmsChanged(rmsdB: Float) { }
        override fun onBufferReceived(buffer: ByteArray?) { }
        override fun onEndOfSpeech() { listening = false }
        override fun onError(error: Int) {
            listening = false
            if (speechOutputActive || stopping) return
            scheduleRestart(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1200 else 500)
        }
        override fun onResults(results: android.os.Bundle?) {
            listening = false
            if (speechOutputActive || stopping) return
            val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
            if (phrase.isNotBlank()) processPhrase(phrase)
            // Wake-word handling may start TTS. Do not queue a second restart here:
            // finishSpeech() owns reopening the microphone after the prompt finishes.
            if (speechOutputActive || stopping) return
            scheduleRestart(250)
        }
        override fun onPartialResults(partialResults: android.os.Bundle?) { }
        override fun onEvent(eventType: Int, params: android.os.Bundle?) { }
    }

    private fun discardRecognizer() {
        try { recognizer?.cancel() } catch (_: Exception) { }
        try { recognizer?.destroy() } catch (_: Exception) { }
        recognizer = null
        listening = false
    }

    private fun startListening() {
        if (stopping || listening || speechOutputActive) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
        try {
            if (recognizer == null) {
                recognizer = SpeechRecognizer.createSpeechRecognizer(this).also { it.setRecognitionListener(listener) }
            }
            recognizer?.startListening(intent)
            listening = true
        } catch (_: Exception) {
            listening = false
            scheduleRestart(900)
        }
    }

    private fun processPhrase(phrase: String) {
        val normalized = phrase.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
        // Handle control words before wake-word parsing so "ACRUX freeze" and
        // "ARISE stop" cannot accidentally be sent to the AI as ordinary questions.
        val control = normalized.removePrefix("acrux ").removePrefix("arise ").trim()
        if (control == "freeze" || control == "standby" || control == "go standby" ||
            normalized == "freeze acrux" || normalized == "standby acrux") {
            commandJob?.cancel(); commandJob = null
            try { voiceTts?.stop() } catch (_: Exception) { }
            speechOutputActive = false
            sessionActive = false
            updateNotification("Standby — say ARISE or ACRUX")
            scheduleRestart(350)
            return
        }
        if (control == "stop listening" || control == "turn off acrux" || control == "shutdown acrux" ||
            normalized == "stop acrux listening") {
            stopServiceNow()
            return
        }
        if (control == "stop" || control == "cancel" || control == "stop task" ||
            control == "cancel that" || control == "stop now" || control == "cancel task") {
            commandJob?.cancel(); commandJob = null
            try { voiceTts?.stop() } catch (_: Exception) { }
            speechOutputActive = false
            sessionActive = true
            updateNotification("Stopped — still listening for commands")
            scheduleRestart(350)
            return
        }
        val wake = findWake(normalized)
        if (!sessionActive) {
            if (wake.first) {
                sessionActive = true
                updateNotification("Active voice session — say FREEZE to standby")
                say("Ready. Command bolo.")
                val rest = wake.second.trim()
                if (rest.isNotBlank()) dispatchCommand(rest)
            }
            return
        }
        if (wake.first) {
            val rest = wake.second.trim()
            if (rest.isNotBlank()) dispatchCommand(rest) else say("Yes?")
        } else dispatchCommand(phrase)
    }

    private fun findWake(text: String): Pair<Boolean, String> {
        val words = text.split(" ").filter { it.isNotBlank() }
        for (i in words.indices) {
            val word = words[i]
            if (word in setOf("acrux", "acruks", "acux", "acrx", "acrus", "acru", "arise", "aris", "arize", "arice")) {
                return Pair(true, (words.take(i) + words.drop(i + 1)).joinToString(" "))
            }
            if (distance(word, "acrux") <= 1 || distance(word, "arise") <= 1 || distance(word, "acux") <= 1 || distance(word, "arize") <= 1) {
                return Pair(true, (words.take(i) + words.drop(i + 1)).joinToString(" "))
            }
        }
        return Pair(false, text)
    }

    private fun distance(a: String, b: String): Int {
        if (kotlin.math.abs(a.length - b.length) > 1) return 2
        var previous = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val current = IntArray(b.length + 1)
            current[0] = i + 1
            for (j in b.indices) {
                current[j + 1] = minOf(current[j] + 1, previous[j + 1] + 1, previous[j] + if (a[i] == b[j]) 0 else 1)
            }
            previous = current
        }
        return previous[b.length]
    }

    private fun dispatchCommand(command: String) {
        if (command.isBlank() || stopping) return
        commandJob?.cancel(); commandJob = null
        try { voiceTts?.stop() } catch (_: Exception) { }
        speechOutputActive = false
        updateNotification("Working: " + command.take(42))
        val c = command.lowercase(Locale.ROOT).trim()
        val appControl = c.startsWith("open ") || c.startsWith("launch ") ||
            c.startsWith("tap ") || c.startsWith("click ") || c.startsWith("press ") ||
            c.startsWith("type ") || c.startsWith("write ") || c.startsWith("likho ") ||
            c.startsWith("scroll ") || c.startsWith("select ") ||
            c == "back" || c == "go back" || c == "home" || c == "home screen" ||
            c == "recents" || c == "recent apps" || c.startsWith("open chat") ||
            c.startsWith("chat kholo") || c.startsWith("switch to ") || c.startsWith("go to ") || c.startsWith("navigate to ") || c.startsWith("call ") || c.startsWith("dial ") || c.startsWith("phone ") || c.startsWith("message ") || c.startsWith("msg ") || c.startsWith("sms ") || c.startsWith("text ") || c.startsWith("send this reply") || c.startsWith("send the reply") || c == "send" || c == "send message" || c.endsWith(" kholo") || c.endsWith(" khol")
        if (appControl) {
            sendBroadcast(Intent(AcruxAccessibilityService.ACTION_COMMAND).setPackage(packageName)
                .putExtra(AcruxAccessibilityService.EXTRA_COMMAND, command))
            updateNotification("App-control command sent")
            scheduleRestart(500)
            return
        }
        commandJob = commandScope.launch {
            val prefs = getSharedPreferences("acrux_prefs", MODE_PRIVATE)
            val key = prefs.getString("groq_key", "").orEmpty()
            if (key.isBlank()) {
                say("AI knowledge replies need a Groq API key. Open ACRUX settings and add it.")
                updateNotification("AI setup needed — open ACRUX settings")
                return@launch
            }
            updateNotification("Thinking: " + command.take(35))
            val answer = try {
                askGroq(key, command, prefs.getString("name", "ACRUX") ?: "ACRUX",
                    prefs.getString("language", "Auto") ?: "Auto",
                    prefs.getString("personality", "Balanced") ?: "Balanced",
                    prefs.getString("response_length", "Medium") ?: "Medium")
            } catch (e: Exception) {
                "I couldn't complete that request. " + (e.localizedMessage ?: "Please try again.")
            }
            if (!stopping && commandJob?.isActive == true) {
                updateNotification("Replying")
                say(answer)
            }
        }
    }
    private fun scheduleRestart(delay: Long = 600) {
        if (stopping || restartQueued) return
        restartQueued = true
        handler.postDelayed({
            restartQueued = false
            if (!stopping) startListening()
        }, delay)
    }

    private fun say(text: String) {
        speechOutputActive = true
        listening = false
        discardRecognizer()
        if (voiceTtsReady) speakWithServiceTts(text) else pendingSpeech = text
    }

    private fun speakWithServiceTts(text: String) {
        try { voiceTts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, speechUtteranceId) }
        catch (_: Exception) { finishSpeech() }
    }

    private fun finishSpeech() {
        if (!speechOutputActive || stopping) return
        speechOutputActive = false
        // Give the TTS audio tail time to clear before opening the microphone again.
        scheduleRestart(900)
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 2, Intent(this, AcruxVoiceService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("ACRUX Voice Assistant")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(android.R.drawable.ic_media_pause, "Stop listening", stop)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "ACRUX Voice Service", NotificationManager.IMPORTANCE_LOW)
            channel.description = "Persistent voice command and wake-word service"
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    private fun stopServiceNow() {
        stopping = true
        sessionActive = false
        handler.removeCallbacksAndMessages(null)
        commandJob?.cancel(); commandScope.cancel()
        releaseWakeLock()
        try { recognizer?.cancel(); recognizer?.destroy() } catch (_: Exception) { }
        recognizer = null
        try { voiceTts?.stop(); voiceTts?.shutdown() } catch (_: Exception) { }
        voiceTts = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopping = true
        handler.removeCallbacksAndMessages(null)
        releaseWakeLock()
        try { recognizer?.cancel(); recognizer?.destroy() } catch (_: Exception) { }
        recognizer = null
        try { voiceTts?.stop(); voiceTts?.shutdown() } catch (_: Exception) { }
        voiceTts = null
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.acrux.assistant.VOICE_START"
        const val ACTION_FREEZE = "com.acrux.assistant.VOICE_FREEZE"
        const val ACTION_STOP = "com.acrux.assistant.VOICE_STOP"
        const val ACTION_VOICE_COMMAND = "com.acrux.assistant.VOICE_COMMAND"
        const val ACTION_SPEAK = "com.acrux.assistant.VOICE_SPEAK"
        const val ACTION_TTS_DONE = "com.acrux.assistant.TTS_DONE"
        const val EXTRA_COMMAND = "command"
        private const val CHANNEL_ID = "acrux_voice_service"
        private const val NOTIFICATION_ID = 7291
    }
}