package com.github.ahatem.qtranslate.app.usage

import com.github.ahatem.qtranslate.core.settings.data.Configuration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class UsageActivityReporterTest {
    @Test
    fun `тысяча переводов и перезапуск отправляют одно событие а следующие сутки сохраняют ID`() = runTest {
        withStore { store, path ->
            val settings = MutableStateFlow(Configuration.DEFAULT)
            val clock = MutableClock()
            val events = mutableListOf<UsageActivityEvent>()
            fun reporter() = UsageActivityReporter(
                backgroundScope, settings, store, { events += it; true }, "1.2.17", clock,
                { testScheduler.currentTime }, StandardTestDispatcher(testScheduler)
            )
            val first = reporter()
            repeat(1_000) { first.recordSuccessfulTranslation() }
            assertTrue(events.isEmpty())
            assertFalse(Files.exists(path))
            runCurrent()
            repeat(100) { first.recordSuccessfulTranslation(); runCurrent() }
            reporter().recordSuccessfulTranslation()
            runCurrent()
            assertEquals(1, events.size)
            assertEquals("2026-12-10", store.load().lastSentDay)

            clock.value = Instant.parse("2026-12-11T00:00:01Z")
            reporter().recordSuccessfulTranslation()
            runCurrent()
            assertEquals(listOf("2026-12-10", "2026-12-11"), events.map { it.day })
            assertEquals(1, events.map { it.installationId }.distinct().size)
        }
    }

    @Test
    fun `выключенный счётчик не создаёт ID и не запускает сеть`() = runTest {
        withStore { store, path ->
            val settings = MutableStateFlow(Configuration.DEFAULT.copy(shareAnonymousUsage = false))
            var calls = 0
            val reporter = UsageActivityReporter(
                backgroundScope, settings, store, { calls++; true }, "1.2.17",
                dispatcher = StandardTestDispatcher(testScheduler)
            )
            repeat(100) { reporter.recordSuccessfulTranslation() }
            runCurrent()
            assertEquals(0, calls)
            assertFalse(Files.exists(path))
        }
    }

    @Test
    fun `отказ и зависание сервера не подтверждают доставку и не запускают бесконечные повторы`() = runTest {
        withStore { store, _ ->
            val settings = MutableStateFlow(Configuration.DEFAULT)
            val events = mutableListOf<UsageActivityEvent>()
            var accepted = false
            val reporter = UsageActivityReporter(
                backgroundScope, settings, store,
                { events += it; if (!accepted) awaitCancellation() else true },
                "1.2.17", MutableClock(), { testScheduler.currentTime }, StandardTestDispatcher(testScheduler)
            )
            reporter.recordSuccessfulTranslation()
            runCurrent()
            advanceTimeBy(UsageActivityReporter.REPORT_TIMEOUT_MILLIS)
            runCurrent()
            assertNull(store.load().lastSentDay)
            repeat(100) { reporter.recordSuccessfulTranslation(); runCurrent() }
            assertEquals(1, events.size)
            advanceTimeBy(UsageActivityReporter.RETRY_INTERVAL_MILLIS)
            runCurrent()
            assertEquals(1, events.size)
            accepted = true
            reporter.recordSuccessfulTranslation()
            runCurrent()
            assertEquals(2, events.size)
            assertEquals(events.first().installationId, events.last().installationId)
            assertEquals("2026-12-10", store.load().lastSentDay)
        }
    }

    @Test
    fun `выключение статистики отменяет текущую отправку`() = runTest {
        withStore { store, _ ->
            val settings = MutableStateFlow(Configuration.DEFAULT)
            var cancelled = false
            var calls = 0
            val reporter = UsageActivityReporter(
                backgroundScope, settings, store,
                { calls++; try { awaitCancellation() } finally { cancelled = true } },
                "1.2.17", dispatcher = StandardTestDispatcher(testScheduler)
            )
            reporter.recordSuccessfulTranslation()
            runCurrent()
            settings.value = settings.value.copy(shareAnonymousUsage = false)
            runCurrent()
            assertTrue(cancelled)
            repeat(100) { reporter.recordSuccessfulTranslation() }
            runCurrent()
            assertEquals(1, calls)
            assertNull(store.load().lastSentDay)
        }
    }

    @Test
    fun `ошибка ответа сервера сохраняет ID и позволяет повтор после перезапуска`() = runTest {
        withStore { store, path ->
            val settings = MutableStateFlow(Configuration.DEFAULT)
            val events = mutableListOf<UsageActivityEvent>()
            val reporter = UsageActivityReporter(
                backgroundScope, settings, store, { events += it; false }, "1.2.17",
                dispatcher = StandardTestDispatcher(testScheduler)
            )
            reporter.recordSuccessfulTranslation()
            runCurrent()
            assertNull(store.load().lastSentDay)
            val restarted = UsageActivityReporter(
                backgroundScope, settings, UsageActivityStateStore(path), { events += it; true }, "1.2.18",
                dispatcher = StandardTestDispatcher(testScheduler)
            )
            restarted.recordSuccessfulTranslation()
            runCurrent()
            assertEquals(2, events.size)
            assertEquals(events.first().installationId, events.last().installationId)
            assertNotEquals(events.first().appVersion, events.last().appVersion)
        }
    }

    private suspend fun withStore(block: suspend (UsageActivityStateStore, Path) -> Unit) {
        val directory = Files.createTempDirectory("camwork-usage-test-")
        try {
            val path = directory.resolve("datastore/usage.json")
            block(UsageActivityStateStore(path), path)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    private class MutableClock(var value: Instant = Instant.parse("2026-12-10T12:00:00Z")) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = Clock.fixed(value, zone)
        override fun instant(): Instant = value
    }
}
