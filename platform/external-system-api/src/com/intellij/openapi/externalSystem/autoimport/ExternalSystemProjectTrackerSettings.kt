// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.externalSystem.autoimport

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.project.Project
import org.jetbrains.annotations.ApiStatus

@ApiStatus.NonExtendable
interface ExternalSystemProjectTrackerSettings {

  /**
   * The auto-reload type of the build tool with the [systemId].
   * Until it gets a type of its own, a build tool with a [DefaultAutoReloadType] has the type of the extension,
   * and a build tool without it has the default type.
   */
  fun getAutoReloadType(systemId: ProjectSystemId): AutoReloadType

  /**
   * Sets the auto-reload type of the build tool with the [systemId].
   */
  fun setAutoReloadType(systemId: ProjectSystemId, autoReloadType: AutoReloadType)

  /**
   * Gives the most strict auto-reload type among the registered build tools, or the default type without them,
   * and sets the type of all build tools.
   */
  @Deprecated("Use getAutoReloadType(ProjectSystemId) and setAutoReloadType(ProjectSystemId, AutoReloadType) instead")
  var autoReloadType: AutoReloadType

  /**
   * The entries go from the least strict to the most strict.
   */
  enum class AutoReloadType {
    /**
     * Reloads a project after any changes made to build script files
     */
    ALL,

    /**
     * Reloads a project after VCS updates and changes made to build script files outside the IDE
     */
    SELECTIVE,

    /**
     * Turns off all auto-reloads, except those explicitly requested by [ExternalSystemProjectTracker.scheduleProjectRefresh]
     * or by the build tool's internal API.
     */
    NONE
  }

  /**
   * Declares a build tool with the [systemId] and the auto-reload type that it has by default.
   * The default settings show a separate row for the build tool, with the readable name of its [systemId].
   * A build tool without this extension has the default type.
   */
  @ApiStatus.Internal
  interface DefaultAutoReloadType {

    val systemId: ProjectSystemId

    val autoReloadType: AutoReloadType

    companion object {
      @JvmField
      val EP_NAME: ExtensionPointName<DefaultAutoReloadType> = ExtensionPointName("com.intellij.externalSystem.defaultAutoReloadType")
    }
  }

  companion object {
    @JvmStatic
    fun getInstance(project: Project): ExternalSystemProjectTrackerSettings {
      return project.getService(ExternalSystemProjectTrackerSettings::class.java)
    }
  }
}