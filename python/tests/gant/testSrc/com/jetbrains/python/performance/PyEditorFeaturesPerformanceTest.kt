// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.performance

import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.idea.TestFor
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.PerformanceUnitTest
import com.intellij.testFramework.runInEdtAndGet
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.PyCodeInsightCounters
import com.jetbrains.python.codeInsight.PyCodeInsightCounters.Counter
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyNamedParameter
import com.jetbrains.python.psi.resolve.CompletionVariantsProcessor
import com.jetbrains.python.refactoring.PyDefUseUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

/**
 * Checks member completion on a large class and find usages of a parameter in a project with many files.
 *
 * The gates run in the normal suite. The benchmarks are [PerformanceUnitTest] methods.
 */
@Subsystems.CodeCompletion
@Components.Completion
@Layers.Performance
@TestFor(classes = [PyCodeInsightCounters::class, CompletionVariantsProcessor::class])
class PyEditorFeaturesPerformanceTest : PyCodeInsightTestCase() {

  @JvmField
  @RegisterExtension
  val perf = PyPerfProbeExtension { myFixture }

  /** A prefix that keeps one member builds the lookup item of that member only. */
  @Test
  @TestFor(issues = ["PY-92694"])
  fun `member completion with a prefix does not grow with the class`() {
    assertGrowth("completion/lookup items", MEMBERS, PyGrowth.CONSTANT, PyKnownDefect("PY-92694", PyGrowth.LINEAR)) { members ->
      configureBigClass(members)
      perf.probe.work(setup = { configureCompletion(members, "m_${members - 1}") }) { complete() }.counters[Counter.COMPLETION_LOOKUP_ITEMS]
    }
  }

  @Test
  fun `member completion with a prefix gives the matching member`() {
    val members = MEMBERS.last()
    configureBigClass(members)
    configureCompletion(members, "m_${members - 1}")
    runInEdtAndGet { myFixture.completeBasic() }
    myFixture.checkResult("""
      from big_$members import Big
      Big().m_${members - 1}()
    """.trimIndent())
  }

  @PerformanceUnitTest
  @Test
  fun `member completion on a large class benchmark`() {
    val members = 2000
    configureBigClass(members)
    for (prefix in listOf("", "m_${members - 1}")) {
      perf.probe.report(perf.probe.measure("completion/n=$members/prefix='$prefix'", setup = { configureCompletion(members, prefix) }) {
        complete()
      })
    }
  }

  /** Only the shown items get the icon, so the variants infer no return type of a method. */
  @Test
  @TestFor(issues = ["PY-51321"])
  fun `member completion does not infer the types of the decorated methods`() {
    assertGrowth("completion_decorated/evaluations", DECORATED_MEMBERS, PyGrowth.CONSTANT) { members ->
      configureDecoratedCompletion(members)
      // Completion runs on other threads; the variants of the reference are the same work on this one
      perf.probe.work {
        runReadActionBlocking {
          val file = myFixture.file
          val reference = file.findReferenceAt(file.text.indexOf("self.m_") + "self.".length)!!
          assertTrue(reference.variants.size >= members, "The reference gives no variant for each method")
        }
      }[Counter.GET_TYPE_EVALUATIONS]
    }
  }

  @Test
  fun `member completion gives the decorated methods`() {
    val members = DECORATED_MEMBERS.last()
    configureDecoratedCompletion(members)
    val names = runInEdtAndGet {
      myFixture.completeBasic()
      myFixture.lookupElementStrings.orEmpty()
    }
    assertEquals((0 until members).map { "m_$it" }.toSet(), names.filter { it.startsWith("m_") }.toSet())
  }

  @PerformanceUnitTest
  @Test
  fun `member completion on a class of decorated methods benchmark`() {
    val members = 300
    perf.probe.report(perf.probe.measure("completion_decorated/n=$members", setup = { configureDecoratedCompletion(members) }) {
      complete()
    })
  }

  /**
   * Many project files use the name of the parameter, so the word index has the name in each file. The usages of a
   * parameter are in its function, so the search parses no other file.
   */
  @Test
  @TestFor(issues = ["PY-92693"])
  fun `find usages of a parameter does not grow with the project`() {
    assertGrowth("find_usages/project AST loads", FILES, PyGrowth.CONSTANT, PyKnownDefect("PY-92693", PyGrowth.LINEAR)) { files ->
      val parameter = configureFindUsages(files)
      perf.probe.work { assertEquals(1, findUsages(parameter)) }.astLoads.projectFiles
    }
  }

