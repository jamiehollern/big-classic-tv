package dev.iptiv.baselineprofile

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Frame times while moving through the guide grid with the D-pad. */
@RunWith(AndroidJUnit4::class)
class GuideScrollBenchmark {
    @get:Rule val rule = MacrobenchmarkRule()

    @Test fun scrollGuide() = rule.measureRepeated(
        packageName = APP,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Full(),
        startupMode = StartupMode.WARM,
        iterations = 3,
        setupBlock = {
            launchMuted()
            openGuide()
        },
    ) { scrollGuide() }
}
