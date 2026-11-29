package com.acrux.assistant

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.AlarmClock
import android.provider.CalendarContract
import java.util.Calendar
import android.app.SearchManager
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

private val bg = Color(0xFF070B16)
private val panel = Color(0xFF111A2D)
private val cyan = Color(0xFF53E5FF)
private val violet = Color(0xFF8A7CFF)
private val muted = Color(0xFF9AAAC5)

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {
    private var speaker: TextToSpeech? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        speaker = TextToSpeech(this, this)
        setContent { ACRUXApp(this) }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M &&
            !android.provider.Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "ACRUX ko Display over other apps permission allow karo", Toast.LENGTH_LONG).show()
            try {
                startActivity(
                    Intent(
                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:$packageName")
                    )
                )
            } catch (_: Exception) {
                Toast.makeText(this, "Settings > Apps > ACRUX > Display over other apps mein permission allow karo", Toast.LENGTH_LONG).show()
            }
        }
    }
    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            speaker?.language = Locale.getDefault()
            speaker?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { }
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == "acrux-speech") sendBroadcast(Intent(AcruxVoiceService.ACTION_TTS_DONE).setPackage(packageName))
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId == "acrux-speech") sendBroadcast(Intent(AcruxVoiceService.ACTION_TTS_DONE).setPackage(packageName))
                }
                override fun onError(utteranceId: String?, errorCode: Int) {
                    if (utteranceId == "acrux-speech") sendBroadcast(Intent(AcruxVoiceService.ACTION_TTS_DONE).setPackage(packageName))
                }
            })
        }
    }
    fun speak(text: String, rate: Float = 1f, pitch: Float = 1f) { speaker?.setSpeechRate(rate.coerceIn(0.6f, 1.5f)); speaker?.setPitch(pitch.coerceIn(0.7f, 1.4f)); speaker?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "acrux-speech") }
    override fun onDestroy() { speaker?.stop(); speaker?.shutdown(); super.onDestroy() }
}

private data class Message(val text: String, val user: Boolean)

