package com.harsh.shah.saavnmp3.utils

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat

class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                try {
                    val confirmation = requireNotNull(
                        IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                    ) { "Android did not provide an installation confirmation screen." }
                    context.startActivity(confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) {
                    ErrorReports.recordInstallFailure(context, e.stackTraceToString())
                }
            }
            else -> {
                val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                ErrorReports.recordInstallFailure(context, installFailureDetails(status, detail))
            }
        }
    }

    companion object {
        private fun installFailureDetails(status: Int, detail: String?): String = buildString {
            appendLine("Android installer status: $status")
            if (!detail.isNullOrBlank()) appendLine(detail)
            if (status == PackageInstaller.STATUS_FAILURE_CONFLICT) {
                appendLine("If this update uses a different signing certificate, back up your library before reinstalling.")
            }
        }.trimEnd()
    }
}
