package app.daftar.benchmarks

import androidx.benchmark.macro.*
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalMetricApi::class)
class PerformanceBenchmark {
    @get:Rule val benchmark = MacrobenchmarkRule()
    @Before fun fixture() = prepareFixture()
    private fun compilation(): CompilationMode =
        if (InstrumentationRegistry.getArguments().getString("withBaseline") == "true")
            CompilationMode.Partial(baselineProfileMode = BaselineProfileMode.Require)
        else CompilationMode.None()

    @Test fun coldStartToPin() = benchmark.measureRepeated(
        packageName = TARGET, metrics = listOf(StartupTimingMetric()), compilationMode = compilation(),
        startupMode = StartupMode.COLD, iterations = 5,
        setupBlock = { pressHome() },
    ) { openLocked() }

    @Test fun unlockToDashboardWithTenThousandMovements() = benchmark.measureRepeated(
        packageName = TARGET, metrics = listOf(
            TraceSectionMetric("daftar_unlock_to_home", TraceSectionMetric.Mode.First),
            TraceSectionMetric("daftar_pin_verify", TraceSectionMetric.Mode.First),
            TraceSectionMetric("daftar_database_open", TraceSectionMetric.Mode.First),
            TraceSectionMetric("daftar_attachment_recovery", TraceSectionMetric.Mode.First),
            TraceSectionMetric("daftar_attachment_prepare", TraceSectionMetric.Mode.First),
            TraceSectionMetric("daftar_due_reconcile", TraceSectionMetric.Mode.First),
        ),
        compilationMode = compilation(), iterations = 5,
        setupBlock = { killProcess(); openLocked() },
    ) { unlock() }

    @Test fun transactionScrollWithTenThousandMovements() = benchmark.measureRepeated(
        packageName = TARGET, metrics = listOf(FrameTimingMetric()), compilationMode = compilation(), iterations = 5,
        setupBlock = { killProcess(); openLocked(); unlock(); openTransactions() },
    ) { scrollTransactions() }
}
