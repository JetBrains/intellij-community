// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diagnostic

import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * A freeze thread dump that ends after its freeze is recorded must not write into the moved or deleted freeze folder.
 */
internal class FreezeFolderWritesTest {
  private val writes = FreezeFolderWrites()

  @Test
  fun `a dump that ends after the folder is closed writes nothing`(): Unit = timeoutRunBlocking {
    writes.close()

    var written = false
    val ran = writes.writeIfOpen { written = true }

    assertThat(ran).isFalse()
    assertThat(written).isFalse()
  }

  @Test
  fun `closing the folder waits for a dump that is being written`(): Unit = timeoutRunBlocking {
    val writeStarted = CompletableDeferred<Unit>()
    val finishWrite = CompletableDeferred<Unit>()
    val events = mutableListOf<String>()
    val writer = launch {
      writes.writeIfOpen {
        writeStarted.complete(Unit)
        finishWrite.await()
        events += "written"
      }
    }
    writeStarted.await()

    val closer = launch(start = CoroutineStart.UNDISPATCHED) {
      writes.close()
      events += "closed"
    }
    yield()
    assertThat(closer.isCompleted).describedAs("close() must wait for the running write").isFalse()

    finishWrite.complete(Unit)
    writer.join()
    closer.join()

    assertThat(events).containsExactly("written", "closed")
    assertThat(writes.writeIfOpen { events += "late" }).isFalse()
  }
}
