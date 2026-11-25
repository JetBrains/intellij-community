// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.externalSystem.service.execution

import com.intellij.build.BuildProgressDispatcher
import com.intellij.build.BuildProgressListener
import com.intellij.build.BuildProgressObservable
import com.intellij.build.ViewManager
import com.intellij.build.events.BuildEvent
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project

@Service(Service.Level.PROJECT)
class ExternalSystemRunConfigurationViewManager(project: Project) : ViewManager, BuildProgressListener, BuildProgressObservable {

  private val dispatcher = BuildProgressDispatcher(project)

  override fun isConsoleEnabledByDefault(): Boolean = true

  override fun isBuildContentView(): Boolean = false

  override fun addListener(listener: BuildProgressListener, disposable: Disposable) {
    dispatcher.addListener(disposable, listener)
  }

  /**
   * Reports an event of a build. The threading contract is described in [BuildProgressDispatcher].
   */
  override fun onEvent(buildId: Any, event: BuildEvent) {
    dispatcher.notifyBuildEvent(buildId, event)
  }
}