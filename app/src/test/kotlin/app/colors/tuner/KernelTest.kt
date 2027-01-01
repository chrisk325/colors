package app.colors.tuner

import app.colors.tuner.data.EffectKind
import app.colors.tuner.data.Effects
import app.colors.tuner.engine.Kernel
import app.colors.tuner.engine.RootMatrix
import app.colors.tuner.engine.Tint
import app.colors.tuner.engine.toColumnMajor4x4
import java.util.Locale
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KernelTest {
    private fun Kernel.map(r: Float, g: Float, b: Float) = FloatArray(3) { i ->
        matrix[i * 3] * r + matrix[i * 3 + 1] * g + matrix[i * 3 + 2] * b + offset
    }

    @Test fun neutralIsIdentity() {
        val k = Kernel.of(Effects.NEUTRAL)
        assertArrayEquals(floatArrayOf(.2f, .5f, .9f), k.map(.2f, .5f, .9f), 1e-5f)
        assertEquals(0f, k.hdr)
        assertEquals(0f, k.sharpen)
    }

    @Test fun saturationKeepsGreysAndMinusHundredIsGrey() {
        for (s in listOf(-100, -40, 60, 100)) {
            assertArrayEquals(floatArrayOf(.4f, .4f, .4f), Kernel.of(Effects(saturation = s)).map(.4f, .4f, .4f), 1e-4f)
        }
        val grey = Kernel.of(Effects(saturation = -100)).map(1f, 0f, 0f)
        assertEquals(grey[0], grey[1], 1e-5f)
        assertEquals(grey[1], grey[2], 1e-5f)
    }

    @Test fun contrastPivotsAroundMidGrey() {
        assertArrayEquals(floatArrayOf(.5f, .5f, .5f), Kernel.of(Effects(contrast = 80)).map(.5f, .5f, .5f), 1e-4f)
        assertTrue(Kernel.of(Effects(contrast = 50)).map(.8f, .8f, .8f)[0] > .8f)
        assertTrue(Kernel.of(Effects(contrast = 50)).map(.2f, .2f, .2f)[0] < .2f)
    }

    @Test fun darkestSettingStaysVisible() {
        val white = Kernel.of(Effects(brightness = -100)).map(1f, 1f, 1f)[0]
        assertTrue("white=$white", white > 0.25f)
    }

    @Test fun columnMajorLayoutMatchesSurfaceFlinger() {
        val k = Kernel.of(Effects(contrast = 30, saturation = 40))
        val m = k.toColumnMajor4x4()
        // Row r of the matrix is m[r], m[4 + r], m[8 + r]; the last column is the offset.
        val v = floatArrayOf(.1f, .6f, .3f)
        val viaMatrix = FloatArray(3) { r -> m[r] * v[0] + m[4 + r] * v[1] + m[8 + r] * v[2] + m[12 + r] }
        assertArrayEquals(k.map(v[0], v[1], v[2]), viaMatrix, 1e-5f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 1f), floatArrayOf(m[3], m[7], m[11], m[15]), 0f)
    }

    @Test fun rootCommandUsesDecimalPointsInEveryLocale() {
        val old = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val cmd = RootMatrix.command(Kernel.of(Effects(contrast = 33)).toColumnMajor4x4())
            assertFalse(cmd.contains(','))
            assertEquals(16, Regex(" f -?\\d").findAll(cmd).count())
        } finally {
            Locale.setDefault(old)
        }
    }

    @Test fun tintEqualsTheKernelForDimmingAndSoftening() {
        for (e in listOf(Effects(brightness = -50), Effects(contrast = -60), Effects(contrast = -30, brightness = -40))) {
            assertTrue(Tint.canShow(e))
            val t = Tint.of(e)
            val k = Kernel.of(e)
            for (x in listOf(0f, .3f, 1f)) {
                assertEquals("$e at $x", k.map(x, x, x)[0], t.gray * t.alpha + x * (1 - t.alpha), 1e-3f)
            }
        }
        assertFalse(Tint.canShow(Effects(contrast = 1)))
        assertFalse(Tint.canShow(Effects(saturation = -1)))
        assertEquals(0f, Tint.of(Effects(brightness = 100, contrast = 100)).alpha, 0f)
    }

    @Test fun effectsClampAndRoundTrip() {
        val e = Effects(hdr = 10, contrast = -20, saturation = 30, brightness = -40, sharpness = 50)
        assertEquals(e, Effects.fromJson(e.toJson()))
        assertEquals(0, Effects().with(EffectKind.Hdr, -50).hdr)
        assertEquals(100, Effects().with(EffectKind.Contrast, 500).contrast)
    }
}
