// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.impl

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.backgroundWriteAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.components.service
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.concurrency.TransferredWriteActionService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
internal class TransferredWriteActionServiceTest {

  @Test
  fun `isInTransferredWriteAction reports true only inside transferred write action on EDT`() {
    val service = ApplicationManager.getApplication().service<TransferredWriteActionService>()
    assertFalse(service.isInTransferredWriteAction())

    var inNormalWriteAction = true
    ApplicationManager.getApplication().invokeAndWait {
      runWriteAction {
        inNormalWriteAction = service.isInTransferredWriteAction()
      }
    }
    assertFalse(inNormalWriteAction)

    var inBackgroundWriteAction = true
    var inTransferredWriteAction = false
    var afterTransferredWriteAction = true
    runBlocking(Dispatchers.Default) {
      backgroundWriteAction {
        inBackgroundWriteAction = service.isInTransferredWriteAction()
        service.runOnEdtWithTransferredWriteActionAndWait {
          inTransferredWriteAction = service.isInTransferredWriteAction()
        }
        afterTransferredWriteAction = service.isInTransferredWriteAction()
      }
    }

    assertFalse(inBackgroundWriteAction)
    assertTrue(inTransferredWriteAction)
    assertFalse(afterTransferredWriteAction)
  }
}
