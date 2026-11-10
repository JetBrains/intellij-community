// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.debugger.impl.frontend

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.platform.debugger.impl.rpc.XBreakpointDto
import com.intellij.platform.debugger.impl.rpc.XBreakpointDtoState
import com.intellij.platform.debugger.impl.rpc.XBreakpointId
import com.intellij.platform.debugger.impl.rpc.XBreakpointTypeId
import com.intellij.platform.debugger.impl.shared.BreakpointRequestCounter
import com.intellij.platform.debugger.impl.shared.proxy.XBreakpointTypeProxy
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.xdebugger.breakpoints.SuspendPolicy
import fleet.rpc.core.toRpc
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

@TestApplication
class FrontendBreakpointDependencySupportTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  @TestDisposable
  private lateinit var disposable: Disposable

  @Test
  fun `updates dependency support without reporting a breakpoint edit`(): Unit = timeoutRunBlocking {
    val reason = "Dependencies are not supported" //NON-NLS
    val initialState = breakpointState(reason)
    val states = Channel<XBreakpointDtoState>(Channel.UNLIMITED)
    val dto = XBreakpointDto(
      id = XBreakpointId(1),
      initialState = initialState,
      initialCustomPresentation = null,
      initialCurrentSessionCustomPresentation = null,
      state = states.receiveAsFlow().toRpc(),
      editorsProviderDto = null,
      typeId = XBreakpointTypeId("test"),
    )
    val type = Proxy.newProxyInstance(
      XBreakpointTypeProxy::class.java.classLoader, arrayOf(XBreakpointTypeProxy::class.java),
    ) { _, method, _ -> error("Unexpected breakpoint type call: ${method.name}") } as XBreakpointTypeProxy
    val proxy = FrontendXBreakpointProxy(projectFixture.get(), this, dto, type, BreakpointRequestCounter())
    val updates = Channel<Boolean>(Channel.UNLIMITED)
    val reasons = Channel<String?>(Channel.UNLIMITED)
    try {
      proxy.installListener { updates.trySend(it) }
      proxy.subscribeOnDependencyUnsupportedReasonChanges(disposable) {
        assertTrue(ApplicationManager.getApplication().isDispatchThread)
        reasons.trySend(proxy.getDependencyUnsupportedReason())
      }
      assertEquals(reason, reasons.receive())
      assertEquals(reason, proxy.getDependencyUnsupportedReason())
      states.send(initialState.copy(dependencyUnsupportedReason = null))
      assertFalse(updates.receive())
      assertNull(reasons.receive())
      assertNull(proxy.getDependencyUnsupportedReason())

      states.send(initialState)
      assertFalse(updates.receive())
      assertEquals(reason, reasons.receive())

      states.send(initialState.copy(enabled = false))
      assertTrue(updates.receive())
    }
    finally {
      proxy.dispose()
    }
  }

  private fun breakpointState(reason: String?) = XBreakpointDtoState(
    displayText = "watchpoint",
    sourcePosition = null,
    isDefault = false,
    logMessage = false,
    logStack = false,
    isLogExpressionEnabled = false,
    logExpression = null,
    isConditionEnabled = false,
    conditionExpression = null,
    enabled = true,
    isTemporary = false,
    suspendPolicy = SuspendPolicy.ALL,
    userDescription = null,
    group = null,
    shortText = "watchpoint",
    generalDescription = "watchpoint",
    tooltipDescription = "watchpoint",
    timestamp = 0,
    lineBreakpointInfo = null,
    dataBreakpointInfo = null,
    requestId = 0,
    hasCustomCondition = false,
    dependencyUnsupportedReason = reason,
  )
}
