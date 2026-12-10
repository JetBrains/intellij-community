// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.debugger

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.concurrency.AppExecutorUtil
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test

@Disabled("Manually run only")
@TestApplication
class ReadWriteLockStatusManualTest {
  @Test
  fun testReadLock() {
    AppExecutorUtil.getAppExecutorService().submit {
      runReadAction {
        val x = 1
      }

      ReadAction.run<RuntimeException> {
        val x = 1
      }

      ReadAction.nonBlocking {
        val x = 1
      }.executeSynchronously()

      runReadAction {
        val x = 1
        runReadAction {
          val y = 1
        }
      }
    }.get()
  }

  @Test
  fun testCoroutinesReadAction() {
    runBlocking {
      readAction {
        val x = 1
      }
    }
  }

  @Test
  fun testWriteLock() {
    runInEdtAndWait {
      WriteAction.run<RuntimeException> {
        val x = 1
      }
      runWriteAction {
        val x = 1
      }
    }
  }

  @Test
  fun testCoroutinesWriteAction() {
    AppExecutorUtil.getAppExecutorService().submit {
      runBlocking {
        edtWriteAction {
          val x = 1
        }
      }
    }
  }
}
