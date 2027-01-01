package app.colors.tuner.service

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import app.colors.tuner.data.Method
import app.colors.tuner.data.Settings
import app.colors.tuner.engine.EngineState
import app.colors.tuner.engine.Planner
import app.colors.tuner.engine.Su
import kotlin.concurrent.thread

object Startup {
    /** Turns the filter on, asking for screen capture first when the chosen method needs it. */
    fun start(context: Context) {
        val settings = Settings.get(context)
        // The root question can block on a su prompt, so never ask it on the main thread.
        thread(name = "colors-start") {
            val method = settings.config.value.method
            val rooted = method != Method.Live &&
                method != Method.Tint && Su.granted()
            val caps = Device.capabilities(context, rooted)
            if (Planner.wantsCapture(method, caps)) askForCapture(context) else EffectService.start(context)
        }
    }

    fun askForCapture(context: Context) {
        runCatching {
            context.startActivity(
                Intent(context, CaptureConsentActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
            )
        }.onFailure { Log.w("Colors", "could not open the capture request", it) }
    }

    /** After a reboot, or when the accessibility service comes back. */
    fun resume(context: Context) {
        val settings = Settings.get(context)
        if (!settings.config.value.startOnBoot || !settings.wasRunning || EngineState.flow.value.running) return
        start(context)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) Startup.resume(context.applicationContext)
    }
}

/** Invisible activity that shows the system's capture dialog and hands the answer to the service. */
class CaptureConsentActivity : ComponentActivity() {
    private val request = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            EffectService.start(this, result.resultCode, data)
        } else {
            EngineState.update { it.copy(error = "Screen capture was not allowed, so the live filter cannot run.") }
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val intent = if (Build.VERSION.SDK_INT >= 34) {
            val singleApp = Device.singleAppCapture(this, Settings.get(this).config.value.capture)
            manager.createScreenCaptureIntent(
                if (singleApp) MediaProjectionConfig.createConfigForUserChoice() else MediaProjectionConfig.createConfigForDefaultDisplay(),
            )
        } else {
            manager.createScreenCaptureIntent()
        }
        try {
            request.launch(intent)
        } catch (e: RuntimeException) {
            // Some TV firmware ships without the dialog.
            Log.w("Colors", "no capture dialog", e)
            val message = "This firmware has no screen capture dialog. Use the light overlay or root method."
            EngineState.update { it.copy(error = message) }
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            finish()
        }
    }
}
