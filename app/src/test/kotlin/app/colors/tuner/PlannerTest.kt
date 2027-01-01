package app.colors.tuner

import app.colors.tuner.data.AppRule
import app.colors.tuner.data.Config
import app.colors.tuner.data.Effects
import app.colors.tuner.data.Layer
import app.colors.tuner.data.Method
import app.colors.tuner.data.Processor
import app.colors.tuner.data.Quality
import app.colors.tuner.data.Settings
import app.colors.tuner.engine.Capabilities
import app.colors.tuner.engine.Marker
import app.colors.tuner.engine.Pacer
import app.colors.tuner.engine.Planner
import app.colors.tuner.engine.Renderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlannerTest {
    private val projector = Capabilities(sdk = 31, lowRam = true, rooted = false)
    private val phone = Capabilities(sdk = 36, lowRam = false, rooted = false)

    @Test fun autoPicksTheCheapestRendererThatWorks() {
        fun auto(e: Effects, c: Capabilities) = Planner.renderer(Method.Auto, e, c)
        assertEquals(Renderer.None, auto(Effects.NEUTRAL, phone))
        assertEquals(Renderer.Tint, auto(Effects(brightness = -30), projector))
        assertEquals(Renderer.Live, auto(Effects(saturation = 30), projector))
        assertEquals(Renderer.Root, auto(Effects(saturation = 30), projector.copy(rooted = true)))
        assertEquals(Renderer.Live, auto(Effects(sharpness = 30), projector.copy(rooted = true)))
        assertEquals(Renderer.Tint, auto(Effects(saturation = 30), projector.copy(sdk = 26)))
        assertEquals(Renderer.Root, auto(Effects(sharpness = 30), projector.copy(sdk = 26, rooted = true)))
    }

    @Test fun runsOnTheCpuUnlessToldOtherwise() {
        assertEquals(Processor.Cpu, Config().processor)
        assertEquals(listOf(Processor.Cpu, Processor.Gpu), Processor.entries.toList())
    }

    @Test fun bufferSizes() {
        fun size(w: Int, h: Int, q: Quality, cpu: Boolean, low: Boolean, layer: Layer = Layer.Correction, step: Int = 0) =
            Planner.bufferSize(w, h, q, cpu, low, layer, step)
        assertEquals(852 to 480, size(1920, 1080, Quality.Auto, cpu = true, low = true))
        assertEquals(960 to 540, size(3840, 2160, Quality.Auto, cpu = true, low = false))
        assertEquals(540 to 1200, size(1080, 2400, Quality.Auto, cpu = true, low = false))
        assertEquals(1280 to 720, size(1920, 1080, Quality.Auto, cpu = false, low = true, layer = Layer.Redraw))
        assertEquals(960 to 540, size(1920, 1080, Quality.Auto, cpu = false, low = true, layer = Layer.Redraw, step = 1))
        assertEquals(1280 to 720, size(3840, 2160, Quality.Potato, cpu = false, low = false))
        // Never upscales.
        assertEquals(800 to 480, size(800, 480, Quality.Auto, cpu = false, low = true))
    }

    @Test fun pacingKeepsFilmFramesAndThinsOutFasterOnes() {
        fun drawn(cap: Int, fps: Double): Int {
            val pacer = Pacer(cap)
            return (0 until fps.toInt()).count { i ->
                val now = 1_000_000_000L + (i * 1e9 / fps).toLong()
                (pacer.delayMs(now) == 0L).also { if (it) pacer.drawn(now) }
            }
        }
        assertEquals(23, drawn(30, 23.976))
        assertEquals(30, drawn(30, 30.0))
        assertEquals(30, drawn(30, 60.0))
        assertEquals(60, drawn(60, 120.0))
        assertEquals(60, drawn(0, 60.0))
    }

    @Test fun perAppRules() {
        val c = Config(Effects(contrast = 10), mapOf("a" to AppRule.Bypass, "b" to AppRule.Custom(Effects(hdr = 40))))
        assertEquals(Effects.NEUTRAL, c.effectsFor("a"))
        assertEquals(Effects(hdr = 40), c.effectsFor("b"))
        assertEquals(Effects(contrast = 10), c.effectsFor("other"))
        assertEquals(Effects(contrast = 10), c.effectsFor(null))
        assertEquals(c.rules, Settings.decodeRules(Settings.encodeRules(c.rules)))
        assertEquals(emptyMap<String, AppRule>(), Settings.decodeRules("broken"))
    }

    @Test fun markerSurvivesAnEightyPercentWindow() {
        assertTrue(Marker.Magenta.matches(255, 51, 255)) // over white
        assertTrue(Marker.Magenta.matches(204, 0, 204)) // over black
        assertTrue(Marker.Green.matches(51, 255, 51))
        assertFalse(Marker.Magenta.matches(255, 255, 255))
        assertFalse(Marker.Green.matches(0, 0, 0))
    }
}
