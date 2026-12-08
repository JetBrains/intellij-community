// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.debugger.impl.frontend.frame

import com.intellij.openapi.project.Project
import com.intellij.platform.debugger.impl.frontend.storage.FrontendXExecutionStacksStorage
import com.intellij.platform.debugger.impl.frontend.storage.FrontendXStackFramesStorage
import com.intellij.platform.debugger.impl.frontend.storage.getOrCreateExecutionStack
import com.intellij.platform.debugger.impl.frontend.storage.getOrCreateStackFrame
import com.intellij.platform.debugger.impl.frontend.storage.hasExecutionStack
import com.intellij.platform.debugger.impl.rpc.ErrorOccurredEvent
import com.intellij.platform.debugger.impl.rpc.NewExecutionStacksEvent
import com.intellij.platform.debugger.impl.rpc.XDebugSessionApi
import com.intellij.platform.debugger.impl.rpc.XExecutionStackDto
import com.intellij.platform.debugger.impl.rpc.XExecutionStacksEvent
import com.intellij.platform.debugger.impl.rpc.XStackFrameDto
import com.intellij.platform.debugger.impl.rpc.XSuspendContextDto
import com.intellij.platform.util.coroutines.childScope
import com.intellij.xdebugger.frame.XExecutionStack
import com.intellij.xdebugger.frame.XSuspendContext
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

internal class FrontendXSuspendContext(
  private val suspendContextDto: XSuspendContextDto,
  private val project: Project,
  parentScope: CoroutineScope,
) : XSuspendContext() {
  internal val lifetimeScope = parentScope.childScope(
    "${parentScope.coroutineContext[CoroutineName]} (context ${suspendContextDto.id})",
    FrontendXStackFramesStorage() + FrontendXExecutionStacksStorage()
  )
  val id = suspendContextDto.id

  val isStepping: Boolean
    get() = suspendContextDto.isStepping

  internal var activeExecutionStack: FrontendXExecutionStack? = null

  override fun getActiveExecutionStack(): XExecutionStack? {
    return activeExecutionStack
  }

  override fun computeExecutionStacks(container: XExecutionStackContainer) {
    lifetimeScope.launch {
      XDebugSessionApi.getInstance()
        .computeExecutionStacks(id)
        .collectExecutionStackEvents(project, lifetimeScope, container)
    }
  }

  fun getOrCreateStackFrame(frameDto: XStackFrameDto): FrontendXStackFrame {
    return lifetimeScope.getOrCreateStackFrame(frameDto, project)
  }

  fun getOrCreateExecutionStack(stackDto: XExecutionStackDto): FrontendXExecutionStack {
    return lifetimeScope.getOrCreateExecutionStack(stackDto, project)
  }

  fun hasExecutionStack(stack: FrontendXExecutionStack): Boolean {
    return lifetimeScope.hasExecutionStack(stack)
  }

  fun cancel() {
    lifetimeScope.cancel()
  }
}

private suspend fun Flow<XExecutionStacksEvent>.collectExecutionStackEvents(
  project: Project,
  coroutineScope: CoroutineScope,
  container: XSuspendContext.XExecutionStackContainer
) {
  collect { executionStackEvent ->
    when (executionStackEvent) {
      is ErrorOccurredEvent -> {
        container.errorOccurred(executionStackEvent.errorMessage)
      }
      is NewExecutionStacksEvent -> {
        // TODO[IJPL-177087]: here we are binding FrontendXExecutionStack to the suspend context scope,
        //  which is the safest-narrowest scope in our possession.
        //  However, maybe it's possible to set up, for example, a scope that ends when another stack is selected from a combobox.
        //  But it requires further investigation.
        val feStacks = executionStackEvent.stacks.map { coroutineScope.getOrCreateExecutionStack(it, project) }
        container.addExecutionStack(feStacks, executionStackEvent.last)
      }
    }
  }
}