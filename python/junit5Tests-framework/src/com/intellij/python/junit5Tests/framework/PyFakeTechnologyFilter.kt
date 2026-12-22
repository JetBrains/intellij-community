// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.framework

import com.intellij.ide.plugins.PluginManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.python.community.common.PythonTechnology
import com.intellij.testFramework.FakeTechnologyFilter
import com.intellij.testFramework.installTechnologyFilter
import com.intellij.testFramework.publishTechnologyChange

/** A product with technologies, where only the Python plugin depends on one. */
class PyFakeTechnologyFilter(pythonApplies: Boolean) : FakeTechnologyFilter() {
  // The plugin that holds the Python modules: PythonCore in a community layout, Pythonid when it carries them too.
  private val pythonPluginId = PluginManager.getPluginByClass(PythonTechnology::class.java)?.pluginId ?: PythonTechnology.PLUGIN_ID

  @Volatile
  var pythonApplies: Boolean = pythonApplies
    set(value) {
      field = value
      setApplicable(pythonPluginId, value)
    }

  init {
    setApplicable(pythonPluginId, pythonApplies)
  }

  companion object {
    fun install(pythonApplies: Boolean, disposable: Disposable): PyFakeTechnologyFilter {
      return installTechnologyFilter(PyFakeTechnologyFilter(pythonApplies), disposable)
    }

    suspend fun publishChange(project: Project) {
      publishTechnologyChange(project)
      PythonTechnology.awaitLifetime(project)
    }
  }
}