// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hints

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.project.Project
import com.intellij.testFramework.FakeTechnologyFilterBase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Decides if [module] applies to [project]. Every other module applies. */
internal class OneModuleTechnologyFilter(private val project: Project, private val module: PluginDescriptor) : FakeTechnologyFilterBase() {
  @Volatile
  private var applicable = true

  override fun isRestricted(project: Project): Boolean = project === this.project

  override fun isApplicable(module: PluginDescriptor, project: Project): Boolean {
    return project !== this.project || module !== this.module || applicable
  }

  /** Changes the answer for [module] and tells the listeners on the EDT, as the filter of a product does. */
  suspend fun changeApplicable(value: Boolean) {
    applicable = value
    incModificationCount()
    withContext(Dispatchers.EDT) {
      ApplicationManager.getApplication().messageBus.syncPublisher(TechnologyFilter.TOPIC).applicabilityChanged(project)
    }
  }
}
