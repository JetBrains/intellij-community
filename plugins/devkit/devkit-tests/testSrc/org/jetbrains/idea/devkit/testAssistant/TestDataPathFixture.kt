// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.testAssistant

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.pom.java.LanguageLevel
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiReference
import com.intellij.psi.util.PsiUtilCore
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.builders.JavaModuleFixtureBuilder
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.javaProjectBuilderCodeInsightFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.junit.jupiter.api.Assertions.assertEquals
import java.util.function.Consumer

/**
 * The fixture of the tests of the test data references. Create it with [testDataPathFixture] or [testDataReferenceFixture].
 *
 * The project has one Java module. The temp directory is the source content root of the module. The project language level is 1.6.
 */
class TestDataPathFixture internal constructor(
  /**
   * The code insight fixture of the test.
   */
  val fixture: JavaCodeInsightTestFixture,
  /**
   * The temp directory of [fixture], a content root of the module.
   */
  val contentRoot: VirtualFile,
  /**
   * The `contentRootSubdir` directory in [contentRoot].
   */
  val contentRootSubdir: VirtualFile,
  /**
   * The `projectSubdir` directory in the project base directory.
   */
  val projectSubdir: VirtualFile,
) {
  /**
   * Checks that the reference in the middle of the first [referenceText] in the configured file resolves to [virtualFile].
   * Call it from any thread.
   */
  fun assertResolvedTo(virtualFile: VirtualFile, referenceText: String) {
    runReadActionBlocking {
      val fileSystemItem = PsiUtilCore.findFileSystemItem(fixture.project, virtualFile)
      assertEquals(fileSystemItem, fixture.file.getReferenceForText(referenceText).resolve())
    }
  }

  private fun PsiFile.getReferenceForText(text: String): PsiReference {
    val textPosition = this.text.indexOf(text).also {
      if (it == -1) throw AssertionError("text \"$text\" not found in \"$name\" ")
    }
    return findReferenceAt(textPosition + (text.length) / 2) ?: throw AssertionError(
      "reference not found at \"$name\" for text \"$text\" position = $textPosition "
    )
  }
}

/**
 * Creates a [TestDataPathFixture] with a new heavy project for each test. Declare it as an instance field.
 *
 * [testDataPath] is the absolute test data path. When [addContentRoot] is `true`, the fixture adds the temp directory once more
 * as a plain content root, as `TestDataPathTestCase.tuneFixture` does. [tune] gets the module builder after that, before the project opens.
 */
@JvmOverloads
fun testDataPathFixture(
  testDataPath: String,
  addContentRoot: Boolean = true,
  tune: Consumer<JavaModuleFixtureBuilder<*>> = Consumer { },
): TestFixture<TestDataPathFixture> = testFixture("testDataPathFixture") {
  val fixture = javaProjectBuilderCodeInsightFixture(testDataPath) { projectBuilder, codeInsightFixture ->
    val moduleBuilder = projectBuilder.addModule(JavaModuleFixtureBuilder::class.java)
    moduleBuilder.addSourceContentRoot(codeInsightFixture.tempDirPath)
    if (addContentRoot) {
      moduleBuilder.addContentRoot(codeInsightFixture.tempDirPath)
    }
    tune.accept(moduleBuilder)
  }.init()
  IdeaTestUtil.setProjectLanguageLevel(fixture.project, LanguageLevel.JDK_1_6)
  val contentRoot = VfsUtil.createDirectoryIfMissing(fixture.tempDirPath)!!
  val (projectSubdir, contentRootSubdir) = runWriteActionAndWait {
    VfsUtil.createDirectoryIfMissing(fixture.project.basePath + "/projectSubdir")!! to
      contentRoot.createChildDirectory(this, "contentRootSubdir")
  }
  initialized(TestDataPathFixture(fixture, contentRoot, contentRootSubdir, projectSubdir)) {}
}

/**
 * Creates a [TestDataPathFixture] as [testDataPathFixture] does, and adds the stubs of `TestDataPath` and `TestDataFile`.
 * Declare it as an instance field.
 */
fun testDataReferenceFixture(testDataPath: String): TestFixture<TestDataPathFixture> = testFixture("testDataReferenceFixture") {
  val pathFixture = testDataPathFixture(testDataPath).init()
  pathFixture.fixture.addClass("package com.intellij.testFramework; public @interface TestDataPath { String value(); }")
  pathFixture.fixture.addClass("package com.intellij.testFramework; public @interface TestDataFile { }")
  initialized(pathFixture) {}
}
