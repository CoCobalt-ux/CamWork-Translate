package com.github.ahatem.qtranslate.app

import com.github.ahatem.qtranslate.app.usage.AppsScriptUsageSender
import com.github.ahatem.qtranslate.app.usage.UsageActivityReporter
import com.github.ahatem.qtranslate.app.usage.UsageActivityStateStore
import com.github.ahatem.qtranslate.core.usage.UsageActivity

import com.github.ahatem.qtranslate.core.history.HistoryRepository
import com.github.ahatem.qtranslate.core.localization.LanguageTomlParser
import com.github.ahatem.qtranslate.core.localization.LocalizationManager
import com.github.ahatem.qtranslate.core.main.domain.usecase.CheckForUpdatesUseCase
import com.github.ahatem.qtranslate.core.main.domain.usecase.HandleTextToSpeechUseCase
import com.github.ahatem.qtranslate.core.main.domain.usecase.OcrAndTranslateUseCase
import com.github.ahatem.qtranslate.core.main.domain.usecase.PerformSpellCheckUseCase
import com.github.ahatem.qtranslate.core.main.domain.usecase.SelectActiveServiceUseCase
import com.github.ahatem.qtranslate.core.main.domain.usecase.SwapLanguagesUseCase
import com.github.ahatem.qtranslate.core.main.domain.usecase.LookupWordUseCase
import com.github.ahatem.qtranslate.core.main.domain.usecase.SearchImagesUseCase
import com.github.ahatem.qtranslate.core.main.domain.usecase.FetchInlineDefinitionUseCase
import com.github.ahatem.qtranslate.core.main.domain.usecase.RewriteUseCase
import com.github.ahatem.qtranslate.core.main.domain.usecase.SummarizeUseCase
import com.github.ahatem.qtranslate.core.main.domain.usecase.TranslateStringUseCase
import com.github.ahatem.qtranslate.core.main.domain.usecase.TranslateImageUseCase
import com.github.ahatem.qtranslate.core.main.domain.usecase.TranslateTextUseCase
import com.github.ahatem.qtranslate.core.main.mvi.MainStore
import com.github.ahatem.qtranslate.core.plugin.PluginManager
import com.github.ahatem.qtranslate.core.plugin.text.LocalizedPluginTextResolver
import com.github.ahatem.qtranslate.core.plugin.text.PluginLocalization
import com.github.ahatem.qtranslate.core.plugin.storage.PluginFingerprintRepository
import com.github.ahatem.qtranslate.core.plugin.storage.AppSecretStore
import com.github.ahatem.qtranslate.core.plugin.storage.PluginKeyValueStore
import com.github.ahatem.qtranslate.core.settings.data.ActiveServiceManager
import com.github.ahatem.qtranslate.core.settings.data.Configuration
import com.github.ahatem.qtranslate.core.settings.data.SettingsRepository
import com.github.ahatem.qtranslate.core.settings.mvi.SettingsStore
import com.github.ahatem.qtranslate.core.shared.AppConstants
import com.github.ahatem.qtranslate.core.shared.logging.LoggerFactory
import com.github.ahatem.qtranslate.core.shared.notification.NotificationBus
import com.github.ahatem.qtranslate.core.updater.Updater
import com.github.ahatem.qtranslate.ui.swing.shared.icon.IconManager
import com.github.ahatem.qtranslate.ui.swing.shared.theme.ThemeManager
import com.github.ahatem.qtranslate.ui.swing.main.StartupConfigurationPersistence
import com.github.ahatem.qtranslate.ui.swing.main.StartupReconciliation
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineExceptionHandler
import com.github.ahatem.qtranslate.core.shared.logging.recordFailure
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.Json
import java.io.File
import com.github.ahatem.qtranslate.core.document.DocumentTranslationUseCase

/**
 * All wired-up application dependencies, produced by [buildDependencies]
 * and consumed by the UI layer.
 *
 * Everything in this class is a singleton for the lifetime of the process.
 * The [appScope] is the root coroutine scope — cancelling it shuts everything down.
 */
class AppDependencies(
    val appScope: CoroutineScope,
    val mainStore: MainStore,
    val translateStringUseCase: TranslateStringUseCase,
    /** Полный host pipeline с managed fallback; также используется packaged smoke-test. */
    val translateTextUseCase: TranslateTextUseCase,
    val settingsStore: SettingsStore,
    val pluginManager: PluginManager,
    val iconManager: IconManager,
    val themeManager: ThemeManager,
    val localizationManager: LocalizationManager,
    val notificationBus: NotificationBus,
    /** The application's own secrets, distinct from any plugin's. */
    val appSecrets: AppSecretStore,
    /** Where languages, themes and icon sets are read from. */
    val appDataDirectory: File,
    /** Отображается после готовности интерфейса, чтобы сообщение не истекло в очереди запуска. */
    val startupWarning: String? = null
)

