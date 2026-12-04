// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.framework

import com.intellij.ide.plugins.PluginManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.project.Project
import com.intellij.python.community.common.PythonTechnology
import com.intellij.testFramework.FakeTechnologyFilterBase
import com.intellij.testFramework.registerOrReplaceServiceInstance

class PyFakeTechnologyFilter(pythonApplies: Boolean) : FakeTechnologyFilterBase() {
  @Volatile
  var pythonApplies: Boolean = pythonApplies
    set(value) {
      field = value
      incModificationCount()
    }

  override fun isRestricted(project: Project): Boolean = true

  override fun isApplicable(module: PluginDescriptor, project: Project): Boolean {
    return pythonApplies || module.pluginId != pythonPluginId
  }

  // The plugin that holds the Python modules: PythonCore in a community layout, Pythonid when it carries them too.
  private val pythonPluginId = PluginManager.getPluginByClass(PythonTechnology::class.java)?.pluginId ?: PythonTechnology.PLUGIN_ID

  companion object {
    fun install(pythonApplies: Boolean, disposable: Disposable): PyFakeTechnologyFilter {
      val filter = PyFakeTechnologyFilter(pythonApplies)
      ApplicationManager.getApplication().registerOrReplaceServiceInstance(TechnologyFilter::class.java, filter, disposable)
      return filter
    }

    suspend fun publishChange(project: Project) {
      val publisher = ApplicationManager.getApplication().messageBus.syncPublisher(TechnologyFilter.TOPIC)
      edtWriteAction {
        publisher.applicabilityChanged(project)
      }
      PythonTechnology.awaitLifetime(project)
    }
  }
}