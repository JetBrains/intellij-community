package com.intellij.grazie.ide.language

import ai.grazie.nlp.langs.Language
import com.intellij.grazie.text.CheckerRunner
import com.intellij.grazie.text.Rule
import com.intellij.grazie.text.TextChecker
import com.intellij.grazie.text.TextContent
import com.intellij.grazie.text.TextExtractor
import com.intellij.grazie.text.TextProblem
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.util.ProgressIndicatorBase
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.TextRange
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.TimeoutUtil
import com.intellij.util.application
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@TestApplication
class CheckerRunnerTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @Test
  fun `test sync cancellability`() {
    val indicator = ProgressIndicatorBase()
    val checker = object: TextChecker() {
      override fun check(extracted: TextContent): MutableCollection<out TextProblem> {
        indicator.cancel()

        repeat(10) {
          ProgressManager.checkCanceled()
          TimeoutUtil.sleep(10)
        }

        fail("We should be already canceled")
        return ArrayList()
      }

      override fun getRules(locale: Locale) = throw UnsupportedOperationException()
    }
    maskChecker(checker)
    ProgressManager.getInstance().runProcess(
      {
        assertThrows(ProcessCanceledException::class.java) {
          val content = someContent()
          runReadAction { CheckerRunner(content).run() }
        }
      }, indicator)
  }


  @Test
  fun `test cancellability in problem processing`() {
    // Create a single line huge text without spaces, so we can really make those regexes work
    val text = makeHugeSingleLineText()
    val indicator = ProgressIndicatorBase()
    val latch = CountDownLatch(1)
    val checker = object: TextChecker() {
      override fun getRules(locale: Locale): MutableCollection<out Rule> {
        throw UnsupportedOperationException()
      }

      override fun check(extracted: TextContent): MutableCollection<out TextProblem> {
        if (extracted.isBlank()) {
          return mutableListOf()
        }
        val problem = createFakeProblem(extracted, TextRange(0, extracted.length))
        latch.countDown()
        return mutableListOf(problem)
      }
    }
    maskChecker(checker)
    val collectedProblems = ArrayList<TextProblem>()
    val result = application.executeOnPooledThread(Callable {
      ProgressManager.getInstance().runProcess(Computable {
        runReadAction {
          collectedProblems.addAll(CheckerRunner(text).run())
        }
      }, indicator)
    })
    latch.await(5, TimeUnit.SECONDS)
    TimeoutUtil.sleep(50)
    indicator.cancel()
    result.get()
    // There should be no problems collected, since the processing should've been canceled
    assertTrue(collectedProblems.isEmpty())
  }

  private fun createFakeProblem(text: TextContent, range: TextRange): TextProblem {
    val rule = object : Rule("fake.global.id", Language.UNKNOWN, "Fake rule", "Fake category") {
      override fun getDescription(): String {
        return "Fake rule description"
      }
    }
    return object: TextProblem(rule, text, range) {
      override fun getShortMessage(): String {
        return "Fake problem short message"
      }

      override fun getDescriptionTemplate(isOnTheFly: Boolean): String {
        return "Fake problem description template"
      }
    }
  }

  private fun makeHugeSingleLineText(): TextContent {
    val content = buildString {
      repeat(100000) {
        append("This is some text")
      }
      append(".\n")
    }
    val file = myFixture.configureByText("huge-file.txt", content)
    return runReadAction { TextExtractor.findTextAt(file, 0, TextContent.TextDomain.ALL)!! }
  }

  private fun someContent(): TextContent {
    val file = myFixture.configureByText("a.txt", "This is some context")
    return runReadAction { TextExtractor.findTextAt(file, 0, TextContent.TextDomain.ALL)!! }
  }

  private fun maskChecker(checker: TextChecker) {
    ExtensionTestUtil.maskExtensions(
      ExtensionPointName("com.intellij.grazie.textChecker"),
      listOf(checker),
      myFixture.testRootDisposable
    )
  }
}