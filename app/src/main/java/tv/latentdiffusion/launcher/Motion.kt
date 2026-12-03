package tv.latentdiffusion.launcher

import kotlin.math.max

/**
 * The Animation setting for the parts of Bloom that animate with timed animations (sheets, Settings pages,
 * menus, pills). The home screen's springs read the same speed directly. Calm 0.72×, Normal 1×, Snappy 1.4×,
 * Even snappier 2×.
 */
object Motion {
    @Volatile var speed = 1f

    /** [ms] at the chosen speed. */
    fun ms(ms: Long): Long = max(1L, (ms / speed).toLong())
    fun ms(ms: Int): Long = ms(ms.toLong())
}
