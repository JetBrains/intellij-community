// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.project.impl.navigation

import com.intellij.navigation.LocationInFile
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.module.EmptyModuleType
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.impl.recentProjectManagerListenerFixture
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ex.ProjectRootManagerEx
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.project.TestProjectManager
import com.intellij.psi.NavigatablePsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.createOrLoadProject
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.io.sanitizeFileName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.jetbrains.annotations.TestOnly
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.time.Duration.Companion.seconds

/**
 * Gives a temporary directory for the navigation test projects, tracks the projects that the test opens,
 * and subscribes the listeners of the recent projects manager.
 *
 * [afterProjectSetUp] runs after [NavigationFixture.setUpProject] fills a project.
 */
@TestOnly
fun navigationFixture(afterProjectSetUp: suspend (Project) -> Unit = {}): TestFixture<NavigationFixture> = testFixture { context ->
  val tempDir = tempPathFixture().init()
  projectTrackingFixture().init()
  recentProjectManagerListenerFixture().init()
  val testMethodName = context.extensionContext.requiredTestMethod.name
  initialized(NavigationFixture(tempDir, testMethodName, afterProjectSetUp)) {}
}

private fun projectTrackingFixture(): TestFixture<Unit> = testFixture {
  val tracking = (ProjectManager.getInstance() as TestProjectManager).startTracking()
  initialized(Unit) {
    tracking.finish()
  }
}

@TestOnly
class NavigationFixture internal constructor(
  /** A directory that the test owns. The test projects are created in it. */
  val tempDir: Path,
  private val testMethodName: String,
  private val afterProjectSetUp: suspend (Project) -> Unit,
) {
  lateinit var project: Project

  val testDataPath: String
    get() = "${PlatformTestUtil.getPlatformTestDataPath()}/commands/navigate/"

  /**
   * Creates a project with the test data directory of the test method, runs [navigationAction] and then [checkAction] on the EDT.
   */
  suspend fun runNavigationTest(navigationAction: suspend () -> Unit, checkAction: () -> Unit) {
    createOrLoadProject(tempDir, useDefaultProjectSettings = false, runPostStartUpActivities = true) { project ->
      setUpProject(project)
      withTimeout(10.seconds) {
        navigationAction()
      }
      withContext(Dispatchers.EDT) {
        writeIntentReadAction { checkAction() }
      }
    }
  }

  suspend fun setUpProject(project: Project) {
    this.project = project
    val basePath = Path.of(project.basePath!!)
    val moduleManager = ModuleManager.getInstance(project)
    val projectManager = ProjectRootManagerEx.getInstanceEx(project)
    edtWriteAction {
      projectManager.mergeRootsChangesDuring {
        val newModule = moduleManager.newModule(
          basePath.resolve("navigationModule.iml").invariantSeparatorsPathString,
          EmptyModuleType.EMPTY_MODULE
        )
        FileUtil.copyDir(Path.of(testDataPath, sanitizeFileName(testMethodName)).toFile(), basePath.toFile())

        val baseDir = StandardFileSystems.local().refreshAndFindFileByPath(basePath.invariantSeparatorsPathString)!!
        val moduleModel = ModuleRootManager.getInstance(newModule).modifiableModel
        moduleModel.addContentEntry(baseDir).addSourceFolder(baseDir, false)
        moduleModel.commit()

        VfsTestUtil.createDir(baseDir, Project.DIRECTORY_STORE_FOLDER)
      }
    }
    afterProjectSetUp(project)
  }

  fun getCurrentCharacterZeroBasedPosition(): LocationInFile {
    return FileEditorManager.getInstance(project).allEditors.asSequence().map {
      with((it as TextEditor).editor) {
        val offsetTotal = caretModel.offset
        val line = offsetToLogicalPosition(offsetTotal).line
        val offsetOfLine = logicalPositionToOffset(LogicalPosition(line, 0))
        LocationInFile(line, offsetTotal - offsetOfLine)
      }
    }.first()
  }

  fun getCurrentLogicalPosition(): LogicalPosition {
    return FileEditorManager.getInstance(project).allEditors.asSequence().map {
      (it as TextEditor).editor.offsetToLogicalPosition(it.editor.caretModel.offset)
    }.first()
  }

  fun getCurrentElement(): NavigatablePsiElement {
    return FileEditorManager.getInstance(project).allEditors.asSequence().map {
      val offset = (it as TextEditor).editor.caretModel.offset
      val psiFile = PsiManager.getInstance(project).findFile(it.file!!)!!
      PsiTreeUtil.findElementOfClassAtOffset(psiFile, offset, NavigatablePsiElement::class.java, false)!!
    }.first()
  }
}
