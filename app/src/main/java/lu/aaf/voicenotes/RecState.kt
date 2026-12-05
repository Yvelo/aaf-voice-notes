package lu.aaf.voicenotes

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Live state shared by the service (writer) and the screen (reader). */
object RecState {
    data class State(
        val serviceRunning: Boolean = false,
        val bubbleShown: Boolean = false,
        val recording: Boolean = false,
        val startedAt: Long = 0L,
        val level: Float = 0f,
        val pending: Int = 0,
        val error: String? = null,
        val lastLines: List<String> = emptyList(),
        val docUrl: String? = null,
    )

    val flow = MutableStateFlow(State())

    fun set(f: (State) -> State) = flow.update(f)

    fun addLine(line: String) = flow.update { it.copy(lastLines = (it.lastLines + line).takeLast(3)) }
}
