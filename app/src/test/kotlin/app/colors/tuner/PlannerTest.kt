package app.colors.tuner

import app.colors.tuner.data.AppRule
import app.colors.tuner.data.Config
import app.colors.tuner.data.Effects
import app.colors.tuner.data.Method
import app.colors.tuner.data.Processor
import app.colors.tuner.data.Quality
import app.colors.tuner.data.Settings
import app.colors.tuner.engine.Capabilities
import app.colors.tuner.engine.Marker
import app.colors.tuner.engine.Planner
import app.colors.tuner.engine.Renderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlannerTest {
    private val projector = Capabilities(sdk = 31, lowRam = true, cores = 4, rooted = false, hardwareGpu = true)
    private val phone = Capabilities(sdk = 36, lowRam = false, cores = 8, rooted = false, hardwareGpu = true)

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

    @Test fun processorChoiceIsHonoured() {
        assertTrue(Planner.useCpu(Processor.Cpu, phone))
        assertFalse(Planner.useCpu(Processor.Gpu, phone.copy(hardwareGpu = false)))
        assertFalse(Planner.useCpu(Processor.Auto, projector))
        assertTrue(Planner.useCpu(Processor.Auto, phone.copy(hardwareGpu = false)))
    }

    @Test fun bufferSizes() {
        assertEquals(1280 to 720, Planner.bufferSize(1920, 1080, Quality.Auto, cpu = false, lowRam = true, autoStep = 0))
        assertEquals(960 to 540, Planner.bufferSize(1920, 1080, Quality.Auto, cpu = false, lowRam = true, autoStep = 1))
        assertEquals(1080 to 2400, Planner.bufferSize(1080, 2400, Quality.Auto, cpu = false, lowRam = false, autoStep = 0))
        assertEquals(1280 to 720, Planner.bufferSize(3840, 2160, Quality.Potato, cpu = false, lowRam = false, autoStep = 0))
        // Never upscales.
        assertEquals(1024 to 600, Planner.bufferSize(1024, 600, Quality.Auto, cpu = false, lowRam = true, autoStep = 0))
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
