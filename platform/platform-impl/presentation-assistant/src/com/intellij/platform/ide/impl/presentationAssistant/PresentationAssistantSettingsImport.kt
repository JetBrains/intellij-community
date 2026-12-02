// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.impl.presentationAssistant

import com.intellij.openapi.components.serviceAsync
import com.intellij.platform.settings.v2.SettingsContext
import com.intellij.platform.settings.v2.SettingsMigration
import com.intellij.platform.settings.v2.SettingsMutationBuilder

/**
 * Imports the state of the [PresentationAssistant] component, which `presentation-assistant-ij.xml` holds, into the
 * keys of [PresentationAssistantSettings]. Nothing else reads that state. The migration writes a value only into a key
 * that holds no stored value, so a repeated run keeps the values that the user set after the first import. The old
 * file does not change after the import, so a repeated run would otherwise put the old values back. A write of the
 * value that a key already reads stores nothing, so the import stores no default. The presenter takes the imported
 * values at once.
 * Registered as the `settings.v2.appMigration` `presentationAssistant.importComponentState` in
 * `intellij.platform.ide.presentationAssistant.xml`.
 */
internal class PresentationAssistantSettingsImport : SettingsMigration {
  override suspend fun migrate(context: SettingsContext) {
    val presentationAssistant = serviceAsync<PresentationAssistant>()
    PresentationAssistantSettings.startChange().importValues(presentationAssistant.state).apply()
  }
}

/**
 * Adds the import of each value of [state] that has a key, as a [setIfUnset][SettingsMutationBuilder.setIfUnset] entry.
 * The offsets of a drag have no key, so they stay in the state.
 *
 * @return this builder
 */
private fun SettingsMutationBuilder.importValues(state: PresentationAssistantState): SettingsMutationBuilder =
  setIfUnset(PresentationAssistantSettings.SHOW_ACTION_DESCRIPTIONS, state.showActionDescriptions)
    .setIfUnset(PresentationAssistantSettings.POPUP_SIZE, PresentationAssistantPopupSize.from(state.popupSize))
    .setIfUnset(PresentationAssistantSettings.POPUP_DURATION_MILLIS, state.popupDuration)
    .setIfUnset(PresentationAssistantSettings.POPUP_ALIGNMENT,
                PresentationAssistantPopupAlignment.from(state.horizontalAlignment, state.verticalAlignment))
    .setIfUnset(PresentationAssistantSettings.THEME, PresentationAssistantTheme.entries.firstOrNull { it.value == state.theme })
    .setIfUnset(PresentationAssistantSettings.MAIN_KEYMAP_NAME, state.mainKeymapName)
    .setIfUnset(PresentationAssistantSettings.MAIN_KEYMAP_LABEL, state.mainKeymapLabel)
    .setIfUnset(PresentationAssistantSettings.SHOW_ALTERNATIVE_KEYMAP, state.showAlternativeKeymap)
    .setIfUnset(PresentationAssistantSettings.ALTERNATIVE_KEYMAP_NAME, state.alternativeKeymapName)
    .setIfUnset(PresentationAssistantSettings.ALTERNATIVE_KEYMAP_LABEL, state.alternativeKeymapLabel)
