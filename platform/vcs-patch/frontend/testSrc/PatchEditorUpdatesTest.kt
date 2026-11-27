// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.frontend

import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.Collections
import java.util.EnumSet
import java.util.concurrent.atomic.AtomicInteger

@TestApplication
class PatchEditorUpdatesTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)
  private val cs = CoroutineScope(SupervisorJob())

  @AfterEach
  fun cancelUpdates() {
    cs.cancel()
  }

  @Test
  fun testUpdatesContinueAfterException(): Unit = updatesContinueAfter(IllegalStateException("first update fails"))

  @Test
  fun testUpdatesContinueAfterCancellationExceptionOfTheBody(): Unit =
    updatesContinueAfter(CancellationException("first update throws a cancellation exception"))

  private fun updatesContinueAfter(failure: Throwable): Unit = timeoutRunBlocking {
    myFixture.configureByText("a.patch", "diff --git a/a.txt b/a.txt\n")
    val errors = Collections.synchronizedList(ArrayList<Throwable?>())
    val firstError = CompletableDeferred<Unit>()
    LoggedErrorProcessor.executeWith(object : LoggedErrorProcessor() {
      override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
        errors += t
        firstError.complete(Unit)
        return EnumSet.noneOf(Action::class.java)
      }
    }).use {
      val calls = AtomicInteger()
      val applied = Collections.synchronizedList(ArrayList<Int>())
      val updates = PatchEditorUpdates(myFixture.project, myFixture.editor.document, cs, snapshot = {}, compute = {
        val call = calls.incrementAndGet()
        if (call == 1) throw failure
        call
      }, apply = { applied += it })
      updates.request()
      firstError.await()
      updates.request()
      updates.awaitUpdates()
      assertEquals(listOf(2), applied)
      assertEquals(1, errors.size)
    }
  }
}
