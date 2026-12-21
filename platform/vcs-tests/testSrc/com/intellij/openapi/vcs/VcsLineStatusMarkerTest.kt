// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs

import com.intellij.codeInsight.actions.VcsFacade
import com.intellij.openapi.vcs.changes.SimpleContentRevision
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
internal class VcsLineStatusMarkerTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val fixture by lineStatusTrackerFixture(projectFixture)

  @Test
  fun `test a missing tracker does not cause a revision load`(): Unit = fixture.runTest {
    val file = addLocalFile("file.txt", content = "changed")
    val path = file.name.toFilePath
    val revision = object : SimpleContentRevision("original", path, "1") {
      override fun getContent(): String = error("Unexpected base revision load")
    }
    changeProvider.changes[path] = revision
    refreshCLM()
    val document = file.document
    file.assertNullTracker()
    assertSame(revision, file.change?.beforeRevision)

    assertFalse(VcsFacade.getInstance().hasLineStatusMarker(project, document, 0))
  }

  @Test
  fun `test inserted and modified lines have markers only when the tracker is ready`(): Unit = fixture.runTest {
    test("A_B_C_X_E", "A_C_D_E") {
      val facade = VcsFacade.getInstance()
      assertTrue(facade.hasLineStatusMarker(project, document, 1))
      assertFalse(facade.hasLineStatusMarker(project, document, 2))
      assertTrue(facade.hasLineStatusMarker(project, document, 3))
      tracker.doFrozen {
        assertFalse(facade.hasLineStatusMarker(project, document, 3))
      }
    }
  }

  @Test
  fun `test a deletion marks both adjacent lines`(): Unit = fixture.runTest {
    test("A_B_D_E", "A_B_C_D_E") {
      val facade = VcsFacade.getInstance()
      assertFalse(facade.hasLineStatusMarker(project, document, 0))
      assertTrue(facade.hasLineStatusMarker(project, document, 1))
      assertTrue(facade.hasLineStatusMarker(project, document, 2))
      assertFalse(facade.hasLineStatusMarker(project, document, 3))
    }
  }
}
