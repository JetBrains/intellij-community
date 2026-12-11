// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.externalSystem.service.execution

import com.intellij.build.BuildEventDispatcher.EventMulticaster
import com.intellij.build.BuildViewSettingsProvider
import com.intellij.build.events.BuildEvent
import com.intellij.build.events.BuildId
import com.intellij.build.events.FinishBuildEvent
import com.intellij.build.events.OutputBuildEvent
import com.intellij.build.events.OutputId
import com.intellij.build.events.StartId
import com.intellij.build.output.BuildOutputInstantReaderImpl.Companion.asLineParser
import com.intellij.build.output.BuildOutputMulticaster
import com.intellij.build.output.BuildOutputParser
import com.intellij.build.output.BuildOutputParserDispatcher
import com.intellij.build.output.BuildOutputParserDispatcherImpl
import com.intellij.build.output.BuildOutputText
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.execution.process.ProcessOutputType
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.NlsSafe
import com.intellij.util.containers.ContainerUtil
import kotlinx.coroutines.runBlocking
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.ApiStatus.OverrideOnly
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import java.util.function.Consumer
import kotlin.concurrent.withLock

@Internal
@OverrideOnly
abstract class AbstractExternalSystemOutputMessageDispatcher(
  protected val buildId: BuildId,
  private val multicaster: EventMulticaster,
  parsers: List<BuildOutputParser>,
  protected val consoleSettings: BuildViewSettingsProvider,
) : ExternalSystemOutputMessageDispatcher {

  /**
   * The close shuts the buses one by one, in the order of the states: each later state keeps the earlier buses closed.
   * The text bus closes first, so the parsers still report the events of the flush.
   * The completion bus closes last, so the handlers run on a list that no longer changes.
   */
  private enum class State { OPEN, TEXT_BUS_CLOSED, EVENT_BUS_CLOSED, COMPLETION_BUS_CLOSED }

  private val state = AtomicReference(State.OPEN)

  private val completionHandlers = ContainerUtil.createConcurrentList<Consumer<in Throwable?>>()

  private val buildEventLock = ReentrantLock()
  private val parserTextLock = ReentrantLock()

  private val parserMulticaster = object : BuildOutputMulticaster {
    override fun notifyBuildEvent(event: BuildEvent) {
      this@AbstractExternalSystemOutputMessageDispatcher.notifyBuildEvent(event)
    }
  }

  private val lineParsers = parsers.map { it.asLineParser(consoleSettings) }

  protected fun createParserDispatcher(parentEventId: StartId): BuildOutputParserDispatcher =
    BuildOutputParserDispatcherImpl(parentEventId, lineParsers, parserMulticaster)

  abstract suspend fun notifyTextAvailableImpl(text: BuildOutputText, outputType: ProcessOutputType)

  final override fun notifyTextAvailable(text: @NlsSafe String, outputType: ProcessOutputType) {
    if (state.get() >= State.TEXT_BUS_CLOSED) {
      LOG.warn("The output of the build $buildId arrived after its output dispatcher started to close, the output is ignored", debugTrace())
      return
    }

    if (consoleSettings.isSingleBuildConsoleView) {
      val outputId = OutputId()

      notifyBuildEvent(OutputBuildEvent.builder(text)
        .withId(outputId)
        .withOutputType(outputType)
        .build())

      notifyTextAvailable(BuildOutputText.createOutputText(outputId, text), outputType)
    }
    else {
      notifyTextAvailable(BuildOutputText.createOutputText(text), outputType)
    }
  }

  private fun notifyTextAvailable(text: BuildOutputText, outputType: ProcessOutputType) {
    if (outputType == ProcessOutputType.SYSTEM) return

    parserTextLock.withLock {
      @Suppress("RAW_RUN_BLOCKING") runBlocking {
        notifyTextAvailableImpl(text, outputType)
      }
    }
  }

  final override fun notifyBuildEvent(event: BuildEvent) {
    if (state.get() >= State.EVENT_BUS_CLOSED) {
      LOG.warn("An event of the build $buildId arrived after its output dispatcher closed, the event is ignored", debugTrace())
      return
    }

    buildEventLock.withLock {
      notifyBuildEventImpl(event)
    }
  }

  protected open fun notifyBuildEventImpl(event: BuildEvent) {
    when (event) {
      is FinishBuildEvent -> invokeOnCompletion {
        multicaster.notifyBuildEvent(event)
      }
      else -> multicaster.notifyBuildEvent(event)
    }
  }

  override fun invokeOnCompletion(handler: Consumer<in Throwable?>) {
    if (state.get() >= State.COMPLETION_BUS_CLOSED) {
      LOG.warn("Attempt to add completion handler for closed output dispatcher, the handler will be ignored", debugTrace())
      return
    }

    completionHandlers.add(handler)
  }

  abstract fun doClose()

  final override fun close() {
    if (!state.compareAndSet(State.OPEN, State.TEXT_BUS_CLOSED)) {
      LOG.warn("Attempt to close the output dispatcher of the build $buildId again, the call is ignored", debugTrace())
      return
    }

    val exception = runCatching { doClose() }.exceptionOrNull()

    state.set(State.EVENT_BUS_CLOSED)
    state.set(State.COMPLETION_BUS_CLOSED)

    for (handler in completionHandlers) {
      try {
        handler.accept(exception)
      }
      catch (exception: Exception) {
        //TODO: Closeable.close() should not (re)throw cancellation exceptions, 'cos it may interact badly with
        //      try-with-resource pattern: see IJPL-248654 for details
        rethrowControlFlowException(exception)
        LOG.warn(exception)
      }
    }
  }

  companion object {
    private val LOG = logger<AbstractExternalSystemOutputMessageDispatcher>()

    private fun debugTrace(): Throwable? = if (LOG.isDebugEnabled) Throwable() else null
  }
}