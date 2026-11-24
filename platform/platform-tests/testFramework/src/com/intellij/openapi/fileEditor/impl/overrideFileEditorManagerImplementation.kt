// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.impl.ProjectServiceContainerCustomizer
import com.intellij.serviceContainer.ComponentManagerImpl

fun overrideFileEditorManagerImplementation(implementation: Class<out FileEditorManager>, disposable: Disposable) {
  ProjectServiceContainerCustomizer.getEp().maskAll(listOf(object : ProjectServiceContainerCustomizer {
    override fun serviceRegistered(project: Project) {
      (project as ComponentManagerEx).registerService(
        serviceInterface = FileEditorManager::class.java,
        implementation = implementation,
        pluginDescriptor = ComponentManagerImpl.fakeCorePluginDescriptor,
        override = true
      )
    }
  }), disposable, false)
}
