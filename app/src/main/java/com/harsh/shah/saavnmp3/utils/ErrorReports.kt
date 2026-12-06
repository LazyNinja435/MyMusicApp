package com.harsh.shah.saavnmp3.utils

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.util.AtomicFile
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.harsh.shah.saavnmp3.BuildConfig
import java.io.File

object ErrorReports {
    private const val MAX_DETAILS = 16_000
    private var resumedActivity: Activity? = null
    private var dialog: AlertDialog? = null

    fun installCrashHandler(context: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler() ?: return
        Thread.setDefaultUncaughtExceptionHandler { thread, exception ->
            try {
                val report = "Thread: ${thread.name}\n${exception.stackTraceToString()}"
                save(context, "crash", report)
            } finally {
                previous.uncaughtException(thread, exception)
            }
        }
    }

    fun recordInstallFailure(context: Context, details: String) {
        save(context, "install", details)
        showPendingReport()
    }

    fun onResume(activity: Activity) {
        resumedActivity = activity
        showPendingReport()
    }

    fun onPause(activity: Activity) {
        if (resumedActivity === activity) {
            resumedActivity = null
            dialog?.dismiss()
            dialog = null
        }
    }

    private fun reportFile(context: Context, kind: String) =
        AtomicFile(File(context.noBackupFilesDir, "last-$kind-report.txt"))

    private fun save(context: Context, kind: String, details: String) {
        runCatching {
            val report = "Melotune ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n" +
                "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n\n" +
                details.take(MAX_DETAILS)
            val file = reportFile(context, kind)
            val output = file.startWrite()
            try {
                output.write(report.toByteArray())
                file.finishWrite(output)
            } catch (e: Exception) {
                file.failWrite(output)
            }
        }
    }

    private fun showPendingReport() {
        val activity = resumedActivity ?: return
        if (activity.isFinishing || activity.isDestroyed || dialog?.isShowing == true) return
        val crash = reportFile(activity, "crash")
        val install = reportFile(activity, "install")
        val isCrash = crash.baseFile.exists()
        val file = if (isCrash) crash else install
        val report = runCatching { file.readFully().decodeToString() }.getOrNull() ?: return
        val title = if (isCrash) "Melotune crashed" else "Update failed"
        dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setMessage(report.take(1_000))
            .setPositiveButton("Copy error info") { _, _ ->
                activity.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText(title, report))
                file.delete()
            }
            .setNegativeButton("Dismiss") { _, _ -> file.delete() }
            .create().apply {
                setOnDismissListener { if (dialog === this) dialog = null }
                show()
            }
    }
}
