package dev.iptiv.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates the Baseline Profile: start-up to live TV, opening the guide, scrolling it.
 * Needs a rooted device or an emulator on API 28+, or any device on API 33+. The Fire TV
 * Cube (API 28, not rooted) can run the benchmarks but can not generate the profile.
 *
 *   ./gradlew :app:generateBaselineProfile
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule val rule = BaselineProfileRule()

    @Test fun generate() = rule.collect(packageName = APP, includeInStartupProfile = true) {
        pressHome()
        launchMuted()
        openGuide()
        scrollGuide()
    }
}
