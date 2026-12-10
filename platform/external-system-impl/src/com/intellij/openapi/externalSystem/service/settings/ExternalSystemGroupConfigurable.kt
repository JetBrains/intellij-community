// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.externalSystem.service.settings

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.externalSystem.autoimport.AutoImportProjectTrackerSettings
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTrackerSettings
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTrackerSettings.AutoReloadType
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTrackerSettings.DefaultAutoReloadType
import com.intellij.openapi.externalSystem.util.ExternalSystemBundle.message
import com.intellij.openapi.options.BackedByPersistentState
import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.util.NlsContexts
import com.intellij.ui.dsl.builder.bindItem
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls

class ExternalSystemGroupConfigurable(private val project: Project) : BoundSearchableConfigurable(
  message("settings.build.tools.display.name"),
  "Settings_Build_Tools",
  "build.tools"
), BackedByPersistentState {
  @ApiStatus.Internal
  override fun getBackingComponents(): Collection<PersistentStateComponent<*>> =
    listOf(ExternalSystemProjectTrackerSettings.getInstance(project) as PersistentStateComponent<*>)

  override fun createPanel(): DialogPanel = panel {
    val settings = AutoImportProjectTrackerSettings.getInstance(project)
    val autoReloadTypeRows = getAutoReloadTypeRows(settings)
    if (autoReloadTypeRows.isEmpty()) {
      row {
        comment(message("settings.build.tools.auto.reload.empty"))
      }
      return@panel
    }
    row {
      label(message("settings.build.tools.auto.reload.title"))
    }
    indent {
      for (autoReloadTypeRow in autoReloadTypeRows) {
        row(autoReloadTypeRow.name) {
          comboBox(AutoReloadType.entries, textListCellRenderer { it.displayName })
            .bindItem({ autoReloadTypeRow.get() }, { if (it != null) autoReloadTypeRow.set(it) })
        }
      }
      row {
        comment(message("settings.build.tools.auto.reload.selective.comment"))
      }
    }
  }

  private fun getAutoReloadTypeRows(settings: AutoImportProjectTrackerSettings): List<AutoReloadTypeRow> =
    buildList {
      val systemIds = when (project.isDefault) {
        true -> buildSet {
          DefaultAutoReloadType.EP_NAME.forEachExtensionSafe {
            add(it.systemId)
          }
        }
        else -> settings.autoReloadTypes.keys
      }
      for (systemId in systemIds) {
        add(AutoReloadTypeRow(
          name = systemId.readableName,
          get = { settings.getAutoReloadType(systemId) },
          set = { settings.setAutoReloadType(systemId, it) }))
      }
      sortBy { it.name }
      if (project.isDefault) {
        add(AutoReloadTypeRow(
          name = message("settings.build.tools.auto.reload.default"),
          get = { settings.defaultAutoReloadType },
          set = { settings.defaultAutoReloadType = it }
        ))
      }
    }

  private class AutoReloadTypeRow(
    val name: @Nls String,
    val get: () -> AutoReloadType,
    val set: (AutoReloadType) -> Unit,
  )
}

private val AutoReloadType?.displayName: @NlsContexts.ListItem String
  get() = when (this) {
    null -> ""
    AutoReloadType.ALL -> message("settings.build.tools.auto.reload.type.all")
    AutoReloadType.SELECTIVE -> message("settings.build.tools.auto.reload.type.selective")
    AutoReloadType.NONE -> message("settings.build.tools.auto.reload.type.none")
  }
