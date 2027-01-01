package app.colors.tuner.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Which renderer is producing the picture right now. */
enum class Active(val label: String) {
    Idle("On, nothing to change"),
    Tint("Light overlay"),
    Root("Root colour matrix"),
    Gpu("Live filter, GPU"),
    Cpu("Live filter, CPU"),
}

data class EngineState(
    val running: Boolean = false,
    val active: Active = Active.Idle,
    /** The live filter needs the user to accept screen capture (again). */
    val needsCapture: Boolean = false,
    val error: String? = null,
    /** Something worth knowing that does not stop the filter. */
    val note: String? = null,
    val size: String? = null,
    val fps: Float = 0f,
    val frameMs: Float = 0f,
    val foreground: String? = null,
) {
    companion object {
        private val mutable = MutableStateFlow(EngineState())
        val flow: StateFlow<EngineState> = mutable.asStateFlow()

        fun update(transform: (EngineState) -> EngineState) {
            while (true) {
                val old = mutable.value
                if (mutable.compareAndSet(old, transform(old))) return
            }
        }
    }
}
