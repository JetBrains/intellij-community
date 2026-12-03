// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections.internal

import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.Iconable
import com.intellij.psi.JavaRecursiveElementWalkingVisitor
import com.intellij.psi.PsiElement
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.PathUtil

/**
 * The fixture of the [UnsafeReturnStatementVisitorInspection] tests on a heavy project. Create it with [unsafeReturnStatementVisitorInspectionFixture].
 *
 * The module has the real PSI libraries and the JetBrains annotations.
 */
class UnsafeReturnStatementVisitorInspectionFixture internal constructor(
  /**
   * The code insight fixture of the test.
   */
  val fixture: JavaCodeInsightTestFixture,
  private val fileExtension: String,
  private val testName: String,
) {
  /**
   * Checks the highlighting of the test data file `<test name>.<file extension>`.
   */
  fun doTest() {
    fixture.testHighlighting("$testName.$fileExtension")
  }
}

/**
 * Creates an [UnsafeReturnStatementVisitorInspectionFixture] with a new heavy project for each test. Declare it as an instance field.
 *
 * [testDataPath] is the absolute test data path. [fileExtension] is the extension of the test data files.
 */
fun unsafeReturnStatementVisitorInspectionFixture(
  testDataPath: String,
  fileExtension: String,
): TestFixture<UnsafeReturnStatementVisitorInspectionFixture> = testFixture("unsafeReturnStatementVisitorInspectionFixture") { context ->
  val fixture = javaModuleCodeInsightFixture(testDataPath, true) { moduleBuilder ->
    moduleBuilder.addLibrary("platform-core-api", PathUtil.getJarPathForClass(PsiElement::class.java))
    moduleBuilder.addLibrary("platform-util", PathUtil.getJarPathForClass(Iconable::class.java))
    moduleBuilder.addLibrary("java-psi", PathUtil.getJarPathForClass(JavaRecursiveElementWalkingVisitor::class.java))
  }.init()
  fixture.enableInspections(UnsafeReturnStatementVisitorInspection())
  ModuleRootModificationUtil.updateModel(fixture.module, DefaultLightProjectDescriptor::addJetBrainsAnnotations)
  val testName = PlatformTestUtil.getTestName(context.extensionContext.requiredTestMethod.name, false)
  initialized(UnsafeReturnStatementVisitorInspectionFixture(fixture, fileExtension, testName)) {}
}
