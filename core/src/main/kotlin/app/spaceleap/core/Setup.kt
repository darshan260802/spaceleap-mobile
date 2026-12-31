package app.spaceleap.core

import kotlinx.serialization.Serializable

/** The screens of the setup, in the order they are shown. */
enum class SetupStep { PERMISSIONS, MODEL, TALKING, PEOPLE, HANDS_FREE, REPLIES, MEMORY, HABITS, CONTROL, SAFETY, UPDATES, PRIVACY, DONE }

/** Decides when the setup is shown by itself: once on a new phone, and once after updating from a version that didn't have it. */
@Serializable data class SetupProgress(
    /** Finished or skipped. It is never undone, so starting the setup again by hand doesn't bring it back later. */
    val isOver: Boolean = false,
    /** Where to go on, when Android ended the app in between. */
    val step: SetupStep? = null,
) {
    /** The screen to begin with. */
    val start get() = step?.takeIf { !isOver } ?: SetupStep.entries.first()

    fun reached(step: SetupStep) = if (isOver) this else copy(step = step)
    fun ended() = SetupProgress(isOver = true)
}
