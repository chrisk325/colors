package app.colors.tuner.data

import org.json.JSONObject

/** User-facing effect values. HDR and sharpness are 0..100, the rest -100..100; 0 is always neutral. */
data class Effects(
    val hdr: Int = 0,
    val contrast: Int = 0,
    val saturation: Int = 0,
    val brightness: Int = 0,
    val sharpness: Int = 0,
) {
    val isNeutral: Boolean get() = this == NEUTRAL

    operator fun get(kind: EffectKind): Int = when (kind) {
        EffectKind.Hdr -> hdr
        EffectKind.Contrast -> contrast
        EffectKind.Saturation -> saturation
        EffectKind.Brightness -> brightness
        EffectKind.Sharpness -> sharpness
    }

    fun with(kind: EffectKind, value: Int): Effects {
        val v = value.coerceIn(kind.min, kind.max)
        return when (kind) {
            EffectKind.Hdr -> copy(hdr = v)
            EffectKind.Contrast -> copy(contrast = v)
            EffectKind.Saturation -> copy(saturation = v)
            EffectKind.Brightness -> copy(brightness = v)
            EffectKind.Sharpness -> copy(sharpness = v)
        }
    }

    fun toJson(): JSONObject = JSONObject().apply { EffectKind.entries.forEach { put(it.key, get(it)) } }

    companion object {
        val NEUTRAL = Effects()

        fun fromJson(o: JSONObject): Effects =
            EffectKind.entries.fold(NEUTRAL) { acc, kind -> acc.with(kind, o.optInt(kind.key, 0)) }
    }
}

enum class EffectKind(val key: String, val label: String, val min: Int, val max: Int = 100) {
    Hdr("hdr", "HDR", 0),
    Contrast("contrast", "Contrast", -100),
    Saturation("saturation", "Saturation", -100),
    Brightness("brightness", "Brightness", -100),
    Sharpness("sharpness", "Sharpness", 0),
}

enum class Preset(val label: String, val effects: Effects) {
    Off("Original", Effects.NEUTRAL),
    Vivid("Vivid", Effects(hdr = 20, contrast = 15, saturation = 35, sharpness = 20)),
    Hdr("HDR pop", Effects(hdr = 75, contrast = 10, saturation = 15, sharpness = 25)),
    Cinema("Cinema", Effects(hdr = 30, contrast = 10, saturation = -8, brightness = -8)),
    Crisp("Crisp", Effects(contrast = 10, sharpness = 60)),
    Night("Night", Effects(contrast = -10, saturation = -20, brightness = -45)),
}

/** What happens while a given app is in the foreground. */
sealed interface AppRule {
    /** Effects are switched off for this app. */
    data object Bypass : AppRule

    data class Custom(val effects: Effects) : AppRule
}
