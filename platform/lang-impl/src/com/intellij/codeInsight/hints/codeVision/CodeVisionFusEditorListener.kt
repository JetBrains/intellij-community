// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hints.codeVision

import com.intellij.ide.plugins.DynamicPluginListener
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.internal.statistic.utils.StatisticsUploadAssistant
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
class CodeVisionFusEditorListener : EditorFactoryListener {
  override fun editorReleased(event: EditorFactoryEvent) {
    if (!StatisticsUploadAssistant.isCollectAllowedOrForced()) return
    CodeVisionHistogramReporter.submitToFus(event.editor)
  }
}

internal class CodeVisionPluginListener : DynamicPluginListener {
  override fun beforePluginUnload(pluginDescriptor: IdeaPluginDescriptor, isUpdate: Boolean) {
    CodeVisionHistogramReporter.dropProviderStorages()
  }

  override fun pluginsUnloaded() {
    CodeVisionHistogramReporter.dropProviderStorages()
  }
}
