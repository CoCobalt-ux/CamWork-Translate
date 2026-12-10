package com.github.ahatem.qtranslate.ui.swing.settings.panels

import com.github.ahatem.qtranslate.core.localization.LocalizationManager
import com.github.ahatem.qtranslate.core.settings.mvi.SettingsState
import com.github.ahatem.qtranslate.core.settings.mvi.SettingsStore
import com.github.ahatem.qtranslate.core.shared.AppConstants
import com.github.ahatem.qtranslate.ui.swing.main.SystemStartupRegistration
import javax.swing.JCheckBox

/**
 * Application-wide settings that belong to no other page: startup, updates, and history.
 *
 * The default target language used to sit at the top of this page. It was the only language
 * setting outside [LanguagesPanel], which is where it now lives alongside a default source.
 */
class GeneralPanel(
    private val store: SettingsStore,
    private val localizationManager: LocalizationManager
) : SettingsPanel() {

    private lateinit var launchCheckbox:  JCheckBox
    private lateinit var updatesCheckbox: JCheckBox
    private lateinit var usageCheckbox: JCheckBox
    private lateinit var historyCheckbox: JCheckBox
    private lateinit var clearCheckbox:   JCheckBox
    private val startupUnavailable = SystemStartupRegistration.availabilityFailure()

    init { buildUI() }

    private fun buildUI() {
        // ── Startup & Updates (merged — two closely related checkboxes, not two separate sections)
        addSeparator(localizationManager.getString("settings_general.startup_updates_group"))

        launchCheckbox = addCheckbox(
            text = localizationManager.getString("settings_general.launch_on_startup"),
            selected = false,
            enabled = startupUnavailable == null,
            onChange = { enabled -> applyDraft(store) { it.copy(launchOnSystemStartup = enabled) } }
        )
        if (startupUnavailable != null) {
            launchCheckbox.toolTipText = startupUnavailable.message
            addHint(startupUnavailable.message)
        } else {
            addHint("Автозапуск выполняется при входе в Windows. Если он отключён в Диспетчере задач, включите CamWork Translate в «Параметры → Приложения → Автозагрузка».")
        }
        updatesCheckbox = addCheckbox(
            text = localizationManager.getString("settings_general.auto_check_updates"),
            selected = false,
            enabled = AppConstants.APP_UPDATES_AVAILABLE,
            onChange = { enabled -> applyDraft(store) { it.copy(autoCheckForUpdates = enabled) } }
        )

        addSeparator(localizationManager.getString("settings_general.usage_group"))
        usageCheckbox = addCheckbox(
            text = localizationManager.getString("settings_general.share_anonymous_usage"),
            selected = false,
            onChange = { enabled -> applyDraft(store) { it.copy(shareAnonymousUsage = enabled) } }
        )
        addHint(localizationManager.getString("settings_general.anonymous_usage_hint"))

        // ── History
        addSeparator(localizationManager.getString("settings_general.history_group"))

        historyCheckbox = addCheckbox(
            text = localizationManager.getString("settings_general.enable_history"),
            selected = false,
            onChange = { enabled ->
                applyDraft(store) { it.copy(isHistoryEnabled = enabled) }
            }
        )
        clearCheckbox = addCheckbox(
            text = localizationManager.getString("settings_general.clear_history_on_exit"),
            selected = false,
            enabled = false,
            onChange = { enabled -> applyDraft(store) { it.copy(clearHistoryOnExit = enabled) } }
        )
        addHint(localizationManager.getString("settings_general.clear_history_hint"))

        finishLayout()
    }

    override fun render(state: SettingsState) {
        val c = state.workingConfiguration

        withoutTrigger {
            launchCheckbox.isSelected  = startupUnavailable == null && c.launchOnSystemStartup
            updatesCheckbox.isSelected = AppConstants.APP_UPDATES_AVAILABLE && c.autoCheckForUpdates
            updatesCheckbox.isEnabled = AppConstants.APP_UPDATES_AVAILABLE
            usageCheckbox.isSelected = c.shareAnonymousUsage
            historyCheckbox.isSelected = c.isHistoryEnabled
            clearCheckbox.isSelected   = c.clearHistoryOnExit
            clearCheckbox.isEnabled    = c.isHistoryEnabled
        }
    }
}
