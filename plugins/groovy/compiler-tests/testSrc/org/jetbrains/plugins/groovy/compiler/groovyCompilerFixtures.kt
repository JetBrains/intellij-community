// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.compiler

import com.intellij.compiler.CompilerConfiguration
import com.intellij.compiler.CompilerConfigurationImpl
import com.intellij.debugger.engine.DebugProcessEvents
import com.intellij.debugger.engine.DebugProcessImpl
import com.intellij.jarRepository.RemoteRepositoryDescription
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.pom.java.LanguageLevel
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestLoggerFactory
import com.intellij.testFramework.ThreadTracker
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.io.delete
import org.jetbrains.annotations.TestOnly
import org.jetbrains.plugins.groovy.RepositoryTestLibrary
import org.junit.jupiter.api.Assumptions.assumeFalse
import java.io.File
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * Creates a [GroovyCompilerFixture] with a new heavy project for each test. Declare the result as an instance field.
 *
 * The code insight fixture comes from [javaModuleCodeInsightFixture], and its module has the language level 11.
 * In a coverage build, the fixture skips the test.
 */
@TestOnly
fun groovyCompilerFixture(): TestFixture<GroovyCompilerFixture> = testFixture("groovyCompilerFixture") {
  assumeFalse(PlatformTestUtil.COVERAGE_ENABLED_BUILD, "The Groovy compiler tests do not run in a coverage build")
  var buildDir: Path? = null
  // the build system directory goes away after the project closes
  testFixture("groovyCompilerBuildDir") {
    initialized(Unit) {
      buildDir?.delete()
    }
  }.init()
  val testDataPath = PathManager.getHomePath().replace(File.separatorChar, '/')
  val codeInsightFixture = javaModuleCodeInsightFixture(testDataPath, tune = { it.setLanguageLevel(LanguageLevel.JDK_11) }).init()
  val fixture = GroovyCompilerFixture(codeInsightFixture)
  try {
    fixture.setUp()
  }
  catch (e: Throwable) {
    try {
      buildDir = fixture.tearDown()
    }
    catch (t: Throwable) {
      e.addSuppressed(t)
    }
    throw e
  }
  initialized(fixture) {
    buildDir = fixture.tearDown()
  }
}

/**
 * Creates a [GroovyDebugger] for the project of [compilerFixture]. Declare the result as an instance field.
 *
 * The fixture adds the Groovy 2.4 library to the main module, and enables the debug log of the debugger and of the test class.
 * After the test, the fixture waits for the end of the JDI threads.
 */
@TestOnly
fun groovyDebuggerFixture(compilerFixture: TestFixture<GroovyCompilerFixture>): TestFixture<GroovyDebugger> =
  testFixture("groovyDebuggerFixture") { context ->
    val compiler = compilerFixture.init()
    val testClass = context.extensionContext.requiredTestClass
    val debugger = GroovyDebugger(compiler, Logger.getInstance(testClass), "Starting " + testClass.name + "." + context.testName)
    compiler.addGroovyLibrary(compiler.module)
    TestLoggerFactory.enableDebugLogging(compiler.testRootDisposable, DebugProcessImpl::class.java, DebugProcessEvents::class.java,
                                         testClass)
    debugger.logger.info(debugger.testStartedLogMessage)
    initialized(debugger) {
      ThreadTracker.awaitJDIThreadsTermination(100, TimeUnit.SECONDS)
    }
  }

private val GROOVY_PLUGIN_RELEASE =
  RemoteRepositoryDescription("groovy.plugin.release", "JFrog Groovy Plugin Release repository",
                              "https://groovy.jfrog.io/artifactory/plugins-release-local/")

/**
 * Makes Groovy-Eclipse the compiler of the project of [compilerFixture].
 * The fixture downloads the batch compiler [artifactId] from the remote repositories of the IntelliJ project
 * and from the JFrog Groovy plugin release repository.
 */
@TestOnly
fun grEclipseCompilerFixture(compilerFixture: TestFixture<GroovyCompilerFixture>, artifactId: String): TestFixture<Unit> =
  testFixture("grEclipseCompilerFixture") {
    val project = compilerFixture.init().project
    (CompilerConfiguration.getInstance(project) as CompilerConfigurationImpl).setDefaultCompiler(GreclipseIdeaCompiler(project))
    val jarRoot = RepositoryTestLibrary.loadRoots(project, artifactId, GROOVY_PLUGIN_RELEASE).iterator().next().file
    GreclipseIdeaCompilerSettings.getSettings(project).greclipsePath = JarFileSystem.getInstance().getVirtualFileForJar(jarRoot)!!.path
    initialized(Unit) {}
  }