@Composable
private fun ACRUXApp(activity: MainActivity) {
    val context = activity
    val prefs = remember { context.getSharedPreferences("acrux_prefs", Context.MODE_PRIVATE) }
    var assistantName by remember { mutableStateOf(prefs.getString("name", "ACRUX") ?: "ACRUX") }
    var greeting by remember { mutableStateOf(prefs.getString("greeting", "At your service.") ?: "At your service.") }
    var apiKey by remember { mutableStateOf(prefs.getString("groq_key", "") ?: "") }
    var language by remember { mutableStateOf(prefs.getString("language", "Auto") ?: "Auto") }
    var voiceRate by remember { mutableFloatStateOf(prefs.getFloat("voice_rate", 1f)) }
    var voicePitch by remember { mutableFloatStateOf(prefs.getFloat("voice_pitch", 1f)) }
    var personality by remember { mutableStateOf(prefs.getString("personality", "Balanced") ?: "Balanced") }
    var responseLength by remember { mutableStateOf(prefs.getString("response_length", "Medium") ?: "Medium") }
    var page by remember { mutableStateOf("home") }
    var draft by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("SYSTEM READY") }
    var thinking by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    val chat = remember {
        val saved = try { JSONArray(prefs.getString("chat_history", "[]")) } catch (_: Exception) { JSONArray() }
        mutableStateListOf<Message>().apply {
            for (i in 0 until saved.length()) {
                val item = saved.optJSONObject(i) ?: continue
                add(Message(item.optString("text"), item.optBoolean("user")))
            }
            if (isEmpty()) add(Message("Hello. I'm " + assistantName + ". " + greeting, false))
        }
    }
    fun persistChat() {
        val arr = JSONArray()
        chat.takeLast(150).forEach { arr.put(JSONObject().put("text", it.text).put("user", it.user)) }
        prefs.edit().putString("chat_history", arr.toString()).apply()
    }
    val scope = rememberCoroutineScope()

    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        listening = false
        if (result.resultCode == Activity.RESULT_OK) {
            val spokenPrompt = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty().trim()
            if (spokenPrompt.isNotBlank() && isWakeWordOnly(spokenPrompt)) {
                Toast.makeText(context, "Wake word detected. Use Wake Listening to activate ACRUX.", Toast.LENGTH_LONG).show()
            } else if (spokenPrompt.isNotBlank() && !thinking) {
                draft = ""
                chat.add(Message(spokenPrompt, true)); persistChat(); thinking = true; status = "THINKING"
                scope.launch {
                    val answer = if (apiKey.isBlank()) "Open Settings and add your Groq API key to enable AI chat. Basic phone commands work without it."
                    else askGroq(apiKey, spokenPrompt, assistantName, language, prefs.getString("personality", "Balanced") ?: "Balanced", prefs.getString("response_length", "Medium") ?: "Medium")
                    chat.add(Message(answer, false)); persistChat(); thinking = false; status = "SYSTEM READY"
                    activity.speak(answer, prefs.getFloat("voice_rate", 1f), prefs.getFloat("voice_pitch", 1f))
                }
            } else if (spokenPrompt.isNotBlank() && !isWakeWordOnly(spokenPrompt)) draft = spokenPrompt
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startVoice(context, voiceLauncher) else status = "MIC PERMISSION DENIED"
    }
    var pendingContactAction by remember { mutableStateOf("") }
    var pendingContactName by remember { mutableStateOf("") }
    var pendingContactNumber by remember { mutableStateOf("") }
    var pendingContactQuery by remember { mutableStateOf("") }
    var pendingContactMessage by remember { mutableStateOf("") }
    var showContactConfirm by remember { mutableStateOf(false) }

    val contactPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val selected = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && selected != null) {
            try {
                context.contentResolver.query(
                    selected,
                    arrayOf(android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER),
                    null, null, null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        pendingContactName = cursor.getString(0).orEmpty().ifBlank { "Selected contact" }
                        pendingContactNumber = cursor.getString(1)?.replace(Regex("[^+0-9]"), "").orEmpty()
                        if (pendingContactNumber.length >= 3) showContactConfirm = true
                        else Toast.makeText(context, "Selected contact has no phone number", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (_: Exception) { Toast.makeText(context, "Couldn't read selected contact", Toast.LENGTH_SHORT).show() }
        }
    }

    val callPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && pendingContactNumber.isNotBlank()) {
            try { context.startActivity(Intent(Intent.ACTION_CALL, android.net.Uri.parse("tel:" + pendingContactNumber))) }
            catch (_: Exception) { Toast.makeText(context, "Call couldn't be started", Toast.LENGTH_SHORT).show() }
        } else if (!granted) Toast.makeText(context, "Phone permission is needed to place the confirmed call", Toast.LENGTH_LONG).show()
    }

    var flashlightOn by remember { mutableStateOf(false) }
    val flashlightPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            try {
                val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
                val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                    cameraManager.getCameraCharacteristics(id).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                }
                if (cameraId != null) {
                    flashlightOn = !flashlightOn
                    cameraManager.setTorchMode(cameraId, flashlightOn)
                    activity.speak(if (flashlightOn) "Flashlight on" else "Flashlight off")
                } else Toast.makeText(context, "Flashlight unavailable", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) { Toast.makeText(context, "Couldn't control flashlight", Toast.LENGTH_SHORT).show() }
        } else Toast.makeText(context, "Camera permission is required for flashlight", Toast.LENGTH_LONG).show()
    }

    val bluetoothPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) requestBluetoothEnable(context)
        else Toast.makeText(context, "Bluetooth permission denied; Bluetooth was not changed", Toast.LENGTH_LONG).show()
    }

    val smsPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && pendingContactNumber.isNotBlank() && pendingContactMessage.isNotBlank()) {
            val sent = sendSmsNow(context, pendingContactNumber, pendingContactMessage)
            Toast.makeText(context, if (sent) "SMS send requested" else "SMS couldn't be sent", Toast.LENGTH_LONG).show()
            if (sent) activity.speak("SMS send requested")
        } else if (!granted) Toast.makeText(context, "SMS permission denied; message was not sent", Toast.LENGTH_LONG).show()
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && pendingContactQuery.isNotBlank()) {
            val found = findContactPhone(context, pendingContactQuery)
            if (found != null) {
                pendingContactName = found.first
                pendingContactNumber = found.second
                showContactConfirm = true
            } else {
                Toast.makeText(context, "Contact not found. Select it from contacts.", Toast.LENGTH_SHORT).show()
                try { contactPicker.launch(Intent(Intent.ACTION_PICK, android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI)) }
                catch (_: Exception) { Toast.makeText(context, "Contacts picker unavailable", Toast.LENGTH_SHORT).show() }
            }
        } else if (!granted) {
            Toast.makeText(context, "Contacts permission is needed to find a contact by name", Toast.LENGTH_LONG).show()
            try { contactPicker.launch(Intent(Intent.ACTION_PICK, android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI)) }
            catch (_: Exception) { Toast.makeText(context, "Contacts picker unavailable", Toast.LENGTH_SHORT).show() }
        }
    }

    fun beginContactAction(action: String, query: String, message: String = "") {
        pendingContactAction = action
        pendingContactQuery = query.trim()
        pendingContactMessage = message.trim()
        val directNumber = query.trim().replace(Regex("[^+0-9]"), "")
        if (directNumber.length >= 7 && query.trim().matches(Regex("[+0-9() .-]{7,}"))) {
            pendingContactName = "Phone number"
            pendingContactNumber = directNumber
            showContactConfirm = true
            return
        }
        if (query.isBlank() || query.equals("isko", true) || query.equals("contact", true)) {
            try { contactPicker.launch(Intent(Intent.ACTION_PICK, android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI)) }
            catch (_: Exception) { Toast.makeText(context, "Contacts picker unavailable", Toast.LENGTH_SHORT).show() }
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            val found = findContactPhone(context, query)
            if (found != null) {
                pendingContactName = found.first
                pendingContactNumber = found.second
                showContactConfirm = true
            } else {
                Toast.makeText(context, "Contact not found. Select it from contacts.", Toast.LENGTH_SHORT).show()
                try { contactPicker.launch(Intent(Intent.ACTION_PICK, android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI)) }
                catch (_: Exception) { Toast.makeText(context, "Contacts picker unavailable", Toast.LENGTH_SHORT).show() }
            }
        } else contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
    }

    MaterialTheme(colorScheme = darkColorScheme(primary = cyan, secondary = violet, background = bg, surface = panel)) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(bg, Color(0xFF0B1426), bg)))) {
            when (page) {
                "chat" -> ChatPage(assistantName, chat, draft, { draft = it }, thinking, listening, status,
                    { page = "home" }, { chat.clear(); chat.add(Message("Chat cleared.", false)); persistChat() },
                    {
                        listening = true; status = "LISTENING"
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                            startVoice(context, voiceLauncher)
                        else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    {
                        val prompt = draft.trim()
                        if (prompt.isNotEmpty() && !thinking) {
                            chat.add(Message(prompt, true)); persistChat(); draft = ""; thinking = true; status = "THINKING"
                            scope.launch {
                                val answer = if (apiKey.isBlank()) "Open Settings and add your Groq API key to enable AI chat. Basic phone commands work without it."
                                else askGroq(apiKey, prompt, assistantName, language, prefs.getString("personality", "Balanced") ?: "Balanced", prefs.getString("response_length", "Medium") ?: "Medium")
                                chat.add(Message(answer, false)); persistChat(); thinking = false; status = "SYSTEM READY"; activity.speak(answer, prefs.getFloat("voice_rate", 1f), prefs.getFloat("voice_pitch", 1f))
                            }
                        }
                    })
                "tools" -> ToolsPage(context, { page = "home" })
                "settings" -> SettingsPage(assistantName, { assistantName = it; prefs.edit().putString("name", it).apply() },
                    greeting, { greeting = it; prefs.edit().putString("greeting", it).apply() },
                    apiKey, { apiKey = it; prefs.edit().putString("groq_key", it).apply() },
                    language, { language = it; prefs.edit().putString("language", it).apply() }, voiceRate, { voiceRate = it; prefs.edit().putFloat("voice_rate", it).apply() }, voicePitch, { voicePitch = it; prefs.edit().putFloat("voice_pitch", it).apply() }, personality, { personality = it; prefs.edit().putString("personality", it).apply() }, responseLength, { responseLength = it; prefs.edit().putString("response_length", it).apply() }, { page = "home" })
                else -> HomePage(assistantName, greeting, status, { page = "chat" }, { page = "settings" }) { command ->
                    val c = command.trim()
                    if (isWakeWordOnly(c)) {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            val serviceIntent = Intent(context, AcruxVoiceService::class.java).setAction(AcruxVoiceService.ACTION_START)
                            try {
                                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) ContextCompat.startForegroundService(context, serviceIntent) else context.startService(serviceIntent)
                                Toast.makeText(context, "ARISE detected. Wake listening started; now speak your command.", Toast.LENGTH_LONG).show()
                                activity.speak("Wake listening started. Command bolo.")
                            } catch (_: Exception) {
                                Toast.makeText(context, "Wake service couldn't start. Open Wake Listening and allow microphone permission.", Toast.LENGTH_LONG).show()
                            }
                        } else {
                            Toast.makeText(context, "Microphone permission is required. Allow it, then say ARISE again.", Toast.LENGTH_LONG).show()
                        }
                    } else if (c.equals("start background listening", true) || c.equals("start wake listening", true)) {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            val serviceIntent = Intent(context, AcruxVoiceService::class.java).setAction(AcruxVoiceService.ACTION_START)
                            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) ContextCompat.startForegroundService(context, serviceIntent) else context.startService(serviceIntent)
                        } else Toast.makeText(context, "Wake Listening tile se microphone permission allow karo", Toast.LENGTH_LONG).show()
                    } else if (c.equals("freeze", true) || c.equals("standby", true)) {
                        context.startService(Intent(context, AcruxVoiceService::class.java).setAction(AcruxVoiceService.ACTION_FREEZE))
                    } else if (c.equals("stop", true) || c.equals("stop listening", true) || c.equals("stop acrux", true)) {
                        context.startService(Intent(context, AcruxVoiceService::class.java).setAction(AcruxVoiceService.ACTION_STOP))
                    } else if (isAccessibilityCommand(c)) {
                        context.sendBroadcast(Intent(AcruxAccessibilityService.ACTION_COMMAND)
                            .putExtra(AcruxAccessibilityService.EXTRA_COMMAND, c))
                        Toast.makeText(context, "ACRUX app-control command: $c", Toast.LENGTH_SHORT).show()
                    } else when {
                        // Natural-language YouTube commands: open, search, or request a song.
                        c.contains("youtube", true) && (c.contains("search", true) || c.contains("play", true) || c.contains("gana", true) || c.contains("song", true) || c.contains("music", true)) -> {
                            val query = c.replace(Regex("(?i)\\byoutube\\b"), "")
                                .replace(Regex("(?i)\\b(search|search for|play|gana|gaana|song|music|par|pe|mein|me|chalao|bajao|khojo|karke|kar ke|karo|karna|please|open|kholo|khol|on|the|a)\\b"), " ")
                                .trim().replace(Regex("\\s+"), " ")
                            launchYouTubeSearch(context, query)
                        }
                        c.contains("youtube", true) && (c.contains("open", true) || c.contains("kholo", true) || c.contains("khol", true)) -> openTarget(context, "YouTube")
                        c.contains("bluetooth", true) && (c.contains("on", true) || c.contains("enable", true) || c.contains("off", true) || c.contains("disable", true) || c.contains("turn", true) || c.contains("chalu", true) || c.contains("band", true)) -> {
                            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
                                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                                bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                            } else requestBluetoothEnable(context)
                        }
                        c.contains("whatsapp", true) && (c.contains("call", true) || c.contains("phone", true) || c.contains("message", true) || c.contains("msg", true) || c.contains("text", true) || c.contains("send", true)) -> {
                            val number = Regex("\\\\+?[0-9][0-9 ()-]{6,}").find(c)?.value.orEmpty().replace(Regex("[^0-9]"), "")
                            val isCall = c.contains("call", true) || c.contains("phone", true)
                            val message = if (isCall) "" else c.substringAfter(number, "").trim()
                                .replace(Regex("(?i)\\\\b(whatsapp|message|msg|text|send|to|please|karo|karna|bhejo|bhejna|ko)\\\\b"), " ").trim()
                            if (number.length >= 7) {
                                if (isCall) launchWhatsAppChat(context, number) else launchWhatsAppMessage(context, number, message)
                            } else Toast.makeText(context, "WhatsApp command mein number bolo, e.g. WhatsApp message 919876543210 Hello", Toast.LENGTH_LONG).show()
                        }
                        (c.contains("call", true) || c.contains("phone", true) || c.contains("message", true) || c.contains("msg", true) || c.contains("sms", true)) &&
                            (c.contains("ko", true) || c.contains("contact", true) || c.contains("mom", true) || c.contains("mother", true) || c.contains("dad", true) || c.contains("mummy", true) || c.contains("papa", true) || c.contains("isko", true)) -> {
                            val action = if (c.contains("call", true) || c.contains("phone", true)) "call" else "message"
                            val messageMatch = if (action == "message") Regex("(?i)^(.+?)\\s+ko\\s+(?:message|msg|sms|text)\\s+(?:(?:karo|bhejo|send karo)\\s*)?(.*)$").find(c) else null
                            val query = messageMatch?.groupValues?.get(1)?.trim() ?: c.replace(Regex("(?i)\\b(call|phone|ring|message|msg|sms|text|isko|contact|ko|lagao|lagana|karo|karna|bhejo|bhejna|send|please|to|par|pe)\\b"), " ")
                                .replace(Regex("\\s+"), " ").trim()
                            val message = messageMatch?.groupValues?.get(2)?.trim().orEmpty()
                            beginContactAction(action, query, message)
                        }
                        c.matches(Regex("(?i)\\s*(call contact|contact call|message contact|msg contact|call lagao|call karo|message karo|msg karo|isko call|isko message|isko msg)\\s*")) -> {
                            beginContactAction(if (c.contains("call", true)) "call" else "message", "")
                        }
                        c.matches(Regex("(?i)\\s*(call|dial|isko call|call this)\\s*")) -> Toast.makeText(context, "Contact/number batao, e.g. call 9876543210", Toast.LENGTH_LONG).show()
                        c.contains("message", true) || c.contains("sms", true) || c.contains("text ", true) || c.contains("msg ", true) || c.contains("isko msg", true) || c.contains("isko message", true) -> {
                            val payload = c.replace(Regex("(?i)^\\s*(send\\s+)?(message|msg|sms|text)\\s+(to\\s+)?"), "")
                                .replace(Regex("(?i)^\\s*isko\\s+(message|msg|sms|text)\\s+"), "").trim()
                            val numberToken = payload.substringBefore(" ").trim()
                            val recipientNumber = numberToken.replace(Regex("[^+0-9]"), "")
                            val message = payload.substringAfter(" ", "").trim()
                            if (recipientNumber.length >= 7 && numberToken.matches(Regex("[+0-9() .-]{7,}"))) {
                                beginContactAction("message", recipientNumber, message)
                            } else if (numberToken.isNotBlank()) {
                                beginContactAction("message", numberToken, message)
                            } else Toast.makeText(context, "Number/contact batao. Example: message 9876543210 Hello", Toast.LENGTH_LONG).show()
                        }
                        c.contains("timer", true) -> {
                            val seconds = parseTimerSeconds(c).coerceIn(1, 86400)
                            try { context.startActivity(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, seconds).putExtra(AlarmClock.EXTRA_MESSAGE, assistantName).putExtra(AlarmClock.EXTRA_SKIP_UI, false)) }
                            catch (_: Exception) { Toast.makeText(context, "Timer app unavailable", Toast.LENGTH_SHORT).show() }
                        }
                        c.contains("alarm", true) -> {
                            val time = Regex("(\\d{1,2})(?::|\\s)(\\d{2})").find(c)
                            val hour = time?.groupValues?.get(1)?.toIntOrNull()
                            val minute = time?.groupValues?.get(2)?.toIntOrNull()
                            val intent = Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_MESSAGE, assistantName).putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                            if (hour != null && minute != null && hour in 0..23 && minute in 0..59) intent.putExtra(AlarmClock.EXTRA_HOUR, hour).putExtra(AlarmClock.EXTRA_MINUTES, minute)
                            try { context.startActivity(intent) } catch (_: Exception) { Toast.makeText(context, "Alarm app unavailable", Toast.LENGTH_SHORT).show() }
                        }
                        c.startsWith("event ", true) || c.startsWith("calendar ", true) || c.contains("create event", true) -> {
                            val title = c.removePrefix("event ").removePrefix("Event ").removePrefix("calendar ").removePrefix("Calendar ").replace("create event", "", true).trim().ifBlank { "ACRUX reminder" }
                            val start = Calendar.getInstance().apply { add(Calendar.HOUR_OF_DAY, 1) }.timeInMillis
                            val end = start + 60 * 60 * 1000L
                            val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).putExtra(CalendarContract.Events.TITLE, title).putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start).putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
                            try { context.startActivity(intent) } catch (_: Exception) { Toast.makeText(context, "Calendar app unavailable", Toast.LENGTH_SHORT).show() }
                        }
                        c.equals("search", true) || c.startsWith("search ", true) || c.startsWith("google ", true) || c.contains("google par", true) || c.contains("google pe", true) || c.contains("search karo", true) -> {
                            val query = c.replace(Regex("(?i)^\\s*(search|google)\\s*"), "")
                                .replace(Regex("(?i)\\b(google\\s*(par|pe)|search\\s*(karo|karna|for)|please|khojo|dhundo)\\b"), " ")
                                .trim().replace(Regex("\\s+"), " ").ifBlank { draft.trim() }
                            if (query.isNotBlank()) try { context.startActivity(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, query)) } catch (_: Exception) { Toast.makeText(context, "Search app unavailable", Toast.LENGTH_SHORT).show() }
                        }
                        c.startsWith("call ", true) || c.startsWith("dial ", true) || c.startsWith("phone ", true) -> {
                            val number = c.replace(Regex("(?i)^\\s*(call|dial|phone)\\s*"), "").trim()
                            val digits = number.replace(Regex("[^+0-9]"), "")
                            if (digits.length >= 7 && number.matches(Regex("[+0-9() .-]{7,}"))) beginContactAction("call", number)
                            else if (number.isNotBlank()) beginContactAction("call", number)
                            else Toast.makeText(context, "Number/contact batao, e.g. call 9876543210", Toast.LENGTH_LONG).show()
                        }
                        c.startsWith("sms ", true) || c.startsWith("text ", true) -> {
                            val payload = c.substringAfter(" ").trim()
                            val number = payload.substringBefore(" ").replace(Regex("[^+0-9]"), "")
                            val message = payload.substringAfter(" ", "").trim()
                            if (number.length >= 3) {
                                try {
                                    val intent = Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("smsto:" + number))
                                    if (message.isNotBlank()) intent.putExtra("sms_body", message)
                                    context.startActivity(intent)
                                } catch (_: Exception) { Toast.makeText(context, "Messaging app unavailable", Toast.LENGTH_SHORT).show() }
                            } else Toast.makeText(context, "Use: sms number message", Toast.LENGTH_SHORT).show()
                        }
                        c.contains("flashlight", true) || c.contains("torch", true) || c.contains("flash light", true) -> {
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                                try {
                                    val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
                                    val cameraId = cameraManager.cameraIdList.firstOrNull { id -> cameraManager.getCameraCharacteristics(id).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                                    if (cameraId != null) { flashlightOn = !flashlightOn; cameraManager.setTorchMode(cameraId, flashlightOn); activity.speak(if (flashlightOn) "Flashlight on" else "Flashlight off") }
                                    else Toast.makeText(context, "Flashlight unavailable", Toast.LENGTH_SHORT).show()
                                } catch (_: Exception) { Toast.makeText(context, "Couldn't control flashlight", Toast.LENGTH_SHORT).show() }
                            } else flashlightPermissionLauncher.launch(Manifest.permission.CAMERA)
                        }
                        c.contains("volume up", true) || c.contains("volume badhao", true) || c.contains("awaaz badhao", true) -> {
                            (context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager).adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_RAISE, android.media.AudioManager.FLAG_SHOW_UI)
                            activity.speak("Volume increased")
                        }
                        c.contains("volume down", true) || c.contains("volume kam", true) || c.contains("awaaz kam", true) -> {
                            (context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager).adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_LOWER, android.media.AudioManager.FLAG_SHOW_UI)
                            activity.speak("Volume decreased")
                        }
                        c.contains("mute", true) || c.contains("sound band", true) -> {
                            (context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager).adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_MUTE, android.media.AudioManager.FLAG_SHOW_UI)
                            activity.speak("Media muted")
                        }
                        c.contains("accessibility settings", true) || c.contains("accessibility kholo", true) || c.contains("app control settings", true) -> launchSystemSetting(context, android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        c.contains("battery settings", true) || c.contains("battery kholo", true) -> launchSystemSetting(context, android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS)
                        c.contains("location settings", true) || c.contains("location kholo", true) -> launchSystemSetting(context, android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                        c.contains("date time settings", true) || c.contains("date and time settings", true) -> launchSystemSetting(context, android.provider.Settings.ACTION_DATE_SETTINGS)
                        c.contains("language settings", true) || c.contains("languages settings", true) -> launchSystemSetting(context, android.provider.Settings.ACTION_LOCALE_SETTINGS)
                        c.contains("security settings", true) -> launchSystemSetting(context, android.provider.Settings.ACTION_SECURITY_SETTINGS)
                        c.contains("notification settings", true) -> launchSystemSetting(context, android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        c.matches(Regex("(?i)\\s*(settings|settings kholo|open settings)\\s*")) -> launchSystemSetting(context, android.provider.Settings.ACTION_SETTINGS)
                        c.contains("wifi settings", true) || c.contains("wi-fi settings", true) -> launchSystemSetting(context, android.provider.Settings.ACTION_WIFI_SETTINGS)
                        c.contains("bluetooth settings", true) -> launchSystemSetting(context, android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)
                        c.contains("display settings", true) -> launchSystemSetting(context, android.provider.Settings.ACTION_DISPLAY_SETTINGS)
                        c.contains("sound settings", true) || c.contains("volume settings", true) -> launchSystemSetting(context, android.provider.Settings.ACTION_SOUND_SETTINGS)
                        c.contains("app settings", true) || c.contains("application settings", true) -> launchSystemSetting(context, android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:" + context.packageName)
                        c.equals("tools", true) || c.contains("notes", true) || c.contains("calculator", true) -> page = "tools"
                        c.startsWith("open ", true) || c.endsWith(" kholo", true) || c.endsWith(" khol", true) || c.endsWith(" open", true) -> openTarget(context, extractAppTarget(c))
                        else -> {
                            page = "chat"
                            draft = ""
                            if (c.isNotBlank() && !thinking) {
                                chat.add(Message(c, true)); persistChat(); thinking = true; status = "THINKING"
                                scope.launch {
                                    val answer = if (apiKey.isBlank()) "Open Settings and add your Groq API key to enable AI chat. Basic phone commands work without it."
                                    else askGroq(apiKey, c, assistantName, language, prefs.getString("personality", "Balanced") ?: "Balanced", prefs.getString("response_length", "Medium") ?: "Medium")
                                    chat.add(Message(answer, false)); persistChat(); thinking = false; status = "SYSTEM READY"
                                    activity.speak(answer, prefs.getFloat("voice_rate", 1f), prefs.getFloat("voice_pitch", 1f))
                                }
                            }
                        }
                    }
                }
            }
            if (showContactConfirm) {
                AlertDialog(
                    onDismissRequest = { showContactConfirm = false },
                    title = { Text("Confirm contact") },
                    text = { Text(if (pendingContactAction == "call") "ACRUX: ${pendingContactName} ko call karun? Number: ${pendingContactNumber}" else if (pendingContactMessage.isNotBlank()) "ACRUX: ${pendingContactName} ko yeh SMS bhejun?\\n\\n${pendingContactMessage}" else "ACRUX: ${pendingContactName} ke liye SMS compose karun? Number: ${pendingContactNumber}") },
                    confirmButton = {
                        TextButton(onClick = {
                            showContactConfirm = false
                            if (pendingContactAction == "call") {
                                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
                                    try { context.startActivity(Intent(Intent.ACTION_CALL, android.net.Uri.parse("tel:" + pendingContactNumber))) }
                                    catch (_: Exception) { Toast.makeText(context, "Call couldn't be started", Toast.LENGTH_SHORT).show() }
                                } else callPermissionLauncher.launch(Manifest.permission.CALL_PHONE)
                            } else if (pendingContactMessage.isNotBlank()) {
                                if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) {
                                    val sent = sendSmsNow(context, pendingContactNumber, pendingContactMessage)
                                    Toast.makeText(context, if (sent) "SMS send requested" else "SMS couldn't be sent", Toast.LENGTH_LONG).show()
                                    if (sent) activity.speak("SMS send requested")
                                } else smsPermissionLauncher.launch(Manifest.permission.SEND_SMS)
                            } else {
                                try { context.startActivity(Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("smsto:" + pendingContactNumber))) }
                                catch (_: Exception) { Toast.makeText(context, "Messaging app unavailable", Toast.LENGTH_SHORT).show() }
                            }
                        }) { Text("Yes, continue") }
                    },
                    dismissButton = { TextButton(onClick = { showContactConfirm = false }) { Text("Cancel") } }
                )
            }
        }
    }
}