  @PerformanceUnitTest
  @Test
  fun `find usages of a parameter benchmark`() {
    val parameter = configureFindUsages(800)
    perf.probe.report(perf.probe.measure("find_usages/files=800") { findUsages(parameter) })
  }

  /** `big_N.py` with a class of [members] methods. */
  private fun configureBigClass(members: Int) {
    val code = buildString {
      appendLine("class Big:")
      for (i in 0 until members) appendLine("    def m_$i(self, a: int, b: str = '') -> list[int]: ...")
    }
    myFixture.addFileToProject("big_$members.py", code)
  }

  private fun configureCompletion(members: Int, prefix: String) {
    myFixture.configureByText("use_$members.py", """
      from big_$members import Big
      Big().$prefix<caret>
    """.trimIndent())
    perf.probe.cold()
  }

  /** One walk over the control flow finds the local names defined before the reference. */
  @Test
  @TestFor(classes = [PyDefUseUtil::class])
  fun `completion of a local name visits the control flow of the function once`() {
    assertGrowth("completion_local/instruction visits", LOCAL_NAMES, PyGrowth.LINEAR) { names ->
      val file = configureLocalNames(names)
      perf.probe.work {
        runReadActionBlocking {
          val reference = file.findReferenceAt(file.text.indexOf("use = v") + "use = ".length)!!
          val variants = reference.variants.map { (it as LookupElement).lookupString }
          assertTrue(variants.containsAll((0 until names).map { "v$it" }), "The reference does not give each local name")
          assertFalse("later" in variants, "The reference gives a name that is defined after it")
        }
      }[Counter.DEFINED_BEFORE_INSTRUCTION_VISITS]
    }
  }

  /** A function with [names] local names, a reference to complete after them, and one name after the reference. */
  private fun configureLocalNames(names: Int): PyFile {
    val code = buildString {
      appendLine("def f():")
      for (i in 0 until names) appendLine("    v$i = $i")
      appendLine("    use = v")
      appendLine("    later = 0")
    }
    return myFixture.configureByText("local_names_$names.py", code) as PyFile
  }

  /** [members] unannotated methods under a generic decorator, and a member completion in the last one. */
  private fun configureDecoratedCompletion(members: Int) {
    val code = buildString {
      appendLine("""
        from typing import Callable

        def deco[**P, R](fn: Callable[P, R]) -> Callable[P, R]: ...

        class Big:
      """.trimIndent())
      for (i in 0 until members) {
        appendLine("""
          @deco
          def m_$i(self, a: int):
              return [a, str(a)]
        """.trimIndent().prependIndent("    "))
      }
      appendLine("""
        def use(self):
            self.m_<caret>
      """.trimIndent().prependIndent("    "))
    }
    myFixture.configureByText("decorated_$members.py", code)
    perf.probe.cold()
  }

  private fun complete() {
    runInEdtAndGet { myFixture.completeBasic() }
  }

  /** [files] project files that use the name `name`, and the parameter `name` of a function in the editor file. */
  private fun configureFindUsages(files: Int): PyNamedParameter {
    for (i in 0 until files) {
      myFixture.addFileToProject("pkg_$files/m$i.py", """
        def f$i(name):
            return name + name

        name = 'x'
        print(name)
      """.trimIndent())
    }
    val file = myFixture.configureByText("main_$files.py", """
      def target(name):
          return name
    """.trimIndent()) as PyFile
    return runReadActionBlocking { PsiTreeUtil.findChildOfType(file.findTopLevelFunction("target"), PyNamedParameter::class.java)!! }
  }

  private fun findUsages(parameter: PyNamedParameter): Int = myFixture.findUsages(parameter).size

  private companion object {
    val MEMBERS = listOf(100, 200, 400)
    val DECORATED_MEMBERS = listOf(20, 40, 80)
    val LOCAL_NAMES = listOf(100, 200, 400)
    val FILES = listOf(10, 20, 40)
  }
}
