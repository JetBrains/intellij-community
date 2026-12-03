// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs

import com.intellij.openapi.vcs.ChangeListsTestFixture.Companion.DEFAULT
import com.intellij.openapi.vcs.LineStatusTrackerTestUtil.parseInput
import com.intellij.openapi.vcs.ex.ExclusionState.ALL_EXCLUDED
import com.intellij.openapi.vcs.ex.ExclusionState.ALL_INCLUDED
import com.intellij.openapi.vcs.ex.ExclusionState.NO_CHANGES
import com.intellij.openapi.vcs.ex.ExclusionState.PARTIALLY
import com.intellij.openapi.vcs.ex.PartialLocalLineStatusTracker
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

@TestApplication
class PartiallyExcludedChangesTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val fixture by partiallyExcludedChangesFixture(projectFixture)

  private val FILE_1 = "file1.txt"
  private val FILE_2 = "file2.txt"

  // Regression guard for IJPL-249904: getIncludedSet() is queried once per rendered changes-tree node, so it must
  // return a cached snapshot between reads (not rebuild the whole set each time) and only recompute after the
  // inclusion actually changes. Without caching, rendering a large change set - especially under screen-reader
  // accessibility traversal - rebuilds an N-element set per node and freezes the UI.
  @Test
  fun `test included set is cached between reads and invalidated on change`(): Unit = fixture.runTest {
    setHolderPaths("file1", "file2", "file3")
    include("file1", "file2")

    val first = getIncludedSet()
    assertSame(first, getIncludedSet(), "repeated getIncludedSet() reads must reuse the cached snapshot")

    exclude("file1")
    val afterMutation = getIncludedSet()
    assertNotSame(first, afterMutation, "cache must be invalidated after the inclusion changes")
    assertThat(afterMutation.map { it.name }).containsExactlyInAnyOrderElementsOf(listOf("file2"))
    assertSame(afterMutation, getIncludedSet(), "cache must be reused again after being rebuilt")
  }

  @Test
  fun `test operations without trackers`(): Unit = fixture.runTest {
    setHolderPaths("file1", "file2", "file3", "file4", "file5")
    assertIncluded()

    toggle("file1")
    assertIncluded("file1")

    toggle("file1", "file3")
    assertIncluded("file1", "file3")

    toggle("file1", "file3", "file5")
    assertIncluded("file1", "file3", "file5")

    toggle("file1", "file5")
    assertIncluded("file3")

    toggle("file3")
    assertIncluded()

    include("file3")
    assertIncluded("file3")

    include("file3", "file5")
    assertIncluded("file3", "file5")

    exclude("file5")
    assertIncluded("file3")

    "file3".assertExcludedState(ALL_INCLUDED)
    "file4".assertExcludedState(ALL_EXCLUDED)
  }

  @Test
  fun `test operations with fully tracked file`(): Unit = fixture.runTest {
    setHolderPaths(FILE_1, "file1", "file2", "file3")
    assertIncluded()

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    refreshCLM()

    file.withOpenedEditor {
      val tracker = file.tracker as PartialLocalLineStatusTracker
      lstm.waitUntilBaseContentsLoaded()
      waitExclusionStateUpdate()
      assertIncluded()

      toggle(FILE_1, "file1")
      assertIncluded(FILE_1, "file1")
      FILE_1.assertExcludedState(ALL_INCLUDED)

      exclude(FILE_1)
      assertIncluded("file1")
      FILE_1.assertExcludedState(ALL_EXCLUDED)

      include(FILE_1, "file2")
      assertIncluded(FILE_1, "file1", "file2")

      tracker.setExcludedFromCommit(true)
      assertIncluded(FILE_1, "file1", "file2")
      waitExclusionStateUpdate()
      assertIncluded("file1", "file2")

      tracker.setExcludedFromCommit(false)
      assertIncluded("file1", "file2")
      waitExclusionStateUpdate()
      assertIncluded(FILE_1, "file1", "file2")
    }
  }

  @Test
  fun `test operations with partially tracked file`(): Unit = fixture.runTest {
    setHolderPaths(FILE_1, "file1", "file2", "file3")
    assertIncluded()

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b1_c_d1_e")
    refreshCLM()

    file.withOpenedEditor {
      val tracker = file.tracker as PartialLocalLineStatusTracker
      lstm.waitUntilBaseContentsLoaded()
      waitExclusionStateUpdate()
      assertIncluded()

      tracker.exclude(0, false)
      assertIncluded(FILE_1)
      FILE_1.assertExcludedState(PARTIALLY)

      toggle("file1")
      assertIncluded(FILE_1, "file1")

      toggle(FILE_1)
      assertIncluded(FILE_1, "file1")
      FILE_1.assertExcludedState(ALL_INCLUDED)

      tracker.exclude(0, true)
      assertIncluded(FILE_1, "file1")
      FILE_1.assertExcludedState(PARTIALLY)

      toggle(FILE_1, "file1")
      assertIncluded(FILE_1, "file1")
      FILE_1.assertExcludedState(ALL_INCLUDED)

      tracker.exclude(0, true)
      assertIncluded(FILE_1, "file1")
      FILE_1.assertExcludedState(PARTIALLY)

      toggle(FILE_1, "file3")
      assertIncluded(FILE_1, "file1", "file3")
      FILE_1.assertExcludedState(ALL_INCLUDED)
    }
  }

  @Test
  fun `test operations with unchanged tracked file`(): Unit = fixture.runTest {
    setHolderPaths(FILE_1, "file1", "file2", "file3")
    assertIncluded()

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d_e")
    refreshCLM()

    file.withOpenedEditor {
      val tracker = file.tracker as PartialLocalLineStatusTracker
      lstm.waitUntilBaseContentsLoaded()
      waitExclusionStateUpdate()
      assertIncluded()
      FILE_1.assertExcludedState(ALL_EXCLUDED, NO_CHANGES)

      toggle("file1")
      assertIncluded("file1")

      toggle(FILE_1)
      assertIncluded(FILE_1, "file1")
      FILE_1.assertExcludedState(ALL_INCLUDED, NO_CHANGES)

      toggle(FILE_1, "file1")
      assertIncluded()
      FILE_1.assertExcludedState(ALL_EXCLUDED, NO_CHANGES)

      toggle(FILE_1, "file1")
      assertIncluded(FILE_1, "file1")
      FILE_1.assertExcludedState(ALL_INCLUDED, NO_CHANGES)

      tracker.setExcludedFromCommit(true)
      waitExclusionStateUpdate()
      FILE_1.assertExcludedState(ALL_INCLUDED, NO_CHANGES)
    }
  }

  @Test
  fun `test state transition with trackers`(): Unit = fixture.runTest {
    setHolderPaths(FILE_1, FILE_2, "file1", "file2", "file3")
    assertIncluded()

    val file1 = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a1_b_c_d_e1")
    val file2 = addLocalFile(name = FILE_2, content = "a_b_c_d_e", baseContent = "a2_b_c_d_e2")
    refreshCLM()

    include(FILE_1, "file1")
    assertIncluded(FILE_1, "file1")

    file1.withOpenedEditor {
      file2.withOpenedEditor {
        assertIncluded(FILE_1, "file1")

        lstm.waitUntilBaseContentsLoaded()
        waitExclusionStateUpdate()

        assertIncluded(FILE_1, "file1")
        FILE_1.assertExcludedState(ALL_INCLUDED)
        FILE_2.assertExcludedState(ALL_EXCLUDED)
      }
    }

    assertIncluded(FILE_1, "file1")

    releaseUnneededTrackers()
    waitExclusionStateUpdate()

    assertIncluded(FILE_1, "file1")
    assertNull(file1.tracker)
    assertNull(file2.tracker)
  }

  @Test
  fun `test state transition with empty trackers`(): Unit = fixture.runTest {
    setHolderPaths(FILE_1, FILE_2, "file1", "file2", "file3")
    assertIncluded()

    val file1 = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a_b_c_d_e")
    val file2 = addLocalFile(name = FILE_2, content = "a_b_c_d_e", baseContent = "a_b_c_d_e")
    refreshCLM()

    include(FILE_1, "file1")
    assertIncluded(FILE_1, "file1")

    file1.withOpenedEditor {
      file2.withOpenedEditor {
        assertIncluded(FILE_1, "file1")

        lstm.waitUntilBaseContentsLoaded()
        waitExclusionStateUpdate()

        assertIncluded(FILE_1, "file1")
        FILE_1.assertExcludedState(ALL_INCLUDED, NO_CHANGES)
        FILE_2.assertExcludedState(ALL_EXCLUDED, NO_CHANGES)
      }
    }

    assertIncluded(FILE_1, "file1")

    releaseUnneededTrackers()
    waitExclusionStateUpdate()

    assertIncluded(FILE_1, "file1")
    assertNull(file1.tracker)
    assertNull(file2.tracker)
  }

  @Test
  fun `test state transition with trackers - partially excluded changes`(): Unit = fixture.runTest {
    setHolderPaths(FILE_1, FILE_2, "file1", "file2", "file3")
    assertIncluded()

    val file1 = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a1_b_c_d_e1")
    val file2 = addLocalFile(name = FILE_2, content = "a_b_c_d_e", baseContent = "a2_b_c_d_e2")
    refreshCLM()

    include(FILE_1, "file1")
    assertIncluded(FILE_1, "file1")

    file1.withOpenedEditor {
      file2.withOpenedEditor {
        val tracker1 = file1.tracker as PartialLocalLineStatusTracker
        val tracker2 = file2.tracker as PartialLocalLineStatusTracker

        assertIncluded(FILE_1, "file1")

        lstm.waitUntilBaseContentsLoaded()
        waitExclusionStateUpdate()

        assertIncluded(FILE_1, "file1")
        FILE_1.assertExcludedState(ALL_INCLUDED)
        FILE_2.assertExcludedState(ALL_EXCLUDED)

        tracker1.exclude(0, true)
        tracker2.exclude(0, false)

        assertIncluded(FILE_1, FILE_2, "file1")
        FILE_1.assertExcludedState(PARTIALLY)
        FILE_2.assertExcludedState(PARTIALLY)

        tracker1.exclude(0, false)
        assertIncluded(FILE_1, FILE_2, "file1")
        FILE_1.assertExcludedState(ALL_INCLUDED)
        FILE_2.assertExcludedState(PARTIALLY)
      }
    }
    assertIncluded(FILE_1, FILE_2, "file1")

    releaseUnneededTrackers()
    waitExclusionStateUpdate()

    assertNull(file1.tracker)
    assertNotNull(file2.tracker)
    assertIncluded(FILE_1, FILE_2, "file1")
    FILE_1.assertExcludedState(ALL_INCLUDED)
    FILE_2.assertExcludedState(PARTIALLY)

    lstm.resetExcludedFromCommitMarkers()

    assertNull(file1.tracker)
    assertNull(file2.tracker)
    assertIncluded(FILE_1, FILE_2, "file1")
    FILE_1.assertExcludedState(ALL_INCLUDED)
    FILE_2.assertExcludedState(ALL_INCLUDED)
  }

  @Test
  fun `test state transition with trackers - changelists`(): Unit = fixture.runTest {
    createChangelist("Test")

    setHolderPaths(FILE_1, FILE_2, "file1", "file2", "file3")
    assertIncluded()

    val file1 = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a1_b_c1_d_e1")
    val file2 = addLocalFile(name = FILE_2, content = "a_b_c_d_e", baseContent = "a2_b_c2_d_e2")
    refreshCLM()

    include(FILE_1, "file1")
    assertIncluded(FILE_1, "file1")

    file1.withOpenedEditor {
      file2.withOpenedEditor {
        val tracker1 = file1.tracker as PartialLocalLineStatusTracker
        val tracker2 = file2.tracker as PartialLocalLineStatusTracker
        lstm.waitUntilBaseContentsLoaded()

        tracker1.moveTo(2, "Test")
        tracker2.moveTo(2, "Test")
        waitExclusionStateUpdate()

        assertIncluded(FILE_1, "file1")
        FILE_1.assertExcludedState(ALL_INCLUDED)
        FILE_2.assertExcludedState(ALL_EXCLUDED)

        tracker1.exclude(2, true)
        tracker2.exclude(2, false)

        assertIncluded(FILE_1, "file1")
        FILE_1.assertExcludedState(ALL_INCLUDED)
        FILE_2.assertExcludedState(ALL_EXCLUDED)

        tracker1.moveTo(2, DEFAULT)
        tracker2.moveTo(2, DEFAULT)
        waitExclusionStateUpdate()

        assertIncluded(FILE_1, FILE_2, "file1")
        FILE_1.assertExcludedState(PARTIALLY)
        FILE_2.assertExcludedState(PARTIALLY)

        tracker1.moveTo(2, "Test")
        tracker2.moveTo(2, "Test")
        waitExclusionStateUpdate()

        assertIncluded(FILE_1, "file1")
        FILE_1.assertExcludedState(ALL_INCLUDED)
        FILE_2.assertExcludedState(ALL_EXCLUDED)
      }
    }
    assertIncluded(FILE_1, "file1")
  }

  @Test
  fun `test state transition with trackers - initialisation`(): Unit = fixture.runTest {
    setHolderPaths(FILE_1, FILE_2, "file1", "file2", "file3")
    assertIncluded()

    val file1 = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a1_b_c1_d_e1")
    val file2 = addLocalFile(name = FILE_2, content = "a_b_c_d_e", baseContent = "a2_b_c2_d_e2")
    refreshCLM()

    file1.withOpenedEditor {
      file2.withOpenedEditor {
        val tracker1 = file1.tracker as PartialLocalLineStatusTracker
        val tracker2 = file2.tracker as PartialLocalLineStatusTracker

        include(FILE_1)
        assertIncluded(FILE_1)
        FILE_1.assertExcludedState(ALL_INCLUDED, NO_CHANGES)
        FILE_2.assertExcludedState(ALL_EXCLUDED, NO_CHANGES)
        assertNull(tracker1.getRanges())
        assertNull(tracker2.getRanges())

        lstm.waitUntilBaseContentsLoaded()
        waitExclusionStateUpdate()

        assertIncluded(FILE_1)
        FILE_1.assertExcludedState(ALL_INCLUDED)
        FILE_2.assertExcludedState(ALL_EXCLUDED)
      }
    }
  }

  @Test
  fun `test state tracking on file modifications`(): Unit = fixture.runTest {
    setHolderPaths(FILE_1)
    include(FILE_1)
    assertIncluded(FILE_1)

    val file = addLocalFile(name = FILE_1, content = "a_b_c_d_e", baseContent = "a1_b_c1_d_e1")
    refreshCLM()

    file.withOpenedEditor {
      val tracker = file.tracker as PartialLocalLineStatusTracker
      lstm.waitUntilBaseContentsLoaded()

      tracker.exclude(0, true)
      tracker.exclude(2, true)

      tracker.assertExcluded(0, true)
      tracker.assertExcluded(1, false)
      tracker.assertExcluded(2, true)

      runCommand { file.document.replaceString(0, 1, "a2") }

      tracker.assertExcluded(0, true)
      tracker.assertExcluded(1, false)
      tracker.assertExcluded(2, true)

      runCommand { file.document.replaceString(4, 5, "2") }
      assertEquals(tracker.getRanges()!!.size, 2)
      tracker.assertExcluded(0, false)
      tracker.assertExcluded(1, true)

      runCommand { file.document.replaceString(4, 5, parseInput("2_i_i_i_i")) }
      assertEquals(tracker.getRanges()!!.size, 2)
      tracker.assertExcluded(0, false)
      tracker.assertExcluded(1, true)
    }
  }

  @Test
  fun `test state tracking on file modifications separated with whitespaces`(): Unit = fixture.runTest {
    setHolderPaths(FILE_1)
    include(FILE_1)
    assertIncluded(FILE_1)

    val file = addLocalFile(name = FILE_1, content = "a_ _c_ _e", baseContent = "a1_ _c1_ _e1")
    refreshCLM()

    file.withOpenedEditor {
      val tracker = file.tracker as PartialLocalLineStatusTracker
      lstm.waitUntilBaseContentsLoaded()

      tracker.exclude(0, true)
      tracker.exclude(2, true)

      tracker.assertExcluded(0, true)
      tracker.assertExcluded(1, false)
      tracker.assertExcluded(2, true)

      runCommand { file.document.replaceString(0, 1, "a2") }

      tracker.assertExcluded(0, true)
      tracker.assertExcluded(1, false)
      tracker.assertExcluded(2, true)

      runCommand { file.document.replaceString(4, 5, "2") }
      assertEquals(tracker.getRanges()!!.size, 2)
      tracker.assertExcluded(0, false)
      tracker.assertExcluded(1, true)

      runCommand { file.document.replaceString(4, 5, parseInput("2_i_i_i_i")) }
      assertEquals(tracker.getRanges()!!.size, 2)
      tracker.assertExcluded(0, false)
      tracker.assertExcluded(1, true)
    }
  }
}