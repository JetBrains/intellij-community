package com.intellij.lang.properties.providers

import com.intellij.openapi.application.EDT
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test

@TestApplication
class SimpleLoggerCompletionTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @Test
  fun testCompletion(): Unit = timeoutRunBlocking {
    myFixture.configureByText("simplelogger.properties", """
       org.slf4j.<caret>
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myFixture.testCompletionVariants("simplelogger.properties",
                                       "org.slf4j.simpleLogger.cacheOutputStream",
                                       "org.slf4j.simpleLogger.dateTimeFormat",
                                       "org.slf4j.simpleLogger.defaultLogLevel",
                                       "org.slf4j.simpleLogger.levelInBrackets",
                                       "org.slf4j.simpleLogger.logFile",
                                       "org.slf4j.simpleLogger.showDateTime",
                                       "org.slf4j.simpleLogger.showLogName",
                                       "org.slf4j.simpleLogger.showShortLogName",
                                       "org.slf4j.simpleLogger.showThreadName",
                                       "org.slf4j.simpleLogger.warnLevelString")
    }
  }
}
