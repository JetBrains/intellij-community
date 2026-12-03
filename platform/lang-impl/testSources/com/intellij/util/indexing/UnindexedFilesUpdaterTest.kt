// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing

import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.indexing.UnindexedFilesUpdater.runOnAllThreads
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class UnindexedFilesUpdaterTest {
  @Test
  fun testScanExecutorSupportsRecursiveTasks() {
    val testTask = RecursionTestTask()
    val t = Thread(testTask, "testScanExecutorSupportsRecursiveTasks")

    try {
      t.start()
      t.join(5000)
      assertFalse(t.isAlive, "Tasks are still running, but they should not. Looks like a deadlock.")
      assertTrue(testTask.finishedNormally, "Thread finished with exception")
    }
    finally {
      if (t.isAlive) t.interrupt()
    }
  }

  class RecursionTestTask : Runnable {
    var finishedNormally: Boolean = false

    override fun run() {
      runOnAllThreads {
        runOnAllThreads {
          runOnAllThreads {
            Thread.yield()
          }
        }
      }
      finishedNormally = true
    }
  }
}
