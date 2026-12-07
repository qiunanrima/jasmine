package eu.kanade.tachiyomi.ui.more

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.net.toUri
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.util.system.toast
import logcat.LogPriority
import tachiyomi.core.common.Constants
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR

/** Keeps the APK URI while the user authorizes this app as an installation source. */
class UpdateInstallActivity : ComponentActivity() {

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (canInstall()) install() else finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.UPDATER_ENABLED || intent.data == null) {
            finish()
            return
        }
        if (savedInstanceState != null) return
        if (canInstall()) {
            install()
        } else {
            launchInstaller {
                permissionLauncher.launch(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:$packageName".toUri()),
                )
            }
        }
    }

    private fun canInstall(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
        packageManager.canRequestPackageInstalls()

    private fun install() {
        launchInstaller {
            startActivity(
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(intent.data, Constants.APK_MIME)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                },
            )
        }
        finish()
    }

    private inline fun launchInstaller(block: () -> Unit) {
        try {
            block()
        } catch (e: ActivityNotFoundException) {
            onLaunchFailure(e)
        } catch (e: SecurityException) {
            onLaunchFailure(e)
        }
    }

    private fun onLaunchFailure(error: Exception) {
        logcat(LogPriority.ERROR, error) { "Unable to launch update installation" }
        toast(MR.strings.unknown_error)
        finish()
    }

    companion object {
        fun newIntent(context: Context, uri: Uri): Intent = Intent(context, UpdateInstallActivity::class.java).apply {
            data = uri
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