@Composable
private fun HomePage(name: String, greeting: String, status: String, onChat: () -> Unit, onSettings: () -> Unit, onCommand: (String) -> Unit) {
    var command by remember { mutableStateOf("") }
    val context = androidx.compose.ui.platform.LocalContext.current
    fun startWakeService() {
        val serviceIntent = Intent(context, AcruxVoiceService::class.java).setAction(AcruxVoiceService.ACTION_START)
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) ContextCompat.startForegroundService(context, serviceIntent)
            else context.startService(serviceIntent)
            Toast.makeText(context, "ACRUX wake-word foreground service started", Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
            Toast.makeText(context, "Wake service could not start. Open app and try again.", Toast.LENGTH_LONG).show()
        }
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { startWakeService() }
    val wakePermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            if (android.os.Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            else startWakeService()
        } else Toast.makeText(context, "Microphone permission is required for wake listening", Toast.LENGTH_LONG).show()
    }
    DisposableEffect(context, onCommand) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val payload = intent?.getStringExtra(AcruxVoiceService.EXTRA_COMMAND).orEmpty()
                when (intent?.action) {
                    AcruxVoiceService.ACTION_VOICE_COMMAND -> if (payload.isNotBlank()) onCommand(payload)
                    AcruxVoiceService.ACTION_SPEAK -> if (payload.isNotBlank()) (context as? MainActivity)?.speak(payload)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(AcruxVoiceService.ACTION_VOICE_COMMAND)
            addAction(AcruxVoiceService.ACTION_SPEAK)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { try { context.unregisterReceiver(receiver) } catch (_: Exception) { } }
    }
    val voiceCommandLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty().trim()
            if (spoken.isNotBlank()) onCommand(spoken)
            else Toast.makeText(context, "Command sunai nahi diya, dobara bolo", Toast.LENGTH_SHORT).show()
        }
    }
    val voicePermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak a command to ACRUX")
            }
            try { voiceCommandLauncher.launch(intent) } catch (_: Exception) { Toast.makeText(context, "Voice input couldn't start", Toast.LENGTH_SHORT).show() }
        } else Toast.makeText(context, "Microphone permission denied", Toast.LENGTH_SHORT).show()
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("ACRUX  /  PERSONAL AI", color = cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                Text("Control Center", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            }
            IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "Settings", tint = muted) }
        }
        Box(Modifier.fillMaxWidth().height(230.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(210.dp).background(Brush.radialGradient(listOf(Color(0x5533DFFF), Color(0x228A7CFF), Color.Transparent)), CircleShape))
            Surface(Modifier.size(168.dp), shape = CircleShape, color = Color(0xFF0D1B30), border = androidx.compose.foundation.BorderStroke(2.dp, cyan.copy(alpha = .75f))) {
                Box(contentAlignment = Alignment.Center) { Text("A", color = cyan, fontSize = 70.sp, fontWeight = FontWeight.Light) }
            }
            Column(Modifier.align(Alignment.BottomCenter), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(status, color = cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                Text("CORE ONLINE", color = muted, fontSize = 10.sp)
            }
        }
        Text("Hello, Operator", color = muted, fontSize = 14.sp)
        Text(greeting, color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth().background(panel, RoundedCornerShape(18.dp)).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Terminal, null, tint = cyan)
            TextField(command, { command = it }, Modifier.weight(1f), placeholder = { Text("Ask ACRUX or type command", color = muted) },
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Color.Transparent, unfocusedBorderColor = Color.Transparent, focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent))
            IconButton(onClick = { voicePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }) { Icon(Icons.Default.Mic, "Speak command", tint = cyan) }
            IconButton(onClick = { if (command.isNotBlank()) { onCommand(command); command = "" } }) { Icon(Icons.Default.Send, "Run command", tint = cyan) }
        }
        Spacer(Modifier.height(18.dp))
        Text("QUICK ACCESS", color = muted, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Tile("AI CHAT", Icons.Default.Chat, Modifier.weight(1f), onChat)
            Tile("WEB SEARCH", Icons.Default.Search, Modifier.weight(1f)) { onCommand("search") }
            Tile("5-MIN TIMER", Icons.Default.Timer, Modifier.weight(1f)) { onCommand("timer") }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Tile("NOTES + CALC", Icons.Default.EditNote, Modifier.weight(1f)) { onCommand("tools") }
            Tile("SETTINGS", Icons.Default.Settings, Modifier.weight(1f)) { onSettings() }
            Tile("WAKE LISTENING", Icons.Default.Mic, Modifier.weight(1f)) {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    if (android.os.Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else startWakeService()
                } else wakePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Tile("APP CONTROL", Icons.Default.TouchApp, Modifier.weight(1f)) { onCommand("accessibility settings") }
            Tile("VOICE COMMAND", Icons.Default.Mic, Modifier.weight(1f)) { voicePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
            Tile("FREEZE / STOP", Icons.Default.Pause, Modifier.weight(1f)) { onCommand("freeze") }
        }
        Spacer(Modifier.height(16.dp))
        Spacer(Modifier.height(14.dp))
        Surface(color = panel, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().clickable { onSettings() }) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Tune, null, tint = violet); Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) { Text("Personalize " + name, color = Color.White, fontWeight = FontWeight.SemiBold); Text("Name, greeting, language & AI setup", color = muted, fontSize = 12.sp) }
                Icon(Icons.Default.ChevronRight, null, tint = muted)
            }
        }
        Spacer(Modifier.height(14.dp))
        Text("Wake Listening runs as a foreground microphone service with a persistent notification. Say ARISE / ACRUX to start a command session, FREEZE for standby, and STOP LISTENING to end it. Enable App Control in Accessibility settings for tap/type/scroll across apps.", color = muted, fontSize = 12.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Tile(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier, action: () -> Unit) {
    Surface(color = panel, shape = RoundedCornerShape(16.dp), modifier = modifier.clickable { action() }) {
        Column(Modifier.padding(vertical = 16.dp, horizontal = 5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, tint = cyan, modifier = Modifier.size(25.dp)); Spacer(Modifier.height(8.dp))
            Text(title, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun ChatPage(name: String, messages: List<Message>, draft: String, onDraft: (String) -> Unit, busy: Boolean, listening: Boolean, status: String, back: () -> Unit, clearChat: () -> Unit, mic: () -> Unit, send: () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = back) { Icon(Icons.Default.ArrowBack, null, tint = cyan) }
            Column(Modifier.weight(1f)) { Text(name, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold); Text(if (busy) "PROCESSING..." else status, color = cyan, fontSize = 10.sp) }
            IconButton(onClick = clearChat) { Icon(Icons.Default.DeleteSweep, "Clear chat history", tint = violet) }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 14.dp), contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(messages) { message ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (message.user) Arrangement.End else Arrangement.Start) {
                    Surface(color = if (message.user) Color(0xFF17334A) else panel, shape = RoundedCornerShape(16.dp), modifier = Modifier.widthIn(max = 320.dp)) {
                        Text(message.text, Modifier.padding(14.dp), color = Color.White, fontSize = 14.sp)
                    }
                }
            }
            if (busy) item { Text(name + " is thinking…", color = cyan, fontSize = 12.sp) }
        }
        Row(Modifier.fillMaxWidth().background(panel).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = mic) { Icon(if (listening) Icons.Default.Mic else Icons.Default.MicNone, "Voice input", tint = if (listening) cyan else muted) }
            TextField(draft, onDraft, Modifier.weight(1f), placeholder = { Text("Message " + name + "…", color = muted) },
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Color.Transparent, unfocusedBorderColor = Color.Transparent, focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent))
            IconButton(onClick = send, enabled = !busy) { Icon(Icons.Default.Send, "Send", tint = cyan) }
        }
    }
}

