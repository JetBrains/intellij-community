// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.history.integration.ui

import com.intellij.diff.contents.DiffContent
import com.intellij.diff.contents.DocumentContent
import com.intellij.history.core.tree.RootEntry
import com.intellij.history.integration.IntegrationFixture
import com.intellij.history.integration.ui.models.DirectoryHistoryDialogModel
import com.intellij.history.integration.ui.models.EntireFileHistoryDialogModel
import com.intellij.history.integration.ui.models.SelectionHistoryDialogModel
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.runInEdtAndWait
import org.junit.jupiter.api.Assertions.assertEquals

fun IntegrationFixture.createFileModel(file: VirtualFile): EntireFileHistoryDialogModel {
  return object : EntireFileHistoryDialogModel(project, gateway, vcs, file) {
    override fun createRootEntry(): RootEntry {
      return this@createFileModel.rootEntry
    }
  }
}

fun IntegrationFixture.createDirectoryModel(directory: VirtualFile): DirectoryHistoryDialogModel {
  return object : DirectoryHistoryDialogModel(project, gateway, vcs, directory) {
    override fun createRootEntry(): RootEntry {
      return this@createDirectoryModel.rootEntry
    }
  }
}

fun IntegrationFixture.createSelectionModel(file: VirtualFile, from: Int, to: Int): SelectionHistoryDialogModel {
  return object : SelectionHistoryDialogModel(project, gateway, vcs, file, from, to) {
    override fun createRootEntry(): RootEntry {
      return this@createSelectionModel.rootEntry
    }
  }
}

fun assertContent(expected: String?, actual: DiffContent) {
  runInEdtAndWait {
    actual.onAssigned(true)
    try {
      assertEquals(expected, (actual as DocumentContent).document.text)
    }
    finally {
      actual.onAssigned(false)
    }
  }
}
