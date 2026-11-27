// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.file.impl

import com.intellij.lang.Language
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.testFramework.junit5.projectStructure.fixture.multiverseProjectFixture
import com.intellij.psi.LanguageSubstitutor
import com.intellij.psi.LanguageSubstitutors
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PerformanceUnitTest
import com.intellij.testFramework.PsiRevalidationTestUtil
import com.intellij.testFramework.SkipSlowTestLocally
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.StressTestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.fileOrDirInProjectFixture
import com.intellij.tools.ide.metrics.benchmark.Benchmark
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * Benchmarks for [ViewProviderRevalidator], the revalidation pass of [EagerViewProviderRevalidation].
 *
 * Each round is one bulk invalidation of a project with many files, and the work until each file has its final PSI:
 * - [benchmarkEagerRevalidationOfEquivalentFiles]: the pass evaluates each file, and each file keeps its PSI.
 * - [benchmarkEagerRevalidationWithReloads]: the pass evaluates each file and reloads it.
 * - [benchmarkLazyRevalidationBaseline]: the switch is off, and the lookups evaluate each file. Compare the eager
 *   benchmarks with this number.
 *
 * See `smartPointerBenchmarks.kt` for the rules a body must follow.
 */
@SkipSlowTestLocally
@StressTestApplication
@PerformanceUnitTest
internal class ViewProviderRevalidatorPerformanceTest {
  private val projectFixture = multiverseProjectFixture(withSharedSourceEnabled = true, openAfterCreation = true) {
    module("revalidation") {
      contentRoot("contentRoot") {
        sourceRoot("many") {}
      }
    }
  }

  private val project by projectFixture
  private val manyRoot by projectFixture.fileOrDirInProjectFixture("revalidation/contentRoot/many")

  // Strong references. The view provider cache holds the view providers that are reachable from here only.
  private val manyFiles = mutableListOf<VirtualFile>()
  private val manyPsiFiles = mutableListOf<PsiFile>()

  /**
   * The number holds the marking write action and the evaluation of all files in the background.
   * No file changes, so the pass reloads nothing.
   */
  @Test
  fun benchmarkEagerRevalidationOfEquivalentFiles(@TestDisposable disposable: Disposable) {
    EagerViewProviderRevalidation.setEnabledInTests(true, disposable)
    val substitutor = registerSubstitutor(disposable)
    timeoutRunBlocking(timeout = BENCHMARK_PREPARE_TIMEOUT) { prepareManyFiles() }

    Benchmark.newBenchmark("eager revalidation of equivalent files") {
      repeat(EQUIVALENT_ROUNDS) {
        substitutor.calls.set(0)
        project.bulkInvalidatePsi()
        PsiRevalidationTestUtil.waitForRevalidation(project)
        assertAllFilesEvaluated(substitutor)
      }
    }
      .setup { PsiRevalidationTestUtil.waitForRevalidation(project) }
      .attempts(BENCHMARK_ATTEMPTS)
      .start("${javaClass.name}.benchmarkEagerRevalidationOfEquivalentFiles")

    runReadActionBlocking {
      for (i in manyFiles.indices) {
        assertTrue(manyPsiFiles[i].isValid, "The PSI file $i is invalid")
        assertSame(manyPsiFiles[i], PsiManager.getInstance(project).findFile(manyFiles[i]), "The PSI file $i was reloaded")
      }
    }
  }

  /**
   * Each round changes the language of all files. So the number holds the marking write action, the evaluation of
   * all files, the write action that reloads them, and the lookups that create the new PSI files.
   * The new PSI files go to [manyPsiFiles], so the next round has the view providers to evaluate.
   */
  @Test
  fun benchmarkEagerRevalidationWithReloads(@TestDisposable disposable: Disposable) {
    EagerViewProviderRevalidation.setEnabledInTests(true, disposable)
    val substitutor = registerSubstitutor(disposable)
    timeoutRunBlocking(timeout = BENCHMARK_PREPARE_TIMEOUT) { prepareManyFiles() }

    Benchmark.newBenchmark("eager revalidation with reloads") {
      repeat(RELOAD_ROUNDS) {
        substitutor.substitute = !substitutor.substitute
        substitutor.calls.set(0)
        project.bulkInvalidatePsi()
        PsiRevalidationTestUtil.waitForRevalidation(project)
        assertAllFilesEvaluated(substitutor)
        for (i in manyPsiFiles.indices) {
          assertFalse(manyPsiFiles[i].isValid, "The pass did not reload the file $i")
        }
        findAllFiles()
      }
    }
      .setup {
        PsiRevalidationTestUtil.waitForRevalidation(project)
        findAllFiles()
      }
      .attempts(BENCHMARK_ATTEMPTS)
      .start("${javaClass.name}.benchmarkEagerRevalidationWithReloads")

    val expectedLanguage = if (substitutor.substitute) RevalidatorBenchmarkLanguage else PlainTextLanguage.INSTANCE
    runReadActionBlocking {
      for (i in manyFiles.indices) {
        val viewProvider = PsiManager.getInstance(project).findViewProvider(manyFiles[i])
        assertEquals(expectedLanguage, viewProvider?.baseLanguage, "The file $i has a wrong language")
      }
    }
  }

