package com.cloudvault.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentLinkedQueue

object TeleflixLogger {
    private const val MAX_LOG_ENTRIES = 800
    private val logQueue = ConcurrentLinkedQueue<String>()
    private val dateFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

    fun log(tag: String, message: String, isError: Boolean = false) {
        val timestamp = LocalTime.now().format(dateFormatter)
        val entry = "[$timestamp] [$tag] $message"
        
        if (isError) {
            Log.e(tag, message)
        } else {
            Log.d(tag, message)
        }

        logQueue.add(entry)
        while (logQueue.size > MAX_LOG_ENTRIES) {
            logQueue.poll()
        }
    }

    fun getLogList(): List<String> {
        return logQueue.toList()
    }

    fun getLogCount(): Int = logQueue.size

    fun getFormattedLogs(): String {
        val list = logQueue.toList()
        if (list.isEmpty()) {
            return "--- No Diagnostic Logs Recorded Yet ---"
        }
        return list.joinToString("\n")
    }

    fun getFilteredLogs(query: String): String {
        if (query.isBlank()) return getFormattedLogs()
        val lower = query.lowercase()
        val filtered = logQueue.filter { it.lowercase().contains(lower) }
        if (filtered.isEmpty()) {
            return "--- No Logs Matching \"$query\" ---"
        }
        return filtered.joinToString("\n")
    }

    fun copyLogsToClipboard(context: Context): Boolean {
        return try {
            val logs = getFormattedLogs()
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = ClipData.newPlainText("CloudVault Diagnostic Logs", logs)
            clipboard?.setPrimaryClip(clip)
            true
        } catch (e: Exception) {
            Log.e("TeleflixLogger", "Failed to copy logs: ${e.message}")
            false
        }
    }

    fun clearLogs() {
        logQueue.clear()
        log("TeleflixLogger", "Logs cleared by user")
    }

    fun clearLogsOnExit() {
        logQueue.clear()
        Log.d("TeleflixLogger", "Diagnostic logs automatically cleared on app exit")
    }
}