@Composable
private fun SettingsPage(name: String, setName: (String) -> Unit, greeting: String, setGreeting: (String) -> Unit, apiKey: String, setKey: (String) -> Unit, language: String, setLanguage: (String) -> Unit, voiceRate: Float, setVoiceRate: (Float) -> Unit, voicePitch: Float, setVoicePitch: (Float) -> Unit, personality: String, setPersonality: (String) -> Unit, responseLength: String, setResponseLength: (String) -> Unit, back: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) { IconButton(onClick = back) { Icon(Icons.Default.ArrowBack, null, tint = cyan) }; Text("Settings", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold) }
        Spacer(Modifier.height(12.dp))
        Text("ASSISTANT IDENTITY", color = cyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        OutlinedTextField(name, setName, label = { Text("Assistant name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(greeting, setGreeting, label = { Text("Greeting") }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(16.dp)); Text("LANGUAGE", color = cyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Box {
            OutlinedButton(onClick = { menu = true }, modifier = Modifier.fillMaxWidth()) { Text("Language: " + language); Spacer(Modifier.weight(1f)); Icon(Icons.Default.ArrowDropDown, null) }
            DropdownMenu(menu, { menu = false }) { listOf("Auto", "English", "Hindi", "Hinglish").forEach { item -> DropdownMenuItem(text = { Text(item) }, onClick = { setLanguage(item); menu = false }) } }
        }
        Spacer(Modifier.height(16.dp)); Text("VOICE OUTPUT", color = cyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Text("Speech speed: ${String.format(Locale.US, "%.1f", voiceRate)}x", color = muted, fontSize = 12.sp)
        Slider(value = voiceRate, onValueChange = setVoiceRate, valueRange = 0.6f..1.5f)
        Text("Voice pitch: ${String.format(Locale.US, "%.1f", voicePitch)}x", color = muted, fontSize = 12.sp)
        Slider(value = voicePitch, onValueChange = setVoicePitch, valueRange = 0.7f..1.4f)
        Spacer(Modifier.height(16.dp)); Text("AI PERSONALITY", color = cyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        var personalityMenu by remember { mutableStateOf(false) }
        Box {
            OutlinedButton(onClick = { personalityMenu = true }, modifier = Modifier.fillMaxWidth()) { Text("Style: " + personality); Spacer(Modifier.weight(1f)); Icon(Icons.Default.ArrowDropDown, null) }
            DropdownMenu(personalityMenu, { personalityMenu = false }) { listOf("Balanced", "Professional", "Friendly", "Witty", "Calm", "Concise").forEach { item -> DropdownMenuItem(text = { Text(item) }, onClick = { setPersonality(item); personalityMenu = false }) } }
        }
        var lengthMenu by remember { mutableStateOf(false) }
        Box {
            OutlinedButton(onClick = { lengthMenu = true }, modifier = Modifier.fillMaxWidth()) { Text("Response length: " + responseLength); Spacer(Modifier.weight(1f)); Icon(Icons.Default.ArrowDropDown, null) }
            DropdownMenu(lengthMenu, { lengthMenu = false }) { listOf("Short", "Medium", "Detailed").forEach { item -> DropdownMenuItem(text = { Text(item) }, onClick = { setResponseLength(item); lengthMenu = false }) } }
        }
        Text("These preferences affect future AI replies.", color = muted, fontSize = 12.sp)
        Spacer(Modifier.height(16.dp)); Text("GROQ AI CONNECTION", color = cyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Text("API key is stored in this app's private preferences. Do not share it or commit it to GitHub.", color = muted, fontSize = 12.sp)
        OutlinedTextField(apiKey, setKey, label = { Text("Groq API key") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        Text("Model: openai/gpt-oss-120b. Internet required for AI chat.", color = muted, fontSize = 12.sp)
        Spacer(Modifier.height(16.dp)); Text("PRIVACY", color = cyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Text("Microphone is requested only when you tap voice input. This build uses Android speech recognition and does not save raw audio. Background wake-word listening is not active yet.", color = muted, fontSize = 13.sp)
    }
}

private fun sendSmsNow(context: Context, number: String, message: String): Boolean {
    if (number.isBlank() || message.isBlank()) return false
    return try {
        val smsManager = android.telephony.SmsManager.getDefault()
        val parts = smsManager.divideMessage(message)
        if (parts.size > 1) smsManager.sendMultipartTextMessage(number, null, parts, null, null)
        else smsManager.sendTextMessage(number, null, message, null, null)
        true
    } catch (_: Exception) { false }
}

private fun findContactPhone(context: Context, query: String): Pair<String, String>? {
    val needle = query.lowercase(Locale.ROOT).trim()
    if (needle.isBlank()) return null
    return try {
        context.contentResolver.query(
            android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(0).orEmpty()
                val number = cursor.getString(1)?.replace(Regex("[^+0-9]"), "").orEmpty()
                val normalized = name.lowercase(Locale.ROOT)
                if (number.length >= 3 && (normalized == needle || normalized.contains(needle))) return Pair(name, number)
            }
            null
        }
    } catch (_: Exception) { null }
}

private fun startVoice(context: Context, launcher: androidx.activity.result.ActivityResultLauncher<Intent>) {
    if (!SpeechRecognizer.isRecognitionAvailable(context)) { Toast.makeText(context, "Speech recognition unavailable", Toast.LENGTH_LONG).show(); return }
    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to ACRUX")
    }
    try { launcher.launch(intent) } catch (_: Exception) { Toast.makeText(context, "Voice input couldn't start", Toast.LENGTH_SHORT).show() }
}

private fun isWakeWordOnly(phrase: String): Boolean {
    val normalized = phrase.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
    return normalized in setOf("arise", "aris", "acrux", "acruy", "acrex", "across", "a crux", "a rise")
}

private fun isAccessibilityCommand(command: String): Boolean {
    val c = command.lowercase(Locale.ROOT).trim()
    return c.startsWith("tap ") || c.startsWith("click ") || c.startsWith("press ") ||
        c.startsWith("type ") || c.startsWith("write ") || c.startsWith("likho ") ||
        c.startsWith("scroll ") || c == "back" || c == "go back" || c == "peeche jao" ||
        c == "home" || c == "home screen" || c == "recents" || c == "recent apps" ||
        c == "send" || c == "send message" || c == "bhej do" || c == "bhejo" ||
        c.startsWith("select ") || c.startsWith("open chat") || c.startsWith("chat kholo")
}
private fun extractAppTarget(command: String): String {
    return command
        .replace(Regex("(?i)^\\s*(please\\s+)?(open|launch|start|chalao|kholo|khol)\\s+"), "")
        .replace(Regex("(?i)\\s+(please\\s+)?(kholo|khol|open|launch|start)\\s*$"), "")
        .replace(Regex("(?i)\\s+(app|application)\\s*$"), "")
        .replace(Regex("(?i)^\\s*(mere phone ka|phone ka|my)\\s+"), "")
        .trim()
}

private fun openTarget(context: Context, target: String) {
    if (target.isBlank()) return
    try {
        val normalized = target.lowercase(Locale.ROOT).trim()
        if (normalized in listOf("camera", "camera app", "photo")) {
            context.startActivity(Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE))
            return
        }
        val knownPackages = mapOf(
            "youtube" to "com.google.android.youtube",
            "whatsapp" to "com.whatsapp",
            "instagram" to "com.instagram.android",
            "chrome" to "com.android.chrome",
            "google chrome" to "com.android.chrome",
            "maps" to "com.google.android.apps.maps",
            "google maps" to "com.google.android.apps.maps",
            "gmail" to "com.google.android.gm",
            "spotify" to "com.spotify.music",
            "facebook" to "com.facebook.katana",
            "telegram" to "org.telegram.messenger"
        )
        val packageName = knownPackages[normalized]
        if (packageName != null) {
            val launch = context.packageManager.getLaunchIntentForPackage(packageName)
            if (launch != null) { context.startActivity(launch); return }
        }
        val apps = context.packageManager.getInstalledApplications(PackageManager.GET_META_DATA)
        val found = apps.firstOrNull { context.packageManager.getApplicationLabel(it).toString().lowercase(Locale.ROOT).contains(normalized) }
        if (found != null) {
            val launch = context.packageManager.getLaunchIntentForPackage(found.packageName)
            if (launch != null) { context.startActivity(launch); return }
        }
        val link = if (target.startsWith("http://") || target.startsWith("https://")) target else "https://" + target
        context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(link)))
    } catch (_: Exception) { Toast.makeText(context, "Couldn't open " + target, Toast.LENGTH_SHORT).show() }
}

private suspend fun askGroq(key: String, prompt: String, name: String, language: String, personality: String, responseLength: String): String = withContext(Dispatchers.IO) {
    var conn: HttpURLConnection? = null
    try {
        conn = URL("https://api.groq.com/openai/v1/chat/completions").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"; conn.connectTimeout = 20000; conn.readTimeout = 30000; conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("Authorization", "Bearer " + key)
        val lang = if (language == "Auto") "the user's language" else language
        val style = when (personality) { "Professional" -> "Use a polished, professional tone."; "Friendly" -> "Use a warm, friendly tone without being overly familiar."; "Witty" -> "Use light, appropriate wit when it fits."; "Calm" -> "Use a calm, reassuring and clear tone."; "Concise" -> "Be especially direct and brief."; else -> "Use a balanced, clear and helpful tone." }
        val length = when (responseLength) { "Short" -> "Answer in a few sentences."; "Detailed" -> "Give a thorough, well-organized answer when useful."; else -> "Use moderate detail." }
        val system = "You are " + name + ", a helpful Android assistant. Be honest about actions and never claim an action succeeded unless the app actually did it. Reply in " + lang + ". " + style + " " + length
        val payload = JSONObject().put("model", "openai/gpt-oss-120b")
            .put("messages", JSONArray().put(JSONObject().put("role", "system").put("content", system)).put(JSONObject().put("role", "user").put("content", prompt)))
            .put("temperature", 0.7).put("max_tokens", when (responseLength) { "Short" -> 350; "Detailed" -> 1400; else -> 700 }).toString()
        conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val response = stream.bufferedReader().use { it.readText() }
        if (code !in 200..299) {
            val detail = try { JSONObject(response).optJSONObject("error")?.optString("message") } catch (_: Exception) { null }
            "AI connection error (" + code + "): " + (detail ?: "Check API key and internet.")
        } else JSONObject(response).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content")?.takeIf { it.isNotBlank() } ?: "AI returned an empty response."
    } catch (e: Exception) { "Couldn't connect to AI: " + (e.localizedMessage ?: "network error") }
    finally { conn?.disconnect() }
}


private fun parseTimerSeconds(command: String): Int {
    val text = command.lowercase(Locale.ROOT)
    val amount = Regex("(\\d+)\\s*(seconds?|secs?|minutes?|mins?|hours?|hrs?)").find(text) ?: return 300
    val value = amount.groupValues[1].toIntOrNull() ?: return 300
    val unit = amount.groupValues[2]
    val multiplier = when { unit.startsWith("hour") || unit.startsWith("hr") -> 3600; unit.startsWith("min") -> 60; else -> 1 }
    return (value.toLong() * multiplier).coerceAtMost(86400L).toInt()
}



private fun requestBluetoothEnable(context: Context) {
    try {
        context.startActivity(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE))
    } catch (_: Exception) {
        try { context.startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) }
        catch (_: Exception) { Toast.makeText(context, "Bluetooth settings unavailable", Toast.LENGTH_SHORT).show() }
    }
}

