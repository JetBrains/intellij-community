// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.editorconfig.configmanagement

import com.intellij.application.options.CodeStyle
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiUtilCore
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.editorconfig.Utils
import org.editorconfig.configmanagement.extended.EditorConfigCodeStyleSettingsModifier
import org.jetbrains.annotations.TestOnly
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Turns on the EditorConfig support for the test and copies the test data directory of the test to a temporary directory.
 *
 * The test data directory is `<community>/<relativePath>/<test name>`.
 * The test name is the test method name without the `test` prefix, with a lowercase first letter.
 * The copy keeps the `.editorconfig` files of the repository out of the test.
 * After the test, the fixture turns the support off and restores the code style settings of the project.
 * Declare the result as an instance property, because the fixture reads the test method.
 */
@TestOnly
fun editorConfigFileSettingsFixture(projectFixture: TestFixture<Project>, relativePath: String): TestFixture<EditorConfigFileSettingsFixture> =
  testFixture("editorConfigFileSettingsFixture") { context ->
    val project = projectFixture.init()
    val tempDir = tempPathFixture().init()
    CodeStyle.dropTemporarySettings(project)
    val originalSettings = CodeStyle.createTestSettings(CodeStyle.getSettings(project))
    EditorConfigCodeStyleSettingsModifier.Handler.setEnabledInTests(true)
    Utils.isEnabledInTests = true

    val testName = PlatformTestUtil.getTestName(context.extensionContext.requiredTestMethod.name, true)
    val testDataDir = Paths.get(PathManagerEx.getCommunityHomePath(), relativePath, testName)
    val contentDir = tempDir.resolve(FileUtil.sanitizeFileName(testName, false))
    FileUtil.copyDir(testDataDir.toFile(), contentDir.toFile())
    initialized(EditorConfigFileSettingsFixture(project, contentDir)) {
      Utils.isEnabledInTests = false
      EditorConfigCodeStyleSettingsModifier.Handler.setEnabledInTests(false)
      CodeStyle.getSettings(project).copyFrom(originalSettings)
    }
  }

/**
 * The project and the copy of the test data directory of [editorConfigFileSettingsFixture].
 */
@TestOnly
class EditorConfigFileSettingsFixture internal constructor(val project: Project, val testDataPath: Path) {
  fun findPsiFile(name: String): PsiFile {
    val virtualFile = getVirtualFile(name)
    return ReadAction.computeBlocking<PsiFile, Throwable> { PsiUtilCore.getPsiFile(project, virtualFile) }
  }

  fun getVirtualFile(name: String): VirtualFile {
    val file = testDataPath.resolve(name)
    return VirtualFileManager.getInstance().refreshAndFindFileByNioPath(file) ?: throw AssertionError("Can not find the file$file")
  }
}
