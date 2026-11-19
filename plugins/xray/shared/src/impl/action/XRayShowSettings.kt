package com.intellij.xray.shared.impl.action

import com.intellij.codeInsight.hints.CodeVisionInlayHintSettingsKey
import com.intellij.codeInsight.hints.DeclarativeInlayHintSettingsKey
import com.intellij.codeInsight.hints.InlayGroup
import com.intellij.codeInsight.hints.InlayHintSettingsKey
import com.intellij.codeInsight.hints.LegacyInlayHintSettingsKey
import com.intellij.codeInsight.hints.ParameterHintSettingsKey
import com.intellij.codeInsight.hints.declarative.InlayHintsProviderExtensionBean
import com.intellij.codeInsight.hints.settings.INLAY_ID
import com.intellij.codeInsight.hints.settings.language.ParameterInlayProviderSettingsModel
import com.intellij.codeInsight.hints.settings.showInlaySettings
import com.intellij.lang.Language
import com.intellij.openapi.options.ConfigurableWithId
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.platform.ide.productMode.IdeProductMode
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
fun showSettingsFor(project: Project, key: InlayHintSettingsKey?): Boolean {
  if (IdeProductMode.isFrontend) {
    val ids = setOf(INLAY_ID, "$INLAY_ID.fromHost")
    ShowSettingsUtil.getInstance().showSettingsDialog(project, { it is ConfigurableWithId && it.id in ids }) { /* no extra config */ }
    return true
  }

  return when (key) {
    null -> { showInlaySettings(project, Language.ANY, null); true }
    is ParameterHintSettingsKey ->
      showInlaySettings(project, key.language) { it.id == ParameterInlayProviderSettingsModel.ID }
    is LegacyInlayHintSettingsKey ->
      key.language?.let { lang ->
        showInlaySettings(project, lang) { it.id == key.providerId }
      } ?: false
    is DeclarativeInlayHintSettingsKey -> {
      val language = InlayHintsProviderExtensionBean.EP.extensionList
        .firstOrNull { it.requiredProviderId() == key.providerId }
        ?.language?.let { Language.findLanguageByID(it) }
      language?.let { showInlaySettings(project, it) { m -> m.id == key.providerId } } ?: false
    }
    is CodeVisionInlayHintSettingsKey -> showInlaySettings(project, Language.ANY) {
      it.group == InlayGroup.CODE_VISION_GROUP_NEW && it.id == key.groupId
    }
  }
}