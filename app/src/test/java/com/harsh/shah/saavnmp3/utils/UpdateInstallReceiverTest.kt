package com.harsh.shah.saavnmp3.utils

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class UpdateInstallReceiverTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val report = File(context.noBackupFilesDir, "last-install-report.txt")

    @Test
    fun `signature conflict keeps the installer status and message for the next launch`() {
        val result = Intent()
            .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_CONFLICT)
            .putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, "INSTALL_FAILED_UPDATE_INCOMPATIBLE")

        UpdateInstallReceiver().onReceive(context, result)

        val details = report.readText()
        assertTrue(details.contains("Android installer status: ${PackageInstaller.STATUS_FAILURE_CONFLICT}"))
        assertTrue(details.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
        assertTrue(details.contains("back up your library"))
    }

    @Test
    fun `successful install does not create a failure report`() {
        val result = Intent().putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_SUCCESS)

        UpdateInstallReceiver().onReceive(context, result)

        assertFalse(report.exists())
    }
}
