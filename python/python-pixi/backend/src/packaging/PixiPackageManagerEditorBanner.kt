// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pixi.backend.packaging

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.EditorNotificationProvider
import com.jetbrains.python.packaging.management.createPyPackageManagerEditorHeader
import java.util.function.Function
import javax.swing.JComponent

internal class PixiPackageManagerEditorBanner : EditorNotificationProvider, DumbAware {
  override fun collectNotificationData(project: Project, file: VirtualFile): Function<in FileEditor, out JComponent?>? {
    if (file.name != "pixi.toml") return null
    return Function { fileEditor -> createPyPackageManagerEditorHeader(fileEditor) }
  }
}
