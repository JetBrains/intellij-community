// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

// @spec plugins/sh/spec/shell-file-run-configuration-association.spec.md
// @spec plugins/sh/spec/shebang-file-run-configuration-association.spec.md

import com.intellij.execution.RunManager
import com.intellij.execution.impl.RunConfigurationRefactoringElementListenerProvider
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.psi.PsiFile
import com.intellij.refactoring.listeners.RefactoringElementListener
import com.intellij.refactoring.listeners.UndoRefactoringElementListener
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The tests take the listener from the provider of the run configurations, as a rename refactoring does.
 * Then they change the file and give the changed file to the listener.
 */
@TestApplication
internal class ShRunConfigurationRenameTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
    private val moduleFixture = projectFixture.moduleFixture()
    private val sourceRootFixture = moduleFixture.sourceRootFixture()
    private val renamedFixture = sourceRootFixture.psiFileFixture("hello.py", "#!/usr/bin/env python3\nprint(1)\n")
    private val renamedWithTrailingSlashFixture = sourceRootFixture.psiFileFixture("trailing-slash.sh", "echo 1\n")
    private val movedFixture = sourceRootFixture.psiFileFixture("moved.py", "#!/usr/bin/env python3\nprint(1)\n")
    private val movedWithDirectoryFixture = sourceRootFixture.psiFileFixture("moved-with-directory.sh", "echo 1\n")
    private val movedIntoWorkingDirectoryFixture = sourceRootFixture.psiFileFixture("moved-into-working-directory.sh", "echo 1\n")
    private val formerScriptFixture = sourceRootFixture.psiFileFixture("former-script.sh", "echo 1\n")
    private val movedFromOtherDirectoryFixture = sourceRootFixture.psiFileFixture("moved-from-other-directory.sh", "echo 1\n")
  }

  private val project get() = projectFixture.get()

  @Test
  fun `a configuration of a file of another language follows the rename of the file`(): Unit = timeoutRunBlocking {
    val file = renamedFixture.get()
    withConfiguration(file) { configuration, listener ->
      edtWriteAction { file.virtualFile.rename(this, "example.py") }
      listener.elementRenamed(file)

      assertThat(configuration.scriptPath).isEqualTo(file.virtualFile.parent.path + "/example.py")
    }
  }

  @Test
  fun `a script path with a trailing slash follows the rename of the file`(): Unit = timeoutRunBlocking {
    val file = renamedWithTrailingSlashFixture.get()
    withConfiguration(file, scriptPath = file.virtualFile.path + "/") { configuration, listener ->
      edtWriteAction { file.virtualFile.rename(this, "renamed.sh") }
      listener.elementRenamed(file)

      assertThat(configuration.scriptPath).isEqualTo(file.virtualFile.path)
    }
  }

  @Test
  fun `a configuration of a file of another language follows the move of the file`(): Unit = timeoutRunBlocking {
    val file = movedFixture.get()
    withConfiguration(file) { configuration, listener ->
      edtWriteAction {
        val directory = file.virtualFile.parent.createChildDirectory(this, "scripts")
        file.virtualFile.move(this, directory)
      }
      listener.elementMoved(file)

      assertThat(configuration.scriptPath).endsWith("/scripts/moved.py")
    }
  }

  @Test
  fun `a working directory follows the file through move and undo`(): Unit = timeoutRunBlocking {
    val file = movedWithDirectoryFixture.get()
    val originalDirectory = file.virtualFile.parent
    val originalPath = file.virtualFile.path
    val workingDirectory = originalDirectory.path + "/"
    withConfiguration(file, workingDirectory = workingDirectory) { configuration, listener ->
      val directory = edtWriteAction {
        file.virtualFile.parent.createChildDirectory(this, "with-directory").also { file.virtualFile.move(this, it) }
      }
      listener.elementMoved(file)

      assertThat(configuration.scriptPath).isEqualTo(directory.path + "/moved-with-directory.sh")
      assertThat(configuration.scriptWorkingDirectory).isEqualTo(directory.path)

      edtWriteAction { file.virtualFile.move(this, originalDirectory) }
      (listener as UndoRefactoringElementListener).undoElementMovedOrRenamed(file, originalPath)

      assertThat(configuration.scriptPath).isEqualTo(originalPath)
      assertThat(configuration.scriptWorkingDirectory).isEqualTo(workingDirectory)
    }
  }

  @Test
  fun `undo keeps a working directory that the file moved into`(): Unit = timeoutRunBlocking {
    val file = movedIntoWorkingDirectoryFixture.get()
    val originalDirectory = file.virtualFile.parent
    val originalPath = file.virtualFile.path
    val targetDirectory = edtWriteAction { originalDirectory.createChildDirectory(this, "working-directory") }
    withConfiguration(file, workingDirectory = targetDirectory.path) { configuration, listener ->
      edtWriteAction { file.virtualFile.move(this, targetDirectory) }
      listener.elementMoved(file)

      assertThat(configuration.scriptWorkingDirectory).isEqualTo(targetDirectory.path)

      edtWriteAction { file.virtualFile.move(this, originalDirectory) }
      (listener as UndoRefactoringElementListener).undoElementMovedOrRenamed(file, originalPath)

      assertThat(configuration.scriptPath).isEqualTo(originalPath)
      assertThat(configuration.scriptWorkingDirectory).isEqualTo(targetDirectory.path)
    }
  }

  @Test
  fun `a Command configuration keeps its working directory when its former script moves`(): Unit = timeoutRunBlocking {
    val file = formerScriptFixture.get()
    val workingDirectory = file.virtualFile.parent.path
    withConfiguration(file, workingDirectory = workingDirectory) { configuration, _ ->
      configuration.isExecuteScriptFile = false
      configuration.scriptText = "make all"
      val listener = RunConfigurationRefactoringElementListenerProvider().getListener(file)
      edtWriteAction {
        val directory = file.virtualFile.parent.createChildDirectory(this, "former-scripts")
        file.virtualFile.move(this, directory)
      }
      listener?.elementMoved(file)

      assertThat(configuration.scriptWorkingDirectory).isEqualTo(workingDirectory)
    }
  }

  @Test
  fun `another working directory stays after the move of the file`(): Unit = timeoutRunBlocking {
    val file = movedFromOtherDirectoryFixture.get()
    val otherDirectory = project.basePath!!
    withConfiguration(file, workingDirectory = otherDirectory) { configuration, listener ->
      edtWriteAction {
        val directory = file.virtualFile.parent.createChildDirectory(this, "from-other-directory")
        file.virtualFile.move(this, directory)
      }
      listener.elementMoved(file)

      assertThat(configuration.scriptPath).endsWith("/from-other-directory/moved-from-other-directory.sh")
      assertThat(configuration.scriptWorkingDirectory).isEqualTo(otherDirectory)
    }
  }

  private suspend fun withConfiguration(
    file: PsiFile,
    workingDirectory: String? = null,
    scriptPath: String = file.virtualFile.path,
    test: suspend (ShRunConfiguration, RefactoringElementListener) -> Unit,
  ) {
    val runManager = RunManager.getInstance(project)
    val settings = runManager.createConfiguration(file.name, ShConfigurationType.getInstance())
    val configuration = settings.configuration as ShRunConfiguration
    configuration.isExecuteScriptFile = true
    configuration.scriptPath = scriptPath
    if (workingDirectory != null) {
      configuration.scriptWorkingDirectory = workingDirectory
    }
    withContext(Dispatchers.EDT) {
      runManager.addConfiguration(settings)
    }
    try {
      val listener = RunConfigurationRefactoringElementListenerProvider().getListener(file)
      assertThat(listener).isNotNull()
      test(configuration, listener!!)
    }
    finally {
      withContext(Dispatchers.EDT) {
        runManager.removeConfiguration(settings)
      }
    }
  }
}
