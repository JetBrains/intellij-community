// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.file.impl

import com.intellij.codeInsight.multiverse.anyContext
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.ref.GCWatcher
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Tests the cancellation checks of [FileProviderMap]. They need an application, else `ProgressManager.checkCanceled()` does nothing. */
@TestApplication
internal class FileProviderMapCancellationTest {

  @Test
  fun `cacheOrGet for any context checks cancellation when it retries after a collected default provider`() {
    val provider2 = MockFileViewProvider("provider2")

    // provider1 is not referenced from anywhere else, so it should be collected
    fun initMap(): Pair<FileProviderMap, GCWatcher> {
      val provider1 = MockFileViewProvider("provider1")

      val map = FileProviderMap()
      map.cacheOrGet(MockContext("context1"), provider1)
      map.cacheOrGet(MockContext("context2"), provider2)

      // the first added entry owns the default value
      assertSame(provider1, map[MockContext("context1")])

      return map to GCWatcher.tracking(provider1)
    }

    val (map, provider1Tracker) = initMap()
    provider1Tracker.ensureCollected()

    // the collected default provider makes cacheOrGet retry, and a retry must let a pending write action cancel the read action
    val indicator = EmptyProgressIndicator().apply { cancel() }
    assertThrows<ProcessCanceledException> {
      ProgressManager.getInstance().executeProcessUnderProgress({ map.cacheOrGet(anyContext(), MockFileViewProvider("provider3")) }, indicator)
    }
  }
}
