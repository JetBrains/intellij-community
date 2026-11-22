// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler

import com.intellij.concurrency.installThreadContext
import com.intellij.java.compiler.fragments.ForkedJavacCompiler
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.SystemProperties
import com.intellij.util.concurrency.BlockingJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

@TestApplication
class ForkedJavacCompilerTest {
  private val project: Project by projectFixture()
  private val tempDir: Path by tempPathFixture()

  /**
   * LSP-2502: the debugger compiles a Java condition on a worker whose job its teardown joins. The kept-alive javac
   * belongs to the compiler, so the job of the first caller must not wait for its output readers.
   */
  @Test
  fun `a kept-alive javac does not hold the job of the caller`() {
    val source = tempDir.resolve("src").resolve("Fragment.java")
    Files.createDirectories(source.parent)
    Files.writeString(source, "class Fragment { int value() { return 42; } }")
    val outputDir = Files.createDirectories(tempDir.resolve("out")).toFile()
    val sdk = JavaSdk.getInstance().createJdk("javac runtime", SystemProperties.getJavaHome())
    val compiler = ForkedJavacCompiler(project, keepProcessAlive = true) { Files.createDirectories(tempDir.resolve("javac")).toFile() }
    try {
      val callerJob = Job()
      val classes = installThreadContext(BlockingJob(callerJob)).use {
        compiler.compile(sdk, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), listOf(source.toFile()), outputDir)
      }
      assertFalse(classes.isEmpty(), "javac must compile the fragment")

      callerJob.complete()
      assertNotNull(runBlocking { withTimeoutOrNull(5.seconds) { callerJob.join() } }, "the caller job must not wait for the kept-alive javac")
      assertFalse(compiler.waitForExternalJavacToTerminate(100, TimeUnit.MILLISECONDS), "javac must still be alive")
    }
    finally {
      assertTrue(compiler.stop(1, TimeUnit.MINUTES), "the stopped compiler's javac must terminate")
    }
  }
}
