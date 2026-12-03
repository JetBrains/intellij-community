// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler.progress

import com.intellij.build.BuildWorkspaceConfiguration
import com.intellij.compiler.CompilationLog
import com.intellij.compiler.CompilerWorkspaceConfiguration
import com.intellij.compiler.compilerTestFixture
import com.intellij.compiler.server.BuildManager
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.compiler.CompilationStatusListener
import com.intellij.openapi.compiler.CompileContext
import com.intellij.openapi.compiler.CompileStatusNotification
import com.intellij.openapi.compiler.CompilerMessageCategory.INFORMATION
import com.intellij.openapi.compiler.CompilerMessageCategory.WARNING
import com.intellij.openapi.compiler.CompilerTopics
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.module.Module
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.util.Disposer
import com.intellij.platform.testFramework.assertion.BuildViewAssertions.assertBuildViewNode
import com.intellij.platform.testFramework.assertion.BuildViewAssertions.assertBuildViewTree
import com.intellij.platform.testFramework.assertion.assertConsoleText
import com.intellij.platform.testFramework.assertion.consoleText
import com.intellij.pom.java.LanguageLevel
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil.addSourceRoot
import com.intellij.testFramework.awaitPendingNavigation
import com.intellij.testFramework.common.runAll
import com.intellij.testFramework.common.waitUntilAssertSucceedsBlocking
import com.intellij.testFramework.fixtures.BuildViewTestFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.jps.model.java.JavaResourceRootType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class CompilerBuildViewTest {
  private val fixture by compilerTestFixture()
  private val myProject get() = fixture.project
  private val compilerManager get() = fixture.compilerManager
  private lateinit var buildViewTestFixture: BuildViewTestFixture
  private val buildView get() = buildViewTestFixture.buildView

  private val testDisposable = Disposer.newDisposable()

  @BeforeEach
  fun setUp() {
    // if possible, use the language level, that corresponds to the build's jdk to avoid various compatibility warnings in compiler output
    val languageLevel = BuildManager.getBuildProcessRuntimeSdk(myProject).second?.maxLanguageLevel ?: LanguageLevel.JDK_1_8
    IdeaTestUtil.setProjectLanguageLevel(myProject, languageLevel)
    buildViewTestFixture = BuildViewTestFixture(myProject)
    buildViewTestFixture.setUp()
  }

  @AfterEach
  fun tearDown() {
    runAll (
      { if (::buildViewTestFixture.isInitialized) buildViewTestFixture.tearDown() },
      { Disposer.dispose(testDisposable) },
    )
  }

  @Test
  fun `test empty build`() {
    fixture.make(compilerManager.createProjectCompileScope(myProject))
    assertBuildViewTree(buildView) {
      assertNode("build finished") {
        assertConsoleText("")
      }
    }

    rebuildProject(false)
    assertBuildViewTree(buildView) {
      assertNode("rebuild finished") {
        assertConsoleText("")
      }
    }

    fixture.compile(compilerManager.createProjectCompileScope(myProject), true)
    assertBuildViewTree(buildView) {
      assertNode("recompile finished") {
        assertConsoleText("")
      }
    }
  }

  @Test
  fun `test successful build`() {
    val file = fixture.createFile("src/A.java", "public class A {}")
    val srcRoot = file.parent
    val module = fixture.addModule("a", srcRoot)
    val propFile = fixture.createFile("resources/foo.properties", "bar=baz")
    runWriteActionAndWait { addSourceRoot(module, propFile.parent, JavaResourceRootType.RESOURCE) }

    build(module)
    assertBuildViewTree(buildView) {
      assertNode("build finished")
    }

    runWithProgressExIndicatorSupport { rebuildProject() }
    assertBuildViewTree(buildView) {
      assertNode("rebuild finished")
    }
    assertBuildViewNode(buildView, "rebuild finished") {
      val output = it.consoleText
      assertThat(output).startsWith(if (AdvancedSettings.getBoolean("compiler.unified.ic.implementation")) """
          Clearing build system data…
          Executing pre-compile tasks…
          Cleaning output directories…
          Running 'before' tasks
          Checking sources
          Copying resources… [a]
          Updating dependency information… [a]
          Parsing java… [a]
          Writing classes… [a]
          Adding pattern assertions… [a]
          Adding nullability assertions… [a]
          Running 'after' tasks
        """.trimIndent() else """
          Clearing build system data…
          Executing pre-compile tasks…
          Cleaning output directories…
          Running 'before' tasks
          Checking sources
          Copying resources… [a]
          Parsing java… [a]
          Writing classes… [a]
          Adding pattern assertions… [a]
          Adding nullability assertions… [a]
          Updating dependency information… [a]
          Running 'after' tasks
        """.trimIndent())
      assertThat(output).contains("Finished, saving caches…\n" +
                                  "Executing post-compile tasks…\n" +
                                  "Synchronizing output directories…")
    }

    runWithProgressExIndicatorSupport { rebuild(module) }
    assertBuildViewTree(buildView) {
      assertNode("recompile finished")
    }
    assertBuildViewNode(buildView, "recompile finished") {
      val output = it.consoleText
      assertThat(output).startsWith(if (AdvancedSettings.getBoolean("compiler.unified.ic.implementation")) """
        Executing pre-compile tasks…
        Cleaning output directories…
        Running 'before' tasks
        Checking sources
        Copying resources… [a]
        Updating dependency information… [a]
        Parsing java… [a]
        Writing classes… [a]
        Adding pattern assertions… [a]
        Adding nullability assertions… [a]
        Running 'after' tasks
      """.trimIndent() else """
        Executing pre-compile tasks…
        Cleaning output directories…
        Running 'before' tasks
        Checking sources
        Copying resources… [a]
        Parsing java… [a]
        Writing classes… [a]
        Adding pattern assertions… [a]
        Adding nullability assertions… [a]
        Updating dependency information… [a]
        Running 'after' tasks
      """.trimIndent())
      assertThat(output).contains("Finished, saving caches…\n" +
                                  "Executing post-compile tasks…\n" +
                                  "Synchronizing output directories…")
    }
  }

  @Test
  fun `test build with compile error`() {
    val file = fixture.createFile("src/A.java", "public class A a{}foo")
    val srcRoot = file.parent
    val module = fixture.addModule("a", srcRoot)

    build(module, true)
    assertBuildViewTree(buildView) {
      assertNode("build failed") {
        assertNode("A.java") {
          assertNode("'{' expected")
          assertNode("reached end of file while parsing")
        }
      }
    }

    rebuildProject(true)
    assertBuildViewTree(buildView) {
      assertNode("rebuild failed") {
        assertNode("A.java") {
          assertNode("'{' expected")
          assertNode("reached end of file while parsing")
        }
      }
    }

    rebuild(module, true)
    assertBuildViewTree(buildView) {
      assertNode("recompile failed") {
        assertNode("A.java") {
          assertNode("'{' expected")
          assertNode("reached end of file while parsing")
        }
      }
    }
  }

  @Test
  fun `test build workspace settings sync`() {
    val workspaceConfiguration = myProject.service<CompilerWorkspaceConfiguration>()
    val oldAutoShowErrorsInEditor = workspaceConfiguration.AUTO_SHOW_ERRORS_IN_EDITOR

    assertEquals(oldAutoShowErrorsInEditor, myProject.service<BuildWorkspaceConfiguration>().isShowFirstErrorInEditor)
    try {
      workspaceConfiguration.AUTO_SHOW_ERRORS_IN_EDITOR = false
      assertFalse(myProject.service<BuildWorkspaceConfiguration>().isShowFirstErrorInEditor)

      workspaceConfiguration.AUTO_SHOW_ERRORS_IN_EDITOR = true
      assertTrue(myProject.service<BuildWorkspaceConfiguration>().isShowFirstErrorInEditor)
    } finally {
      workspaceConfiguration.AUTO_SHOW_ERRORS_IN_EDITOR = oldAutoShowErrorsInEditor
    }
  }

  @Test
  fun `test build autoShowFirstError`() {
    val workspaceConfiguration = myProject.service<CompilerWorkspaceConfiguration>()
    val oldAutoShowErrorsInEditor = workspaceConfiguration.AUTO_SHOW_ERRORS_IN_EDITOR

    try {
      val file = fixture.createFile("src/A.java", "public class A a{}foo")
      val srcRoot = file.parent
      val module = fixture.addModule("a", srcRoot)

      workspaceConfiguration.AUTO_SHOW_ERRORS_IN_EDITOR = false
      build(module, true)

      val fileEditorManager = FileEditorManager.getInstance(myProject)
      assertThat(fileEditorManager.selectedFiles).isEmpty()
      assertNull(fileEditorManager.selectedEditor)

      workspaceConfiguration.AUTO_SHOW_ERRORS_IN_EDITOR = true
      rebuildProject(true)

      waitUntilAssertSucceedsBlocking { assertThat(fileEditorManager.selectedFiles).containsExactly(file) }
      runInEdtAndWait { awaitPendingNavigation(myProject) }
      val logicalPosition = (fileEditorManager.selectedEditor as TextEditor).editor.caretModel.logicalPosition
      assertEquals(0, logicalPosition.line)
      assertEquals(14, logicalPosition.column)
    } finally {
      workspaceConfiguration.AUTO_SHOW_ERRORS_IN_EDITOR = oldAutoShowErrorsInEditor
    }
  }

  @Test
  @Suppress("DialogTitleCapitalization")
  fun `test build messages started with carriage return`() {
    val module = fixture.addModule("a", null)
    myProject.messageBus.connect(fixture.testRootDisposable).subscribe(CompilerTopics.COMPILATION_STATUS, object : CompilationStatusListener {
      override fun compilationFinished(aborted: Boolean, errors: Int, warnings: Int, compileContext: CompileContext) {
        compileContext.addMessage(INFORMATION, "some progress 0%", null, -1, -1)
        compileContext.addMessage(INFORMATION, "\rsome progress 30%", null, -1, -1)
        compileContext.addMessage(INFORMATION, "\rsome progress 60%", null, -1, -1)
        compileContext.addMessage(INFORMATION, "another message\n", null, -1, -1)
        compileContext.addMessage(WARNING, "another yellow message\n", null, -1, -1)
        compileContext.addMessage(INFORMATION, "\rsome progress 90%", null, -1, -1)
        compileContext.addMessage(INFORMATION, "\rsome progress 95%", null, -1, -1)
        compileContext.addMessage(INFORMATION, "this message will be dropped because of subsequent message started with CR", null, -1, -1)
        compileContext.addMessage(INFORMATION, "\rsome progress 99%", null, -1, -1)
        compileContext.addMessage(INFORMATION, "\rsome progress 100%", null, -1, -1)
      }
    })
    build(module)
    assertBuildViewTree(buildView) {
      assertNode("build finished") {
        assertConsoleText("some progress 60%\n" +
                          "another message\n" +
                          "another yellow message\n" +
                          "some progress 95%\n" +
                          "some progress 100%")
        assertNode("another yellow message")
      }
    }
  }

  private fun build(module: Module, errorsExpected: Boolean = false): CompilationLog? {
    val compileScope = compilerManager.createModuleCompileScope(module, false)
    return fixture.compile(compileScope, false, errorsExpected)
  }

  private fun rebuild(module: Module, errorsExpected: Boolean = false): CompilationLog? {
    val compileScope = compilerManager.createModuleCompileScope(module, false)
    return fixture.compile(compileScope, true, errorsExpected)
  }

  private fun rebuildProject(errorsExpected: Boolean = false): CompilationLog? {
    return fixture.compile(errorsExpected) { compileStatusNotification: CompileStatusNotification? ->
      compilerManager.rebuild(compileStatusNotification)
    }
  }

  private fun runWithProgressExIndicatorSupport(action: () -> Unit) {
    PlatformTestUtil.withSystemProperty<Nothing>("intellij.progress.task.ignoreHeadless", "true", action)
  }
}
