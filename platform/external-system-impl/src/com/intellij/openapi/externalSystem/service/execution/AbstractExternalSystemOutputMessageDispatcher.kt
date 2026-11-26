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
import java.util.function.Consumer

@Internal
@OverrideOnly
abstract class AbstractExternalSystemOutputMessageDispatcher(
  protected val buildId: BuildId,
  private val multicaster: EventMulticaster,
  parsers: List<BuildOutputParser>,
  protected val consoleSettings: BuildViewSettingsProvider,
) : ExternalSystemOutputMessageDispatcher {

  @Volatile
  private var isClosed: Boolean = false

  private val onCompletionHandlers = ContainerUtil.createConcurrentList<Consumer<in Throwable?>>()

  private val parserMulticaster = object : BuildOutputMulticaster {
    override fun notifyBuildEvent(event: BuildEvent) {
      this@AbstractExternalSystemOutputMessageDispatcher.notifyBuildEvent(event)
    }
  }

  private val lineParsers = parsers.map { it.asLineParser(consoleSettings) }

  protected fun createParserDispatcher(parentEventId: StartId): BuildOutputParserDispatcher =
    BuildOutputParserDispatcherImpl(parentEventId, lineParsers, parserMulticaster)

  abstract suspend fun notifyParserTextAvailable(text: BuildOutputText, outputType: ProcessOutputType)

  override fun notifyTextAvailable(text: @NlsSafe String, outputType: ProcessOutputType) {
    if (consoleSettings.isSingleBuildConsoleView) {
      val outputId = OutputId()

      notifyBuildEvent(OutputBuildEvent.builder(text)
        .withId(outputId)
        .withOutputType(outputType)
        .build())

      notifyParserTextAvailableImpl(BuildOutputText.createOutputText(outputId, text), outputType)
    }
    else {
      notifyParserTextAvailableImpl(BuildOutputText.createOutputText(text), outputType)
    }
  }

  private fun notifyParserTextAvailableImpl(text: BuildOutputText, outputType: ProcessOutputType) {
    if (outputType == ProcessOutputType.SYSTEM) return
    @Suppress("RAW_RUN_BLOCKING") runBlocking {
      notifyParserTextAvailable(text, outputType)
    }
  }

  override fun notifyBuildEvent(event: BuildEvent) {
    when (event) {
      is FinishBuildEvent -> invokeOnCompletion {
        multicaster.notifyBuildEvent(event)
      }
      else -> multicaster.notifyBuildEvent(event)
    }
  }

  override fun invokeOnCompletion(handler: Consumer<in Throwable?>) {
    if (isClosed) {
      LOG.warn("Attempt to add completion handler for closed output dispatcher, the handler will be ignored",
               if (LOG.isDebugEnabled) Throwable() else null)
    }
    else {
      onCompletionHandlers.add(handler)
    }
  }

  abstract fun doClose()

  final override fun close() {
    val exception = runCatching { doClose() }.exceptionOrNull()

    isClosed = true

    for (handler in onCompletionHandlers) {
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
  }
}