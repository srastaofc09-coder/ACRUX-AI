package com.acrux.assistant

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject

@Composable
fun ToolsPage(context: Context, back: () -> Unit) {
    val prefs = remember { context.getSharedPreferences("acrux_tools", Context.MODE_PRIVATE) }
    var notes by remember {
        val arr = try { JSONArray(prefs.getString("notes", "[]")) } catch (_: Exception) { JSONArray() }
        mutableStateOf((0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { NoteItem(it.optString("id"), it.optString("title"), it.optString("body")) }
        })
    }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var expression by remember { mutableStateOf("") }
    var calcResult by remember { mutableStateOf("") }
    var tab by remember { mutableIntStateOf(0) }

    fun persist(updated: List<NoteItem>) {
        notes = updated
        val arr = JSONArray()
        updated.forEach { arr.put(JSONObject().put("id", it.id).put("title", it.title).put("body", it.body)) }
        prefs.edit().putString("notes", arr.toString()).apply()
    }
    fun resetEditor() { selectedId = null; title = ""; body = "" }

    Column(Modifier.fillMaxSize().background(Color(0xFF070B16)).statusBarsPadding().navigationBarsPadding().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = back) { Icon(Icons.Default.ArrowBack, null, tint = Color(0xFF53E5FF)) }
            Text("ACRUX TOOLS", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        TabRow(selectedTabIndex = tab, containerColor = Color(0xFF111A2D), contentColor = Color(0xFF53E5FF)) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("NOTES") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("CALCULATOR") })
        }
        if (tab == 0) {
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(title, { title = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Note title") }, singleLine = true)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(body, { body = it }, modifier = Modifier.fillMaxWidth().weight(1f, fill = false), label = { Text("Write a note") }, minLines = 4)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (title.isNotBlank() || body.isNotBlank()) {
                        val id = selectedId ?: System.currentTimeMillis().toString()
                        val item = NoteItem(id, title.ifBlank { "Untitled note" }, body)
                        persist(if (selectedId == null) listOf(item) + notes else notes.map { if (it.id == id) item else it })
                        resetEditor()
                    }
                }, modifier = Modifier.weight(1f)) { Icon(Icons.Default.Save, null); Spacer(Modifier.width(6.dp)); Text("SAVE NOTE") }
                OutlinedButton(onClick = { resetEditor() }) { Text("NEW") }
            }
            Spacer(Modifier.height(12.dp))
            Text("SAVED NOTES (${notes.size})", color = Color(0xFF53E5FF), fontWeight = FontWeight.Bold)
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                items(notes, key = { it.id }) { note ->
                    Surface(color = Color(0xFF111A2D), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().clickable {
                        selectedId = note.id; title = note.title; body = note.body
                    }) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(note.title, color = Color.White, fontWeight = FontWeight.SemiBold)
                                Text(note.body, color = Color(0xFF9AAAC5), maxLines = 2, fontSize = 12.sp)
                            }
                            IconButton(onClick = { persist(notes.filterNot { it.id == note.id }); if (selectedId == note.id) resetEditor() }) {
                                Icon(Icons.Default.Delete, "Delete note", tint = Color(0xFFFF7C8B))
                            }
                        }
                    }
                }
            }
        } else {
            Spacer(Modifier.height(20.dp))
            OutlinedTextField(expression, { expression = it; calcResult = "" }, modifier = Modifier.fillMaxWidth(), label = { Text("Expression (e.g. 12 * (3 + 4))") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true)
            Spacer(Modifier.height(12.dp))
            Button(onClick = { calcResult = calculateSafe(expression) }, modifier = Modifier.fillMaxWidth()) { Text("CALCULATE") }
            Text(calcResult, color = Color(0xFF53E5FF), fontSize = 24.sp, modifier = Modifier.padding(top = 18.dp))
            Text("Supports +, −, ×, ÷, parentheses and decimals. No code execution.", color = Color(0xFF9AAAC5), fontSize = 12.sp)
        }
    }
}

private data class NoteItem(val id: String, val title: String, val body: String)

private fun calculateSafe(input: String): String {
    return try {
        val parser = ArithmeticParser(input)
        val value = parser.parse()
        if (!value.isFinite()) "Invalid result" else value.toString().removeSuffix(".0")
    } catch (_: Exception) { "Check expression" }
}

private class ArithmeticParser(private val text: String) {
    private var pos = 0
    fun parse(): Double {
        val result = expression()
        spaces()
        if (pos != text.length) throw IllegalArgumentException()
        return result
    }
    private fun expression(): Double {
        var value = term()
        while (true) {
            spaces()
            if (take('+')) value += term()
            else if (take('-')) value -= term()
            else return value
        }
    }
    private fun term(): Double {
        var value = factor()
        while (true) {
            spaces()
            if (take('*')) value *= factor()
            else if (take('/')) { val divisor = factor(); if (divisor == 0.0) throw ArithmeticException(); value /= divisor }
            else return value
        }
    }
    private fun factor(): Double {
        spaces()
        if (take('+')) return factor()
        if (take('-')) return -factor()
        if (take('(')) { val value = expression(); spaces(); if (!take(')')) throw IllegalArgumentException(); return value }
        val start = pos
        while (pos < text.length && (text[pos].isDigit() || text[pos] == '.')) pos++
        if (start == pos) throw IllegalArgumentException()
        return text.substring(start, pos).toDouble()
    }
    private fun spaces() { while (pos < text.length && text[pos].isWhitespace()) pos++ }
    private fun take(c: Char): Boolean { if (pos < text.length && text[pos] == c) { pos++; return true }; return false }
}