/**
 * Constructs and wires all application dependencies in the correct order.
 *
 * [settingsRepo] is accepted as a parameter rather than created here because
 * DataStore throws if two instances point at the same file. The repo is created
 * once in [main] before the initial config is loaded, then passed in here so
 * the same instance is reused throughout the application.
 *
 * ### Dependency order
 * 1. Coroutine scope
 * 2. Shared HTTP client
 * 3. Infrastructure (buses, plugin manager)
 * 4. Settings store + reactive config state
 * 5. Domain services (history, audio, updater, localisation, themes)
 * 6. Active service resolution
 * 7. Use cases
 * 8. Stores
 *
 * @param appData       App data directory (JAR-relative or OS fallback).
 * @param loggerFactory Logger factory used throughout the application.
 * @param settingsRepo  The single [SettingsRepository] instance for the process.
 * @param initialConfig Configuration already loaded from [settingsRepo] at startup.
 */
suspend fun buildDependencies(
    appData: File,
    loggerFactory: LoggerFactory,
    settingsRepo: SettingsRepository,
    initialConfig: Configuration,
    performStartupReconciliation: Boolean = true,
    manageSystemStartup: Boolean = true
): AppDependencies {

    // ---- 1. Coroutine scope ----

    val appScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineName("AppScope") +
            CoroutineExceptionHandler { _, failure ->
                loggerFactory.getLogger("AppScope").recordFailure("фоновые задачи", failure)
            }
    )

    // ---- 2. Shared HTTP client ----
    // One HttpClient = one connection pool for the host app.
    // Plugins use their own KtorHttpClient wrapper (sandboxed, separate pool).

    val httpClient = HttpClient(CIO) {
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; isLenient = true })
        }
    }

    // ---- 3. Infrastructure ----

    val notificationBus = NotificationBus()

    // Built before the plugin manager, which needs it to resolve the DisplayText plugins hand
    // back for notifications and option labels.
    val localizationManager = LocalizationManager(
        appDataDirectory = appData,
        parser           = LanguageTomlParser(logger = loggerFactory.getLogger("LanguageTomlParser")),
        logger           = loggerFactory.getLogger("LocalizationManager")
    )

    // One instance, shared: the settings dialog writes the proxy password and the plugin
    // manager reads it back when building each plugin's client.
    val keyValueStore = PluginKeyValueStore(appData)
    val appSecrets = AppSecretStore(keyValueStore)

    val pluginManager = PluginManager(
        appDataDirectory            = appData,
        settingsRepository          = settingsRepo,
        pluginFingerprintRepository = PluginFingerprintRepository(appData, Json { ignoreUnknownKeys = true; isLenient = true }),
        pluginKeyValueStore         = keyValueStore,
        loggerFactory               = loggerFactory,
        notificationBus             = notificationBus,
        trustedBundledPluginHashes  = BundledPluginTrust.load(),
        textResolver                = LocalizedPluginTextResolver(
            localizationManager = localizationManager,
            pluginLocalization  = PluginLocalization(
                parser = LanguageTomlParser(logger = loggerFactory.getLogger("PluginLocalization")),
                logger = loggerFactory.getLogger("PluginLocalization")
            )
        )
    )

    // ---- 4. Settings store + reactive config ----

    val startupPersistence = if (manageSystemStartup) {
        StartupConfigurationPersistence(settingsRepo, initialConfig)
    } else null
    val startup = if (performStartupReconciliation && startupPersistence != null) {
        startupPersistence.reconcileAtLaunch()
    } else StartupReconciliation(initialConfig, warning = null)

    val settingsStore = SettingsStore(
        settingsRepository   = startupPersistence ?: settingsRepo,
        logger               = loggerFactory.getLogger("SettingsStore"),
        scope                = appScope,
        initialConfiguration = startup.configuration
    )

    // Use workingConfiguration so in-progress edits are reflected in real time
    // (e.g. instant translation picks up a newly toggled setting before save).
    val configState: StateFlow<Configuration> = settingsStore.state
        .map { it.workingConfiguration }
        .stateIn(appScope, SharingStarted.Eagerly, startup.configuration)

    // ---- 5. Domain services ----

    val historyRepo = HistoryRepository(
        appDataDirectory = appData,
        logger           = loggerFactory.getLogger("HistoryRepository"),
        json             = Json { ignoreUnknownKeys = true; isLenient = true }
    )

    val audioPlayer = JLayerAudioPlayer(
        scope  = appScope,
        logger = loggerFactory.getLogger("AudioPlayer")
    )

    val updater = Updater(
        repoOwner  = AppConstants.GITHUB_OWNER,
        repoName   = AppConstants.GITHUB_REPO,
        httpClient = httpClient,
        logger     = loggerFactory.getLogger("Updater")
    )

    val themeManager = ThemeManager(
        appDataDirectory = appData,
        logger           = loggerFactory.getLogger("ThemeManager")
    )

    val iconManager = IconManager(pluginManager)

    // ---- 6. Active service resolution ----

    val activeServiceManager = ActiveServiceManager(
        activeServices = pluginManager.activeServices,
        configuration  = configState
    )

    // ---- 7. Use cases ----

    val checkForUpdatesUseCase = CheckForUpdatesUseCase(
        currentVersion  = AppConstants.APP_VERSION,
        settingsState   = configState,
        updater         = updater,
        notificationBus = notificationBus,
        updatesAvailable = AppConstants.APP_UPDATES_AVAILABLE,
        loggerFactory   = loggerFactory
    )

    val handleTtsUseCase = HandleTextToSpeechUseCase(
        activeServiceManager = activeServiceManager,
        settingsState        = configState,
        audioPlayer          = audioPlayer,
        loggerFactory        = loggerFactory
    )

    val summarizeUseCase = SummarizeUseCase(
        activeServiceManager = activeServiceManager,
        loggerFactory        = loggerFactory
    )

    val rewriteUseCase = RewriteUseCase(
        activeServiceManager = activeServiceManager,
        loggerFactory        = loggerFactory
    )

    val translateStringUseCase = TranslateStringUseCase(activeServiceManager)

    val usageActivity = if (AppConstants.USAGE_REPORT_URL.isNotBlank()) {
        val sender = AppsScriptUsageSender(httpClient, AppConstants.USAGE_REPORT_URL)
        UsageActivityReporter(
            scope = appScope,
            settings = configState,
            store = UsageActivityStateStore(File(appData, "datastore/anonymous-usage.json").toPath()),
            sender = sender::invoke,
            appVersion = AppConstants.APP_VERSION,
            onFailure = loggerFactory.getLogger("UsageActivity").let { logger -> logger::warn }
        )
    } else UsageActivity.NONE

    val translateUseCase = TranslateTextUseCase(
        scope                = appScope,
        settingsState        = configState,
        activeServiceManager = activeServiceManager,
        historyRepository    = historyRepo,
        summarizeUseCase     = summarizeUseCase,
        rewriteUseCase       = rewriteUseCase,
        loggerFactory        = loggerFactory,
        usageActivity        = usageActivity
    )

    val lookupWordUseCase = LookupWordUseCase(
        scope                = appScope,
        activeServiceManager = activeServiceManager,
        loggerFactory        = loggerFactory
    )

    val fetchInlineDefinitionUseCase = FetchInlineDefinitionUseCase(
        scope                = appScope,
        activeServiceManager = activeServiceManager,
        loggerFactory        = loggerFactory
    )

    val searchImagesUseCase = SearchImagesUseCase(
        scope                = appScope,
        activeServiceManager = activeServiceManager,
        loggerFactory        = loggerFactory
    )

    // ---- 8. Stores ----

    val mainStore = MainStore(
        scope                      = appScope,
        settingsState              = configState,
        historyRepository          = historyRepo,
        checkForUpdatesUseCase     = checkForUpdatesUseCase,
        handleTextToSpeechUseCase  = handleTtsUseCase,
        performSpellCheckUseCase   = PerformSpellCheckUseCase(activeServiceManager, loggerFactory),
        selectActiveServiceUseCase = SelectActiveServiceUseCase(
            activeServices       = pluginManager.activeServices,
            settingsState        = configState,
            activeServiceManager = activeServiceManager,
            scope                = appScope,
            loggerFactory        = loggerFactory
        ),
        translateTextUseCase       = translateUseCase,
        swapLanguagesUseCase       = SwapLanguagesUseCase(),
        ocrAndTranslateUseCase     = OcrAndTranslateUseCase(activeServiceManager, loggerFactory),
        translateImageUseCase      = TranslateImageUseCase(activeServiceManager, loggerFactory, usageActivity),
        summarizeUseCase           = summarizeUseCase,
        rewriteUseCase             = rewriteUseCase,
        lookupWordUseCase          = lookupWordUseCase,
        searchImagesUseCase        = searchImagesUseCase,
        fetchInlineDefinitionUseCase = fetchInlineDefinitionUseCase,
        documentTranslationUseCase = DocumentTranslationUseCase(activeServiceManager, loggerFactory, usageActivity)
    )

    return AppDependencies(
        appScope            = appScope,
        mainStore           = mainStore,
        translateStringUseCase = translateStringUseCase,
        translateTextUseCase = translateUseCase,
        settingsStore       = settingsStore,
        pluginManager       = pluginManager,
        appSecrets          = appSecrets,
        appDataDirectory    = appData,
        iconManager         = iconManager,
        themeManager        = themeManager,
        localizationManager = localizationManager,
        notificationBus     = notificationBus,
        startupWarning      = startup.warning
    )
}
