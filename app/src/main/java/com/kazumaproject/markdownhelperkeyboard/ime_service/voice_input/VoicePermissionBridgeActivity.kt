package com.kazumaproject.markdownhelperkeyboard.ime_service.voice_input

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ResultReceiver
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference

/**
 * Transparent activity bridge launched from [IMEService] to request [Manifest.permission.RECORD_AUDIO]
 * (or open App Settings when permanently denied) without pulling the user into the full settings UI.
 */
class VoicePermissionBridgeActivity : ComponentActivity() {

    private var dispatchedResult = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            runCatching { AppPreference.voice_audio_permission_permanently_denied = false }
            finishWithResult(RESULT_GRANTED)
        } else {
            val permanentlyDenied = !ActivityCompat.shouldShowRequestPermissionRationale(
                this,
                Manifest.permission.RECORD_AUDIO,
            )
            runCatching { AppPreference.voice_audio_permission_permanently_denied = permanentlyDenied }
            finishWithResult(
                if (permanentlyDenied) RESULT_DENIED_PERMANENTLY else RESULT_DENIED,
            )
        }
    }

    private val appSettingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        val granted = hasAudioPermission()
        runCatching { AppPreference.voice_audio_permission_permanently_denied = !granted }
        finishWithResult(if (granted) RESULT_GRANTED else RESULT_DENIED_PERMANENTLY)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (hasAudioPermission()) {
            runCatching { AppPreference.voice_audio_permission_permanently_denied = false }
            finishWithResult(RESULT_GRANTED)
            return
        }
        if (savedInstanceState != null) {
            return
        }

        val openSettingsIfDenied = intent.getBooleanExtra(EXTRA_OPEN_SETTINGS_IF_DENIED, true)
        val recordedPermanentlyDenied = runCatching {
            AppPreference.voice_audio_permission_permanently_denied
        }.getOrDefault(false)
        val shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(
            this,
            Manifest.permission.RECORD_AUDIO,
        )

        if (recordedPermanentlyDenied && !shouldShowRationale && openSettingsIfDenied) {
            val settingsIntent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
            )
            runCatching {
                appSettingsLauncher.launch(settingsIntent)
            }.onFailure {
                finishWithResult(RESULT_DENIED_PERMANENTLY)
            }
        } else {
            runCatching { AppPreference.voice_audio_permission_requested_once = true }
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun onDestroy() {
        if (!dispatchedResult && isFinishing) {
            val code = if (hasAudioPermission()) RESULT_GRANTED else RESULT_DENIED
            resultReceiver()?.send(code, Bundle.EMPTY)
        }
        super.onDestroy()
    }

    private fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

    private fun finishWithResult(resultCode: Int) {
        if (dispatchedResult) return
        dispatchedResult = true
        resultReceiver()?.send(resultCode, Bundle.EMPTY)
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    @Suppress("DEPRECATION")
    private fun resultReceiver(): ResultReceiver? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_RECEIVER, ResultReceiver::class.java)
        } else {
            intent.getParcelableExtra(EXTRA_RESULT_RECEIVER)
        }
    }

    companion object {
        const val EXTRA_RESULT_RECEIVER =
            "com.kazumaproject.markdownhelperkeyboard.extra.VOICE_PERMISSION_RESULT_RECEIVER"
        const val EXTRA_OPEN_SETTINGS_IF_DENIED =
            "com.kazumaproject.markdownhelperkeyboard.extra.VOICE_PERMISSION_OPEN_SETTINGS"

        const val RESULT_GRANTED = 1
        const val RESULT_DENIED = 0
        const val RESULT_DENIED_PERMANENTLY = -1

        fun createIntent(
            context: Context,
            resultReceiver: ResultReceiver?,
            openSettingsIfDenied: Boolean = true,
        ): Intent = Intent(context, VoicePermissionBridgeActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            putExtra(EXTRA_OPEN_SETTINGS_IF_DENIED, openSettingsIfDenied)
            if (resultReceiver != null) {
                putExtra(EXTRA_RESULT_RECEIVER, resultReceiver)
            }
        }
    }
}
