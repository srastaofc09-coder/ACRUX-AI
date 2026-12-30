package com.acrux.assistant

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.provider.ContactsContract
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.util.Locale

/** User-enabled accessibility bridge for voice-driven app interaction. */
class AcruxAccessibilityService : AccessibilityService() {
    private var lastObservedPackage: String = ""
    private var lastVisibleLabels: List<String> = emptyList()
    private val commandReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val command = intent?.getStringExtra(EXTRA_COMMAND)?.trim().orEmpty()
            if (command.isNotBlank()) handleCommand(command)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        ContextCompat.registerReceiver(this, commandReceiver, IntentFilter(ACTION_COMMAND), ContextCompat.RECEIVER_NOT_EXPORTED)
        Toast.makeText(this, "ACRUX app-control service enabled", Toast.LENGTH_SHORT).show()
    }
    // Observe foreground app/window changes locally; no screenshots or screen text are uploaded.
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isBlank() || pkg == packageName) return
        lastObservedPackage = pkg
        val root = rootInActiveWindow ?: return
        lastVisibleLabels = collect(root).asSequence()
            .filter { !it.isEditable }
            .map { (it.text?.toString().orEmpty() + " " + it.contentDescription?.toString().orEmpty()).trim() }
            .filter { it.isNotBlank() }.distinct().take(100).toList()
    }
    override fun onInterrupt() { }
    override fun onDestroy() {
        try { unregisterReceiver(commandReceiver) } catch (_: Exception) { }
        super.onDestroy()
    }

    private fun handleCommand(raw: String) {
        val c = raw.lowercase(Locale.ROOT).trim()
        when {
            c == "back" || c == "go back" || c == "peeche jao" -> performGlobalAction(GLOBAL_ACTION_BACK)
            c == "home" || c == "home screen" -> performGlobalAction(GLOBAL_ACTION_HOME)
            c == "recents" || c == "recent apps" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            c.contains("scroll down") || c.contains("neeche scroll") || c == "down" -> scroll(true)
            c.contains("scroll up") || c.contains("upar scroll") || c == "up" -> scroll(false)
            c.startsWith("switch to ") || c.startsWith("go to ") || c.startsWith("navigate to ") -> clickSection(raw.substringAfter(" ").substringAfter(" ").trim())
            c.startsWith("type ") || c.startsWith("write ") || c.startsWith("likho ") -> typeText(raw.substringAfter(' ').trim())
            c.startsWith("call ") || c.startsWith("dial ") || c.startsWith("phone ") -> handleCall(raw.substringAfter(' ').trim())
            c.startsWith("message ") || c.startsWith("msg ") || c.startsWith("sms ") || c.startsWith("text ") -> handleMessage(raw)
            c.startsWith("tap ") || c.startsWith("click ") || c.startsWith("press ") || c.startsWith("select ") ||
                c.startsWith("open chat") || c.startsWith("chat kholo") -> {
                val target = when {
                    c.startsWith("tap ") -> raw.substringAfter(' ').trim()
                    c.startsWith("click ") -> raw.substringAfter(' ').trim()
                    c.startsWith("press ") -> raw.substringAfter(' ').trim()
                    c.startsWith("select ") -> raw.substringAfter(' ').trim()
                    else -> "chat"
                }
                clickText(target)
            }
            c == "send" || c == "send message" || c == "bhej do" || c == "bhejo" ||
                c.startsWith("send this reply") || c.startsWith("send the reply") || c.startsWith("send it") -> sendMessageNow()
            c.contains("first song") || c.contains("first video") || c.contains("pehla gana") || c.contains("pehla gaana") || c.contains("first result") || c.contains("play first") -> clickFirstVideoResult()
            c.startsWith("open ") || c.startsWith("launch ") || c.endsWith(" kholo") -> {
                val target = raw.replace(Regex("(?i)^\\s*(open|launch)\\s+"), "")
                    .replace(Regex("(?i)\\s+kholo$"), "").trim()
                launchApp(target)
            }
            else -> announce("App control: tap [button], type [text], scroll down, back ya send")
        }
    }


    private fun clickFirstVideoResult() {
        val root = rootInActiveWindow ?: run { announce("YouTube screen abhi available nahi hai"); return }
        val nodes = collect(root)
        val match = nodes.firstOrNull { node ->
            val label = (node.text?.toString().orEmpty() + " " + node.contentDescription?.toString().orEmpty()).lowercase(Locale.ROOT)
            (label.contains("video") || label.contains("views") || label.contains(" ago") || label.contains("official") || label.contains("song")) && (node.isClickable || node.parent?.isClickable == true)
        }
        if (match == null) { announce("First video result nahi mila. Search results kholkar dobara bolo."); return }
        val ok = if (match.isClickable) match.performAction(AccessibilityNodeInfo.ACTION_CLICK) else match.parent?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        announce(if (ok) "First visible video result open kar raha hoon" else "First result select nahi ho saka")
    }

    /**
     * Find the actual send control exposed by the messaging app. Some OEM SMS
     * apps expose it as an ImageButton with a content description or resource id,
     * not visible text, so searching only for the word "send" is insufficient.
     */
    private fun sendMessageNow() {
        val root = rootInActiveWindow ?: run { announce("Messaging screen nahi mil rahi"); return }
        val nodes = collect(root)
        val keys = listOf("send", "send_message", "message_send", "send_button", "btn_send", "ic_send", "paper_plane")
        val match = nodes.firstOrNull { node ->
            if (!node.isClickable && node.parent?.isClickable != true) return@firstOrNull false
            val label = (node.text?.toString().orEmpty() + " " +
                node.contentDescription?.toString().orEmpty() + " " +
                node.viewIdResourceName.orEmpty()).lowercase(Locale.ROOT)
            keys.any { label.contains(it) }
        }
        if (match != null) {
            val ok = if (match.isClickable) match.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                else match.parent?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            announce(if (ok) "Send button press kiya. Delivery status check karo." else "Send control mila, lekin app ne tap accept nahi kiya")
            return
        }
        // Only use the keyboard send action when an editable message field is focused.
        val focused = nodes.firstOrNull { it.isEditable && it.isFocused }
        if (focused != null && android.os.Build.VERSION.SDK_INT >= 30) {
            val ok = focused.performAction(AccessibilityNodeInfo.ACTION_IME_ENTER)
            announce(if (ok) "Keyboard send action diya. Message status check karo." else "Send control expose nahi hua; manually send dabao.")
            return
        }
        announce("Send control accessibility mein expose nahi hua. Green send icon manually dabao.")
    }

    private fun clickText(target: String) {
        val needle = target.lowercase(Locale.ROOT).trim()
        val root = rootInActiveWindow ?: run { announce("Foreground app screen nahi mil rahi"); return }
        val nodes = collect(root)
        val match = nodes.firstOrNull { node ->
            val text = node.text?.toString()?.lowercase(Locale.ROOT).orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT).orEmpty()
            (text.contains(needle) || desc.contains(needle)) && (node.isClickable || node.parent?.isClickable == true)
        }
        if (match == null) { announce("'$target' screen par nahi mila"); return }
        val ok = if (match.isClickable) match.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            else match.parent?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        announce(if (ok) "$target tap kiya" else "Tap action app ne accept nahi kiya")
    }

    private fun typeText(text: String) {
        val root = rootInActiveWindow ?: run { announce("Foreground app screen nahi mil rahi"); return }
        val nodes = collect(root)
        val edit = nodes.firstOrNull { it.isFocused && it.isEditable } ?: nodes.firstOrNull { it.isEditable }
        if (edit == null) { announce("Text field nahi mila. Pehle field par tap karo."); return }
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        val ok = edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        announce(if (ok) "Text type kar diya" else "Text field mein type nahi ho saka")
    }


    private fun clickSection(rawTarget: String) {
        val target = rawTarget.lowercase(Locale.ROOT).replace(Regex("\\b(section|tab|page)\\b"), "").trim()
        val candidates = when {
            target.contains("reel") -> listOf("Reels", "Reel")
            target == "dm" || target.contains("direct message") || target.contains("inbox") || target.contains("message") -> listOf("Messages", "Message", "Direct", "Inbox")
            target.contains("home") -> listOf("Home", "Home tab")
            target.contains("profile") -> listOf("Profile", "Your profile")
            target.contains("search") || target.contains("explore") -> listOf("Search", "Explore")
            else -> listOf(rawTarget.trim())
        }
        val ok = candidates.any { clickTextQuiet(it) }
        announce(if (ok) "Opened " + rawTarget else "Current screen par " + rawTarget + " control nahi mila")
    }

    private fun clickTextQuiet(target: String): Boolean {
        val needle = target.lowercase(Locale.ROOT).trim()
        val root = rootInActiveWindow ?: return false
        val match = collect(root).firstOrNull { node ->
            val text = node.text?.toString()?.lowercase(Locale.ROOT).orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT).orEmpty()
            (text == needle || desc == needle || text.contains(needle) || desc.contains(needle)) && (node.isClickable || node.parent?.isClickable == true)
        } ?: return false
        return if (match.isClickable) match.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            else match.parent?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private fun normalizeNumber(value: String): String? {
        if (!value.trim().matches(Regex("[+0-9() .-]{7,}"))) return null
        return value.replace(Regex("[^+0-9]"), "").takeIf { it.count { ch -> ch.isDigit() } >= 7 }
    }

    private fun findContactNumber(query: String): String? {
        val needle = query.lowercase(Locale.ROOT).trim()
        if (needle.isBlank()) return null
        return try {
            contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC")?.use { cursor ->
                var best: String? = null
                while (cursor.moveToNext()) {
                    val name = cursor.getString(0).orEmpty().lowercase(Locale.ROOT)
                    val number = cursor.getString(1).orEmpty()
                    if (name == needle) return number.replace(Regex("[^+0-9]"), "")
                    if (best == null && (name.startsWith(needle) || name.contains(needle))) best = number.replace(Regex("[^+0-9]"), "")
                }
                best
            }
        } catch (_: Exception) { null }
    }

    private fun handleCall(query: String) {
        val number = normalizeNumber(query) ?: findContactNumber(query)
        if (number.isNullOrBlank()) { announce("Contact nahi mila. Contact permission aur naam check karo."); return }
        try {
            startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            announce("Dialer khol diya. Number check karke call button dabao.")
        } catch (_: Exception) { announce("Dialer open nahi ho saka") }
    }

    private fun handleMessage(raw: String) {
        val payload = raw.trim().replace(Regex("(?i)^(message|msg|sms|text)\\s+"), "")
        val numberToken = payload.substringBefore(" ")
        var number = normalizeNumber(numberToken)
        var message = if (number != null) payload.substringAfter(" ", "") else ""
        if (number == null) {
            val needle = payload.lowercase(Locale.ROOT)
            try {
                contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                    null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC")?.use { cursor ->
                    var bestName = ""
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(0).orEmpty()
                        val normalizedName = name.lowercase(Locale.ROOT).trim()
                        if (normalizedName.isNotBlank() && needle.startsWith(normalizedName) &&
                            (needle.length == normalizedName.length || needle[normalizedName.length] == ' ') &&
                            normalizedName.length > bestName.length) {
                            bestName = normalizedName
                            number = cursor.getString(1).orEmpty().replace(Regex("[^+0-9]"), "")
                            message = payload.substring(normalizedName.length).trim()
                        }
                    }
                }
            } catch (_: Exception) { }
        }
        if (number.isNullOrBlank()) { announce("Contact nahi mila. Contact permission aur naam check karo."); return }
        try {
            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(number))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (message.isNotBlank()) intent.putExtra("sms_body", message)
            startActivity(intent)
            announce(if (message.isBlank()) "Message composer khol diya" else "Message draft ready. Check karke send dabao.")
        } catch (_: Exception) { announce("Messaging app open nahi ho saka") }
    }

    private fun scroll(forward: Boolean) {
        val root = rootInActiveWindow ?: run { announce("Foreground app screen nahi mil rahi"); return }
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val target = collect(root).firstOrNull { it.isScrollable }
        val ok = target?.performAction(action) == true || root.performAction(action)
        announce(if (ok) "Scroll kiya" else "Is screen par scroll nahi hua")
    }

    private fun launchApp(target: String) {
        val needle = target.lowercase(Locale.ROOT).trim()
        if (needle.isBlank()) { announce("App ka naam batao"); return }
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val matches = packageManager.queryIntentActivities(intent, 0)
        val chosen = matches.firstOrNull { it.loadLabel(packageManager).toString().lowercase(Locale.ROOT) == needle }
            ?: matches.firstOrNull { it.loadLabel(packageManager).toString().lowercase(Locale.ROOT).contains(needle) }
        if (chosen == null) { announce("$target app nahi mili"); return }
        try {
            val launch = packageManager.getLaunchIntentForPackage(chosen.activityInfo.packageName)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launch)
                announce("${chosen.loadLabel(packageManager)} open kar raha hoon")
            } else announce("Is app ko launch nahi kar sakta")
        } catch (_: Exception) { announce("App open nahi ho saki") }
    }

    private fun collect(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val result = ArrayList<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty() && result.size < 500) {
            val node = queue.removeFirst()
            result.add(node)
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
        }
        return result
    }
    private fun announce(message: String) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }

    companion object {
        const val ACTION_COMMAND = "com.acrux.assistant.ACCESSIBILITY_COMMAND"
        const val EXTRA_COMMAND = "command"
    }
}