  /**
   * The switch is off. The number holds the marking write action and the lookups of all files, which evaluate each
   * file and drop the mark.
   */
  @Test
  fun benchmarkLazyRevalidationBaseline(@TestDisposable disposable: Disposable) {
    EagerViewProviderRevalidation.setEnabledInTests(false, disposable)
    val substitutor = registerSubstitutor(disposable)
    timeoutRunBlocking(timeout = BENCHMARK_PREPARE_TIMEOUT) { prepareManyFiles() }

    Benchmark.newBenchmark("lazy revalidation baseline") {
      repeat(EQUIVALENT_ROUNDS) {
        substitutor.calls.set(0)
        project.bulkInvalidatePsi()
        runReadActionBlocking {
          for (i in manyFiles.indices) {
            assertSame(manyPsiFiles[i], PsiManager.getInstance(project).findFile(manyFiles[i]), "The PSI file $i was reloaded")
          }
        }
        assertAllFilesEvaluated(substitutor)
      }
    }
      .setup { runReadActionBlocking { manyFiles.forEach { PsiManager.getInstance(project).findFile(it) } } }
      .attempts(BENCHMARK_ATTEMPTS)
      .start("${javaClass.name}.benchmarkLazyRevalidationBaseline")

    assertTrue(manyPsiFiles.all { it.isValid }, "Every file must still be valid")
  }

  // --- preparation ---

  private suspend fun prepareManyFiles() {
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    PsiRevalidationTestUtil.awaitRevalidation(project)
    manyFiles += edtWriteAction {
      (0 until FILE_COUNT).map { i ->
        manyRoot.createChildData(this, "$FILE_PREFIX$i.txt").also { VfsUtil.saveText(it, blankText(FILE_LENGTH)) }
      }
    }
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    PsiRevalidationTestUtil.awaitRevalidation(project)
    readAction {
      for (vFile in manyFiles) {
        manyPsiFiles += PsiManager.getInstance(project).findFile(vFile)!!
      }
    }
    assertEquals(FILE_COUNT, manyPsiFiles.size)
  }

  private fun registerSubstitutor(disposable: Disposable): TogglingLanguageSubstitutor {
    val substitutor = TogglingLanguageSubstitutor()
    LanguageSubstitutors.getInstance().addExplicitExtension(PlainTextLanguage.INSTANCE, substitutor, disposable)
    return substitutor
  }

  /** Proves that the round evaluated each file: each evaluation asks the substitutor for the language of the file. */
  private fun assertAllFilesEvaluated(substitutor: TogglingLanguageSubstitutor) {
    val calls = substitutor.calls.get()
    assertTrue(calls >= FILE_COUNT, "The round evaluated $calls files of $FILE_COUNT")
  }

  private fun findAllFiles() {
    val psiFiles = runReadActionBlocking {
      manyFiles.map { PsiManager.getInstance(project).findFile(it)!! }
    }
    manyPsiFiles.clear()
    manyPsiFiles += psiFiles
  }

  /**
   * When [substitute] is set, the files of the benchmark get [RevalidatorBenchmarkLanguage].
   * So each change of [substitute] makes the evaluation find a changed file.
   * [calls] counts the calls for the files of the benchmark.
   */
  private class TogglingLanguageSubstitutor : LanguageSubstitutor() {
    val calls: AtomicInteger = AtomicInteger()

    @Volatile
    var substitute: Boolean = false

    override fun getLanguage(file: VirtualFile, project: Project): Language? {
      if (!file.name.startsWith(FILE_PREFIX)) return null
      calls.incrementAndGet()
      return if (substitute) RevalidatorBenchmarkLanguage else null
    }
  }

  private object RevalidatorBenchmarkLanguage : Language("ViewProviderRevalidatorBenchmarkLanguage")

  private companion object {
    const val FILE_PREFIX: String = "revalidated"
    const val FILE_COUNT: Int = 1_000
    const val FILE_LENGTH: Int = 100
    const val EQUIVALENT_ROUNDS: Int = 30
    const val RELOAD_ROUNDS: Int = 10
  }
}
