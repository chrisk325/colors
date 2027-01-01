package app.colors.tuner.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONException
import org.json.JSONObject

/** How effects reach the screen. */
enum class Method(val label: String, val summary: String) {
    Auto("Automatic", "Picks the lightest way that can show your settings"),
    Live("Live filter", "Every effect, no root. Needs screen capture permission"),
    Root("Root colour matrix", "Runs in the display hardware with almost no cost. No sharpness"),
    Tint("Light overlay", "Dimming and softer contrast only. For the weakest devices"),
}

enum class Processor(val label: String) { Cpu("CPU"), Gpu("GPU") }

/** What the live filter puts on top of the screen. */
enum class Layer(val label: String, val summary: String) {
    Correction(
        "Keep original detail",
        "Adds only the colour change, so the real picture stays visible underneath in its full resolution and " +
            "frame rate. Best for films. Very strong effects can trail slightly behind fast motion.",
    ),
    Redraw(
        "Redraw everything",
        "Replaces the picture with the filtered copy. No trailing, but softer and slightly delayed.",
    ),
}

enum class Quality(val label: String, val scale: Float) {
    Auto("Auto", 0f),
    Full("100%", 1f),
    High("75%", 0.75f),
    Half("50%", 0.5f),
    Potato("33%", 1f / 3f),
}

enum class CaptureMode(val label: String) { Auto("Auto"), Screen("Whole screen"), SingleApp("Single app") }

enum class UiMode(val label: String) { Auto("Auto"), Mobile("Mobile"), Tv("TV") }

data class Config(
    val effects: Effects = Effects.NEUTRAL,
    val rules: Map<String, AppRule> = emptyMap(),
    val method: Method = Method.Auto,
    val processor: Processor = Processor.Cpu,
    val layer: Layer = Layer.Correction,
    val quality: Quality = Quality.Auto,
    /** 0 means "as fast as the screen". */
    val fpsCap: Int = 0,
    val capture: CaptureMode = CaptureMode.Auto,
    val hdrOutput: Boolean = false,
    val startOnBoot: Boolean = false,
    val uiMode: UiMode = UiMode.Auto,
) {
    /** Effective values for the app in the foreground. */
    fun effectsFor(foreground: String?): Effects = when (val rule = rules[foreground]) {
        null -> effects
        AppRule.Bypass -> Effects.NEUTRAL
        is AppRule.Custom -> rule.effects
    }
}

/** Process-wide settings. Small enough that SharedPreferences beats pulling in DataStore. */
class Settings private constructor(private val prefs: SharedPreferences) {
    private val state = MutableStateFlow(load())
    val config: StateFlow<Config> = state.asStateFlow()

    /** Remembers whether the user left the filter on, so it can be restored after a reboot. */
    var wasRunning: Boolean
        get() = prefs.getBoolean("wasRunning", false)
        set(value) = prefs.edit { putBoolean("wasRunning", value) }

    @Synchronized
    fun update(transform: (Config) -> Config) {
        val next = transform(state.value)
        if (next == state.value) return
        state.value = next
        // Sliders fire many times a second, flash storage should not.
        handler.removeCallbacks(write)
        handler.postDelayed(write, 400)
    }

    private val handler = Handler(Looper.getMainLooper())
    private val write = Runnable { save(state.value) }

    private fun load() = Config(
        effects = parse(prefs.getString("effects", null))?.let(Effects::fromJson) ?: Effects.NEUTRAL,
        rules = decodeRules(prefs.getString("rules", null)),
        method = enum("method", Method.Auto),
        processor = enum("processor", Processor.Cpu),
        layer = enum("layer", Layer.Correction),
        quality = enum("quality", Quality.Auto),
        fpsCap = prefs.getInt("fpsCap", 0),
        capture = enum("capture", CaptureMode.Auto),
        hdrOutput = prefs.getBoolean("hdrOutput", false),
        startOnBoot = prefs.getBoolean("startOnBoot", false),
        uiMode = enum("uiMode", UiMode.Auto),
    )

    private fun save(c: Config) = prefs.edit {
        putString("effects", c.effects.toJson().toString())
        putString("rules", encodeRules(c.rules))
        putString("method", c.method.name)
        putString("processor", c.processor.name)
        putString("layer", c.layer.name)
        putString("quality", c.quality.name)
        putInt("fpsCap", c.fpsCap)
        putString("capture", c.capture.name)
        putBoolean("hdrOutput", c.hdrOutput)
        putBoolean("startOnBoot", c.startOnBoot)
        putString("uiMode", c.uiMode.name)
    }

    private inline fun <reified T : Enum<T>> enum(key: String, default: T): T =
        prefs.getString(key, null)?.let { name -> enumValues<T>().firstOrNull { it.name == name } } ?: default

    companion object {
        @Volatile private var instance: Settings? = null

        fun get(context: Context): Settings = instance ?: synchronized(this) {
            instance ?: Settings(
                context.applicationContext.getSharedPreferences("colors", Context.MODE_PRIVATE),
            ).also { instance = it }
        }

        private fun parse(json: String?): JSONObject? = try {
            json?.let(::JSONObject)
        } catch (_: JSONException) {
            null
        }

        fun encodeRules(rules: Map<String, AppRule>): String = JSONObject().apply {
            rules.forEach { (pkg, rule) ->
                put(pkg, if (rule is AppRule.Custom) rule.effects.toJson() else JSONObject.NULL)
            }
        }.toString()

        fun decodeRules(json: String?): Map<String, AppRule> {
            val o = parse(json) ?: return emptyMap()
            return o.keys().asSequence().associateWith { pkg ->
                o.optJSONObject(pkg)?.let { AppRule.Custom(Effects.fromJson(it)) } ?: AppRule.Bypass
            }
        }
    }
}
