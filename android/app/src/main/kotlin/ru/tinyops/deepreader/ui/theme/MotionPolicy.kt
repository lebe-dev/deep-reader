package ru.tinyops.deepreader.ui.theme

/**
 * The motion a screen may run under the system reduced-motion preference.
 *
 * Screens read [LocalReducedMotion] and turn it into a policy once, so tests
 * can assert the decisions without composing the UI.
 */
data class MotionPolicy(
    /** Animated gradient border and loading shimmer. */
    val shimmer: Boolean,
    /** Smooth scroll-to-top and other animated scrolls. */
    val smoothScroll: Boolean,
    /** Expand/collapse, rotation, and spring transitions. */
    val expandAnimations: Boolean
) {
    companion object {
        /** Everything animates. */
        val FULL = MotionPolicy(shimmer = true, smoothScroll = true, expandAnimations = true)

        /** Nothing moves; values jump straight to their target. */
        val REDUCED = MotionPolicy(shimmer = false, smoothScroll = false, expandAnimations = false)
    }
}

/** Maps the reduced-motion flag to the motion the UI may run. */
fun motionPolicy(reducedMotion: Boolean): MotionPolicy = if (reducedMotion) MotionPolicy.REDUCED else MotionPolicy.FULL
