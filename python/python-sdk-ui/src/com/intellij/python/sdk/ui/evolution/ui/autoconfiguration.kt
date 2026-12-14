package com.intellij.python.sdk.ui.evolution.ui

import com.intellij.icons.AllIcons
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.python.community.impl.uv.common.icons.PythonCommunityImplUVCommonIcons
import com.intellij.python.sdk.ui.PySdkUiBundle
import com.intellij.python.sdk.ui.evolution.sdk.EvoModuleSdk
import com.intellij.python.sdk.ui.evolution.ui.components.EvoTreeLazyNodeElement
import com.intellij.python.sdk.ui.evolution.ui.components.EvoTreeLeafElement
import com.intellij.python.sdk.ui.evolution.ui.components.EvoTreeSection
import com.jetbrains.python.Result
import com.jetbrains.python.sdk.configuration.PyProjectSdkConfigurationExtension

internal val autoSetupWithAIAction = object : AnAction(
  { PySdkUiBundle.message("evo.sdk.status.bar.popup.shortcuts.ai") },
  { "" },
  AllIcons.Toolwindows.ToolWindowAskAI,
) {
  override fun actionPerformed(e: AnActionEvent) {
  }
}

internal val defaultUvAction = object : AnAction(
  { PySdkUiBundle.message("evo.sdk.status.bar.popup.shortcuts.uv") },
  { "" },
  PythonCommunityImplUVCommonIcons.UV,
) {
  override fun actionPerformed(e: AnActionEvent) {
  }
}


private class AutoconfigSelectSdkProvider() : EvoSelectSdkProvider {
  override fun getTreeElement(evoModuleSdk: EvoModuleSdk) = EvoTreeLazyNodeElement(
    text = PySdkUiBundle.message("evo.sdk.status.bar.popup.shortcuts.best.options"),
    icon = AllIcons.General.Layout
  ) {
    // The files of an untrusted project can put any binary in the place of its environment, and the extensions run it.
    val module = evoModuleSdk.module
    val createSdkInfoWithTools =
      if (TrustedProjects.isProjectTrusted(module.project)) PyProjectSdkConfigurationExtension.findAllSortedForModule(module) else emptyList()

    val section = EvoTreeSection(
      label = null,
      elements = createSdkInfoWithTools.mapIndexed { idx, createSdkInfoWithTool ->
        EvoTreeLeafElement(RunConfiguratorAction(createSdkInfoWithTool.createSdkInfo.intentionName, idx))
      }
    )

    Result.success(listOf(section))
  }
}

private val ratingIcons = listOf(
  AllIcons.Ide.Rating,
  AllIcons.Ide.Rating4,
  AllIcons.Ide.Rating3,
  AllIcons.Ide.Rating2,
  AllIcons.Ide.Rating1,
)

private class RunConfiguratorAction(
  intention: String,
  order: Int,
) : AnAction({ intention }, { intention }, ratingIcons.getOrElse(order, { AllIcons.Ide.Rating1 })) {
  init {
    //templatePresentation.putClientProperty(ActionUtil.SECONDARY_TEXT, evoSdk.pythonVersion?.toString() ?: "n/a")
  }

  override fun actionPerformed(e: AnActionEvent) {}
}