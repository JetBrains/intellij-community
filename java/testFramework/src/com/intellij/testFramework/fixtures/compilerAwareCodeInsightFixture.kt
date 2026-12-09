// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.fixtures

import com.intellij.java.testFramework.backend.CompilerTestUtil
import com.intellij.openapi.compiler.CompilerMessageCategory
import com.intellij.openapi.module.ModuleManager
import com.intellij.pom.java.LanguageLevel
import com.intellij.testFramework.CompilerTester
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.builders.JavaModuleFixtureBuilder
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.annotations.TestOnly
import java.nio.file.Path
import java.util.function.Consumer
import kotlin.io.path.readText

/**
 * Creates a [CompilerAwareCodeInsightFixture] with a new heavy project for each test, as [CompilerAwareFixtureTestCase] does.
 * Declare the result as an instance field.
 *
 * The code insight fixture comes from [javaModuleCodeInsightFixture], and its module has [moduleLanguageLevel].
 * [tune] gets the module builder after the language level is set and before the project opens, as `tuneFixture` of the JUnit 3 base.
 * After the setup, the project language level is 11, as in the JUnit 3 base.
 * [testDataPath] is the absolute test data path.
 */
@TestOnly
@JvmOverloads
fun compilerAwareCodeInsightFixture(
  testDataPath: String,
  moduleLanguageLevel: LanguageLevel = LanguageLevel.JDK_11,
  tune: Consumer<JavaModuleFixtureBuilder<*>> = Consumer { },
): TestFixture<CompilerAwareCodeInsightFixture> = testFixture("compilerAwareCodeInsightFixture") { context ->
  val codeInsightFixture = javaModuleCodeInsightFixture(testDataPath, tune = {
    it.setLanguageLevel(moduleLanguageLevel)
    tune.accept(it)
  }).init()
  IdeaTestUtil.setProjectLanguageLevel(codeInsightFixture.project, LanguageLevel.JDK_11)
  val fixture = CompilerAwareCodeInsightFixture(codeInsightFixture, context.extensionContext.requiredTestMethod.name)
  initialized(fixture) {
    fixture.tearDown()
  }
}

/**
 * A [JavaCodeInsightTestFixture] that builds its project with the JPS build, as [CompilerAwareFixtureTestCase] gives it.
 *
 * The members run on the test thread. The build runs on the EDT, as [CompilerTester] expects.
 * After the test, the fixture tears down the [CompilerTester] and saves the application settings.
 */
@TestOnly
class CompilerAwareCodeInsightFixture internal constructor(
  val fixture: JavaCodeInsightTestFixture,
  private val testName: String,
) {
  private var compilerTester: CompilerTester? = null

  /**
   * Creates the [CompilerTester] for the modules of the project. Call it before [rebuildProject].
   */
  fun installCompiler() {
    val project = fixture.project
    compilerTester = runInEdtAndGet { CompilerTester(project, ModuleManager.getInstance(project).modules.asList(), null) }
  }

  /**
   * Adds the test data files `<test data path><test method name>/<file name>` to the project, and then calls [rebuildProject].
   */
  fun compileAndIndexData(vararg fileNames: String) {
    for (fileName in fileNames) {
      fixture.addFileToProject(fileName, Path.of(fixture.testDataPath + testName + "/" + fileName).readText())
    }
    rebuildProject()
  }

  /**
   * Rebuilds the project, and fails when the build reports an error.
   */
  fun rebuildProject() {
    val tester = checkNotNull(compilerTester) { "Call installCompiler before the build" }
    for (message in runInEdtAndGet { tester.rebuild() }) {
      if (message.category == CompilerMessageCategory.ERROR) {
        throw AssertionError("File: " + message.virtualFile + ", " + message.message)
      }
    }
  }

  internal fun tearDown() {
    runInEdtAndWait {
      try {
        compilerTester?.tearDown()
      }
      finally {
        compilerTester = null
        CompilerTestUtil.saveApplicationSettings()
      }
    }
  }
}
