package app.colors.tuner.engine

import android.util.Log
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Colour matrix applied by SurfaceFlinger itself (transaction 1015), normally in the display
 * controller. SurfaceFlinger only accepts it from root or system; adb and Shizuku are refused,
 * because the shell user does not hold HARDWARE_TEST.
 */
class RootMatrix {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "colors-su") }
    @Volatile private var wanted: FloatArray? = null

    /** Coalesces rapid slider moves: only the latest matrix is sent. */
    fun apply(kernel: Kernel, onResult: (Boolean) -> Unit) {
        wanted = kernel.toColumnMajor4x4()
        worker.execute {
            val m = wanted ?: return@execute
            wanted = null
            onResult(run(command(m)))
        }
    }

    /** Restores the system's picture and ends the worker. */
    fun release() {
        wanted = null
        worker.execute { run(RESET) }
        worker.shutdown()
    }

    private fun run(command: String): Boolean {
        val out = Su.run(command) ?: return false
        // A successful call answers with an empty parcel; a refusal carries an error text.
        return out.contains("Parcel(") && !out.contains("not permitted", true) && !out.contains("error", true)
    }

    companion object {
        const val RESET = "service call SurfaceFlinger 1015 i32 0"

        fun command(m: FloatArray) = "service call SurfaceFlinger 1015 i32 1 " +
            m.joinToString(" ") { "f " + String.format(Locale.US, "%.5f", it) }
    }
}

object Su {
    private val paths = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/vendor/bin/su", "/su/bin/su", "/data/adb/ksu/bin/su")

    /** Cheap check that never triggers a root prompt. */
    val present: Boolean by lazy {
        paths.any { File(it).exists() } ||
            System.getenv("PATH").orEmpty().split(':').any { File(it, "su").exists() }
    }

    /** Runs shell lines as root. The script goes through stdin, which every su flavour supports. */
    fun run(script: String, timeoutSec: Long = 20): String? = try {
        val p = ProcessBuilder("su").redirectErrorStream(true).start()
        p.outputStream.use { it.write("$script\nexit\n".toByteArray()) }
        val reader = StringBuilder()
        val pump = Thread { runCatching { p.inputStream.bufferedReader().forEachLine { reader.appendLine(it) } } }
        pump.start()
        if (p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
            pump.join(1000)
            reader.toString().takeIf { p.exitValue() == 0 || it.contains("Parcel(") }
        } else {
            p.destroy()
            null
        }
    } catch (e: Exception) {
        Log.i("Colors", "no root: ${e.message}")
        null
    }

    fun granted(): Boolean = present && run("id")?.contains("uid=0") == true
}
