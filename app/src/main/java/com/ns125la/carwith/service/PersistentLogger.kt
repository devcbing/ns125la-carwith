package com.ns125la.carwith.service

import android.content.Context
import android.util.Log
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Persists runtime logs to app-private external storage:
 *   /Android/data/<package>/files/logs/carwith-YYYY-MM-DD.log
 *
 * Survives app restarts and device reboots, requires no runtime storage permission,
 * and auto-rotates/prunes old log files to bound disk usage.
 */
class PersistentLogger(context: Context) {

    private val logDir: File = (context.getExternalFilesDir("logs") ?: File(context.filesDir, "logs")).apply {
        if (!exists()) mkdirs()
    }

    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "CarWithLogWriter").apply { isDaemon = true }
    }

    private val dayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private var currentDay: String = ""
    private var writer: BufferedWriter? = null

    val logDirectoryPath: String
        get() = logDir.absolutePath

    init {
        ioExecutor.execute {
            runCatching { pruneOldFiles() }
        }
    }

    fun appendLine(line: String) {
        ioExecutor.execute {
            runCatching {
                val today = dayFormat.format(Date())
                val file = ensureWriterForDay(today)
                writer?.apply {
                    write(line)
                    newLine()
                    flush()
                }
                if (file.length() > MAX_FILE_BYTES) {
                    rotateFile(today, file)
                }
            }.onFailure {
                Log.w(TAG, "Failed to persist log line", it)
            }
        }
    }

    /**
     * Reads up to [maxLines] most recent lines from today's log file so logs remain
     * visible in Settings even after the app restarts.
     */
    fun readRecentLines(maxLines: Int): List<String> {
        return runCatching {
            val todayFile = File(logDir, fileNameForDay(dayFormat.format(Date())))
            if (!todayFile.exists()) return@runCatching emptyList()
            val ring = ArrayDeque<String>(maxLines)
            todayFile.bufferedReader().useLines { seq ->
                seq.forEach { line ->
                    if (ring.size >= maxLines) ring.removeFirst()
                    ring.addLast(line)
                }
            }
            ring.toList()
        }.getOrDefault(emptyList())
    }

    fun clearTodayLog() {
        ioExecutor.execute {
            runCatching {
                closeWriter()
                val todayFile = File(logDir, fileNameForDay(dayFormat.format(Date())))
                if (todayFile.exists()) {
                    todayFile.writeText("")
                }
            }
        }
    }

    fun close() {
        ioExecutor.execute {
            runCatching { closeWriter() }
        }
        ioExecutor.shutdown()
    }

    private fun ensureWriterForDay(day: String): File {
        val file = File(logDir, fileNameForDay(day))
        if (day != currentDay || writer == null) {
            closeWriter()
            currentDay = day
            writer = BufferedWriter(FileWriter(file, true))
            pruneOldFiles()
        }
        return file
    }

    private fun rotateFile(day: String, activeFile: File) {
        closeWriter()
        val backup = File(logDir, "carwith-$day.1.log")
        if (backup.exists()) backup.delete()
        activeFile.renameTo(backup)
        writer = BufferedWriter(FileWriter(activeFile, true))
    }

    private fun closeWriter() {
        runCatching { writer?.flush() }
        runCatching { writer?.close() }
        writer = null
    }

    private fun pruneOldFiles() {
        val files = logDir.listFiles { f -> f.isFile && f.name.endsWith(".log") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        if (files.size > MAX_LOG_FILES) {
            files.drop(MAX_LOG_FILES).forEach { runCatching { it.delete() } }
        }
    }

    private fun fileNameForDay(day: String): String = "carwith-$day.log"

    companion object {
        private const val TAG = "PersistentLogger"
        private const val MAX_FILE_BYTES = 5L * 1024L * 1024L // 5 MB per file
        private const val MAX_LOG_FILES = 10
    }
}
