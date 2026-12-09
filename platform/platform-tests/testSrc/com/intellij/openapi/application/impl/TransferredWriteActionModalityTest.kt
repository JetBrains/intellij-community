// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.impl

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.backgroundWriteAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.application.useBackgroundWriteAction
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.awt.Container

@TestApplication
internal class TransferredWriteActionModalityTest {
  @Test
  fun `transferred background action keeps the default modality`(): Unit = timeoutRunBlocking {
    assumeTrue(useBackgroundWriteAction)

    var edtModality: ModalityState? = null
    var backgroundModality: ModalityState? = null
    val modalEntity = Container()

    withContext(Dispatchers.EDT) {
      LaterInvocator.enterModal(modalEntity)
      try {
        runWriteAction {
          edtModality = ModalityState.defaultModalityState()
          InternalThreading.executeOnPooledThreadWithTransferredWriteAction {
            backgroundModality = ModalityState.defaultModalityState()
          }
        }
      }
      finally {
        LaterInvocator.leaveModal(modalEntity)
      }
    }

    assertThat(backgroundModality).isEqualTo(edtModality)
  }

  @Test
  fun `transferred edt action keeps the default modality`(): Unit = timeoutRunBlocking {
    assumeTrue(useBackgroundWriteAction)

    var backgroundModality: ModalityState? = null
    var edtModality: ModalityState? = null
    val modalEntity = Container()

    val modality = withContext(Dispatchers.EDT) {
      LaterInvocator.enterModal(modalEntity)
      ModalityState.current()
    }
    try {
      withContext(Dispatchers.Default + modality.asContextElement()) {
        backgroundWriteAction {
          backgroundModality = ModalityState.defaultModalityState()
          InternalThreading.invokeAndWaitWithTransferredWriteAction {
            edtModality = ModalityState.defaultModalityState()
          }
        }
      }
    }
    finally {
      withContext(Dispatchers.EDT + modality.asContextElement()) {
        LaterInvocator.leaveModal(modalEntity)
      }
    }

    assertThat(backgroundModality).isEqualTo(modality)
    assertThat(edtModality).isEqualTo(backgroundModality)
  }

  @Test
  fun `default modality preserves invoke later order across threads`(): Unit = timeoutRunBlocking {
    assumeTrue(useBackgroundWriteAction)

    val order = ArrayList<String>()
    val modalEntity = Container()

    val modality = withContext(Dispatchers.EDT) {
      LaterInvocator.enterModal(modalEntity)
      ModalityState.current()
    }
    try {
      withContext(Dispatchers.EDT + modality.asContextElement()) {
        runWriteAction {
          InternalThreading.executeOnPooledThreadWithTransferredWriteAction {
            ApplicationManager.getApplication().invokeLater { order.add("background") }
          }
          ApplicationManager.getApplication().invokeLater { order.add("edt") }
        }
      }
      processApplicationQueue()
    }
    finally {
      withContext(Dispatchers.EDT + modality.asContextElement()) {
        LaterInvocator.leaveModal(modalEntity)
      }
    }
    processApplicationQueue()

    assertThat(order).containsExactly("background", "edt")
  }
}