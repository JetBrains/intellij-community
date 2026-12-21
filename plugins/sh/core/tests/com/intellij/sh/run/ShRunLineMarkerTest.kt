package com.intellij.sh.run

// @spec plugins/sh/spec/windows-batch-file-run-configuration.spec.md

import com.intellij.openapi.actionSystem.ActionWithDelegate
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.util.Disposer
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.channels.EelDelicateApi
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.setEelDescriptor
import com.intellij.platform.productMode.ProductMode
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS

/** A Linux environment of a project, such as WSL. */
private val WSL = object : EelDescriptor {
  override val name: String = "wsl"
  override val osFamily: EelOsFamily = EelOsFamily.Posix
}

@TestApplication
class ShRunLineMarkerTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @Test
  fun testRunMarkerPresenceInSmartMode() {
    myFixture.addFileToProject("script.sh", "#!/usr/bin/env bash")
    assertThat(myFixture.findAllGutters("script.sh")).hasSize(1)
  }

  @Test
  fun testRunMarkerClickOpensPopupWithRunAndModifyRunConfiguration() {
    myFixture.addFileToProject("popup.sh", "#!/usr/bin/env bash")
    val renderer = myFixture.findAllGutters("popup.sh").single() as GutterIconRenderer

    assertThat(renderer.clickAction).isNull()
    assertThat(renderer.popupMenuActions!!.getChildren(null).map { (it as ActionWithDelegate<*>).delegate })
      .hasExactlyElementsOfTypes(ShRunFileAction::class.java, ShModifyRunConfigurationAction::class.java)
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun testRunMarkerForBatchFile() {
    myFixture.addFileToProject("script.bat", "@echo off\r\necho test\r\n")
    assertThat(myFixture.findAllGutters("script.bat")).hasSize(1)
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  fun testNoRunMarkerForBatchFileOutsideWindows() {
    for (name in listOf("unix.bat", "unix.cmd")) {
      myFixture.addFileToProject(name, "@echo off\r\necho test\r\n")
      assertThat(myFixture.findAllGutters(name)).describedAs(name).isEmpty()
    }
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun testRunMarkerOfBatchFileIsOnFirstLineOnly() {
    val file = myFixture.addFileToProject("first.bat", "@echo off\necho one\necho two\n")
    myFixture.configureFromExistingVirtualFile(file.virtualFile)
    assertThat(myFixture.findAllGutters()).hasSize(1)

    for (line in 0..2) {
      runInEdtAndWait { myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.getLineStartOffset(line)) }
      assertThat(myFixture.findGuttersAtCaret()).describedAs("line $line").hasSize(if (line == 0) 1 else 0)
    }
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun testBackendOfRemoteDevelopmentShowsRunMarkerForBatchFile() {
    myFixture.addFileToProject("backend.bat", "@echo off\r\necho test\r\n")
    withProductMode(ProductMode.BACKEND) {
      assertThat(myFixture.findAllGutters("backend.bat")).hasSize(1)
    }
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun testFrontendOfRemoteDevelopmentGivesNoRunMarkerOfItsOwn() {
    myFixture.addFileToProject("frontend.bat", "@echo off\r\necho test\r\n")
    withProductMode(ProductMode.FRONTEND) {
      assertThat(myFixture.findAllGutters("frontend.bat")).isEmpty()
    }
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  @Suppress("VisibleToClassesUsage")
  @OptIn(EelDelicateApi::class)
  fun testNoRunMarkerForBatchFileInProjectOfLinuxEnvironment() {
    myFixture.addFileToProject("wsl.bat", "@echo off\r\necho test\r\n")
    myFixture.addFileToProject("wsl.cmd", "@echo off\r\necho test\r\n")
    myFixture.addFileToProject("wsl.sh", "echo test\n")
    myFixture.project.setEelDescriptor(WSL)
    try {
      assertThat(myFixture.project.getEelDescriptor().osFamily).isEqualTo(EelOsFamily.Posix)
      assertThat(myFixture.findAllGutters("wsl.bat")).isEmpty()
      assertThat(myFixture.findAllGutters("wsl.cmd")).isEmpty()
      val renderer = myFixture.findAllGutters("wsl.sh").single() as GutterIconRenderer
      val popup = renderer.popupMenuActions as DefaultActionGroup
      assertThat(popup.childActionsOrStubs.map { (it as ActionWithDelegate<*>).delegate })
        .hasExactlyElementsOfTypes(ShRunFileAction::class.java, ShModifyRunConfigurationAction::class.java)
    }
    finally {
      myFixture.project.setEelDescriptor(LocalEelDescriptor)
    }
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun testRunMarkerForCmdFileAndUpperCaseExtensions() {
    for (name in listOf("build.cmd", "UPPER.BAT", "UPPER.CMD", "Mixed.Bat")) {
      myFixture.addFileToProject(name, "@echo off\r\necho test\r\n")
      assertThat(myFixture.findAllGutters(name)).describedAs(name).hasSize(1)
    }
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun testNoRunMarkerForFileThatOnlyContainsBatchExtension() {
    for (name in listOf("script.bat.txt", "script.batch", "cmd.txt")) {
      myFixture.addFileToProject(name, "@echo off\r\necho test\r\n")
      assertThat(myFixture.findAllGutters(name)).describedAs(name).isEmpty()
    }
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun testBatchFileGutterPopupHasRunAndModifyRunConfiguration() {
    myFixture.addFileToProject("popup.bat", "@echo off\r\necho test\r\n")
    val renderer = myFixture.findAllGutters("popup.bat").single() as GutterIconRenderer
    val popup = renderer.popupMenuActions as DefaultActionGroup
    assertThat(popup.childActionsOrStubs.map { (it as ActionWithDelegate<*>).delegate })
      .hasExactlyElementsOfTypes(ShRunFileAction::class.java, ShModifyRunConfigurationAction::class.java)
  }

  @Test
  fun testRunMarkerPresenceInDumbMode() {
    myFixture.addFileToProject("script.sh", "#!/usr/bin/env bash")
    CodeInsightTestFixtureImpl.mustWaitForSmartMode(false, myFixture.testRootDisposable)
    DumbModeTestUtils.runInDumbModeSynchronously(myFixture.project) {
      assertThat(myFixture.findAllGutters("script.sh")).hasSize(1)
    }
  }

  /** Runs [block] while the product mode is [mode]. */
  private fun withProductMode(mode: ProductMode, block: () -> Unit) {
    val disposable = Disposer.newDisposable("product mode $mode")
    try {
      setProductMode(mode, disposable)
      block()
    }
    finally {
      Disposer.dispose(disposable)
    }
  }
}
