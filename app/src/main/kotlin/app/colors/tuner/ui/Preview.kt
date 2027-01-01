package app.colors.tuner.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import app.colors.tuner.data.Effects
import app.colors.tuner.engine.Kernel
import app.colors.tuner.engine.NativeFilter
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val W = 480
private const val H = 270

/** A sample scene run through the real CPU filter, so it shows exactly what the screen will look like. */
@Composable
fun EffectPreview(effects: Effects, modifier: Modifier = Modifier) {
    val source = remember { sampleScene() }
    val image by produceState<ImageBitmap>(source.asImageBitmap(), effects) {
        value = withContext(Dispatchers.Default) {
            if (effects.isNeutral) return@withContext source.asImageBitmap()
            val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
            NativeFilter.bitmap(source, out, Kernel.of(effects).toArray(correction = false))
            out.asImageBitmap()
        }
    }
    Image(image, "Preview of the current settings", modifier, contentScale = ContentScale.Crop)
}

/** Dusk over hills: soft gradients, deep shadows, bright highlights and fine lines in one picture. */
private fun sampleScene(): Bitmap {
    val bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
    val c = Canvas(bitmap)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.shader = LinearGradient(
        0f, 0f, 0f, 190f,
        intArrayOf(Color.rgb(52, 66, 120), Color.rgb(150, 110, 150), Color.rgb(228, 160, 120), Color.rgb(240, 208, 160)),
        floatArrayOf(0f, 0.45f, 0.8f, 1f), Shader.TileMode.CLAMP,
    )
    c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), p)
    p.shader = RadialGradient(335f, 128f, 90f, Color.argb(220, 255, 240, 200), Color.TRANSPARENT, Shader.TileMode.CLAMP)
    c.drawCircle(335f, 128f, 90f, p)
    p.shader = null
    p.color = Color.rgb(255, 246, 220)
    c.drawCircle(335f, 128f, 20f, p)

    fun ridge(base: Float, height: Float, wave: Float, phase: Float, color: Int) {
        val path = Path().apply {
            moveTo(0f, H.toFloat())
            for (x in 0..W step 4) {
                lineTo(x.toFloat(), base - height * (0.6f * sin(x / wave + phase) + 0.4f * sin(x / (wave * 0.37f) + phase * 2)))
            }
            lineTo(W.toFloat(), H.toFloat())
            close()
        }
        p.color = color
        c.drawPath(path, p)
    }
    ridge(168f, 18f, 60f, 0.4f, Color.rgb(132, 112, 142))
    ridge(190f, 20f, 48f, 2.1f, Color.rgb(84, 92, 112))
    ridge(214f, 16f, 70f, 4.0f, Color.rgb(52, 84, 76))

    // Field rows: fine detail for the sharpness slider.
    p.strokeWidth = 1f
    for (i in 0..60) {
        p.color = if (i % 2 == 0) Color.rgb(76, 116, 78) else Color.rgb(40, 66, 54)
        c.drawLine(i * 10f - 60f, 270f, 120f + i * 4f, 226f, p)
    }
    // A cabin with a lit window and some strong colours.
    p.color = Color.rgb(34, 32, 42)
    c.drawRect(70f, 196f, 126f, 232f, p)
    p.color = Color.rgb(150, 62, 54)
    c.drawPath(Path().apply { moveTo(62f, 198f); lineTo(98f, 172f); lineTo(134f, 198f); close() }, p)
    p.color = Color.rgb(255, 206, 110)
    c.drawRect(88f, 206f, 104f, 220f, p)
    val flowers = intArrayOf(Color.rgb(206, 72, 92), Color.rgb(224, 170, 60), Color.rgb(96, 120, 210), Color.rgb(190, 96, 176))
    for (i in 0 until 26) {
        p.color = flowers[i % flowers.size]
        c.drawCircle(170f + i * 11.7f, 250f + (i * 37 % 15), 3.6f, p)
    }
    return bitmap
}