private fun launchWhatsAppChat(context: Context, number: String) {
    val digits = number.replace(Regex("[^0-9]"), "")
    if (digits.isBlank()) return
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://wa.me/" + digits)).setPackage("com.whatsapp"))
    } catch (_: Exception) {
        try { context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://wa.me/" + digits))) }
        catch (_: Exception) { Toast.makeText(context, "WhatsApp unavailable", Toast.LENGTH_SHORT).show() }
    }
}

private fun launchWhatsAppMessage(context: Context, number: String, message: String) {
    val digits = number.replace(Regex("[^0-9]"), "")
    if (digits.isBlank()) return
    val url = "https://wa.me/" + digits + if (message.isBlank()) "" else "?text=" + java.net.URLEncoder.encode(message, "UTF-8")
    try { context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).setPackage("com.whatsapp")) }
    catch (_: Exception) {
        try { context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
        catch (_: Exception) { Toast.makeText(context, "WhatsApp unavailable", Toast.LENGTH_SHORT).show() }
    }
}

private fun launchYouTubeSearch(context: Context, query: String) {
    val packageName = "com.google.android.youtube"
    try {
        if (query.isBlank()) {
            val launch = context.packageManager.getLaunchIntentForPackage(packageName)
            if (launch != null) { context.startActivity(launch); return }
        } else {
            val searchIntent = Intent(Intent.ACTION_SEARCH).setPackage(packageName).putExtra(SearchManager.QUERY, query)
            try { context.startActivity(searchIntent); return } catch (_: Exception) { }
        }
        val appLaunch = context.packageManager.getLaunchIntentForPackage(packageName)
        if (appLaunch != null) { context.startActivity(appLaunch); return }
    } catch (_: Exception) { }
    try {
        val encoded = java.net.URLEncoder.encode(query, "UTF-8")
        val url = if (query.isBlank()) "https://www.youtube.com" else "https://www.youtube.com/results?search_query=" + encoded
        context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
    } catch (_: Exception) { Toast.makeText(context, "YouTube/search app unavailable", Toast.LENGTH_SHORT).show() }
}

private fun launchSystemSetting(context: Context, action: String, data: String? = null) {
    try {
        val intent = Intent(action)
        if (data != null) intent.data = android.net.Uri.parse(data)
        context.startActivity(intent)
    } catch (_: Exception) {
        Toast.makeText(context, "That settings screen is unavailable", Toast.LENGTH_SHORT).show()
    }
}
