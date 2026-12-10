package com.github.ahatem.qtranslate.app.usage

import com.github.ahatem.qtranslate.core.settings.data.Configuration
import com.github.ahatem.qtranslate.core.usage.UsageActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.time.Clock
import java.time.LocalDate

@Serializable
internal data class UsageActivityEvent(
    val installationId: String,
    val day: String,
    val appVersion: String,
    val schemaVersion: Int = 1
)

/** Не более одного подтверждённого события в сутки; все операции выполняются вне перевода. */
internal class UsageActivityReporter(
    private val scope: CoroutineScope,
    private val settings: StateFlow<Configuration>,
    private val store: UsageActivityStateStore,
    private val sender: suspend (UsageActivityEvent) -> Boolean,
    private val appVersion: String,
    private val clock: Clock = Clock.systemUTC(),
    private val monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onFailure: (String) -> Unit = {}
) : UsageActivity {
    private val lock = Any()
    private var pending: Job? = null
    private var state: UsageActivityState? = null
    private var retryAfterMillis: Long? = null

    init {
        scope.launch {
            settings.map { it.shareAnonymousUsage }.distinctUntilChanged().collect { enabled ->
                if (!enabled) synchronized(lock) { pending?.cancel() }
            }
        }
    }

    override fun recordSuccessfulTranslation() {
        synchronized(lock) {
            if (!settings.value.shareAnonymousUsage || pending?.isActive == true) return
            pending = scope.launch(dispatcher) {
                try {
                    sendIfDue()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    retryAfterMillis = monotonicMillis() + RETRY_INTERVAL_MILLIS
                    onFailure("Статистика использования отложена: ${error.javaClass.simpleName}")
                }
            }
        }
    }

    private suspend fun sendIfDue() {
        if (!settings.value.shareAnonymousUsage) return
        val now = monotonicMillis()
        if (retryAfterMillis?.let { now < it } == true) return
        val saved = state ?: store.load().also { state = it }
        val day = LocalDate.now(clock).toString()
        if (saved.lastSentDay == day || !settings.value.shareAnonymousUsage) return

        // При отсутствии сети повтор возможен только после следующего успешного перевода.
        retryAfterMillis = now + RETRY_INTERVAL_MILLIS
        val accepted = withTimeoutOrNull(REPORT_TIMEOUT_MILLIS) {
            sender(UsageActivityEvent(saved.installationId, day, appVersion))
        } == true
        currentCoroutineContext().ensureActive()
        if (accepted && settings.value.shareAnonymousUsage) {
            val updated = saved.copy(lastSentDay = day)
            store.save(updated)
            state = updated
            retryAfterMillis = null
        }
    }

    internal companion object {
        const val REPORT_TIMEOUT_MILLIS = 5_000L
        const val RETRY_INTERVAL_MILLIS = 300_000L
    }
}
