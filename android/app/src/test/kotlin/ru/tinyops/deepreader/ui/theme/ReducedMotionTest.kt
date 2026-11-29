package ru.tinyops.deepreader.ui.theme

import android.content.ContentResolver
import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReducedMotionTest {
    private val resolver: ContentResolver =
        ApplicationProvider.getApplicationContext<Context>().contentResolver

    @Test
    fun aZeroAnimatorScaleDisablesShimmerScrollAndExpansion() {
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)

        assertTrue(readReducedMotion(resolver))
        assertEquals(MotionPolicy.REDUCED, motionPolicy(reducedMotion = true))
        val policy = motionPolicy(readReducedMotion(resolver))
        assertFalse(policy.shimmer)
        assertFalse(policy.smoothScroll)
        assertFalse(policy.expandAnimations)
    }

    @Test
    fun aNormalAnimatorScaleKeepsEveryAnimation() {
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)

        assertFalse(readReducedMotion(resolver))
        assertEquals(MotionPolicy.FULL, motionPolicy(reducedMotion = false))
        val policy = motionPolicy(readReducedMotion(resolver))
        assertTrue(policy.shimmer)
        assertTrue(policy.smoothScroll)
        assertTrue(policy.expandAnimations)
    }

    @Test
    fun powerSaveModeDisablesAnimationsAtANormalAnimatorScale() {
        assertTrue(shouldReduceMotion(animationDisabled = false, powerSaveMode = true))
    }

    @Test
    fun normalPowerModeKeepsAnimationsWhenTheAnimatorScaleAllowsThem() {
        assertFalse(shouldReduceMotion(animationDisabled = false, powerSaveMode = false))
    }
}
