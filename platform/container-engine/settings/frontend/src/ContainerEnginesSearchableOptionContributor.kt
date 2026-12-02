// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.ide.ui.search.SearchableOptionContributor
import com.intellij.ide.ui.search.SearchableOptionProcessor
import com.intellij.platform.containerEngine.EngineProvider

/**
 * Adds the display name of each engine provider to the settings search.
 * A search for an engine name, for example "Docker" or "Podman", then finds the Container Engines page.
 *
 * The contributor reads [EngineProvider.EP_NAME] of this process and makes no RPC call.
 * The settings search runs the contributors one after another, so a call that waits for the backend delays each search.
 */
internal class ContainerEnginesSearchableOptionContributor : SearchableOptionContributor() {
  override fun processOptions(processor: SearchableOptionProcessor) {
    val pageName = ContainerEngineSettingsBundle.message("configurable.display.name")
    for (provider in EngineProvider.EP_NAME.extensionList) {
      val name = provider.displayName
      processor.addOptions(name, null, name, ContainerEnginesConfigurable.ID, pageName, false)
    }
  }
}
