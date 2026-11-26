// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.externalSystem.service.execution

import com.intellij.build.BuildEventDispatcher
import com.intellij.build.BuildEventDispatcher.EventMulticaster
import com.intellij.build.BuildProgressListener
import com.intellij.build.BuildViewSettingsProvider
import com.intellij.build.events.BuildEvent
import com.intellij.build.output.BuildOutputParser
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessOutputType
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemOutputDispatcherFactory.Companion.EP_NAME
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.util.SmartList
import org.jetbrains.annotations.ApiStatus
import java.util.function.Consumer

@ApiStatus.Internal
class ExternalSystemEventDispatcher(
  private val taskId: ExternalSystemTaskId,
  progressListener: BuildProgressListener?,
  private val consoleSettings: BuildViewSettingsProvider,
) : BuildEventDispatcher {

  private val disposable = Disposer.newDisposable("ExternalSystemEventDispatcher")

  private lateinit var outputMessageDispatcher: ExternalSystemOutputMessageDispatcher

  init {
    val buildOutputParsers = SmartList<BuildOutputParser>()
    if (progressListener != null) {
      ExternalSystemOutputParserProvider.EP_NAME.extensions.forEach {
        if (taskId.projectSystemId == it.externalSystemId) {
          buildOutputParsers.addAll(it.getBuildOutputParsers(taskId))
        }
      }

      var foundFactory: ExternalSystemOutputDispatcherFactory? = null
      EP_NAME.extensions.forEach {
        if (taskId.projectSystemId == it.externalSystemId) {
          if (foundFactory != null) {
            throw RuntimeException("'" + EP_NAME.name + "' extension should be one per external system")
          }
          foundFactory = it
        }
      }
      val multicaster = EventMulticaster { event -> progressListener.onEvent(taskId, event) }
      outputMessageDispatcher = foundFactory?.create(taskId, multicaster, buildOutputParsers, consoleSettings)
                                ?: ExternalSystemOutputMessageDispatcherImpl(taskId, multicaster, buildOutputParsers, consoleSettings)
    }
  }

  override fun notifyBuildEvent(buildId: Any, event: BuildEvent) {
    if (buildId != taskId) {
      LOG.error("The dispatcher of the build $taskId got an event of the build $buildId")
    }
    outputMessageDispatcher.notifyBuildEvent(event)
  }

  override fun notifyTextAvailable(text: String, outputType: ProcessOutputType) {
    outputMessageDispatcher.notifyTextAvailable(text, outputType)
  }

  override fun invokeOnCompletion(consumer: Consumer<in Throwable?>) {
    outputMessageDispatcher.invokeOnCompletion(consumer)
  }

  override fun close() {
    outputMessageDispatcher.close()
    Disposer.dispose(disposable)
  }

  fun attachToProcess(processHandler: ExternalSystemProcessHandler) {
    if (consoleSettings.isSingleBuildConsoleView) {
      processHandler.addProcessListener(object : ProcessListener {
        override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
          notifyTextAvailable(event.getText(), ProcessOutputType.fromKey(outputType))
        }
      }, disposable)
    }
  }
}

private val LOG = logger<ExternalSystemEventDispatcher>()
