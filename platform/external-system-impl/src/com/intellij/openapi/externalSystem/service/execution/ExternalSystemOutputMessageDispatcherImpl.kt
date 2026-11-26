// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.externalSystem.service.execution

import com.intellij.build.BuildEventDispatcher.EventMulticaster
import com.intellij.build.BuildViewSettingsProvider
import com.intellij.build.events.BuildId
import com.intellij.build.output.BuildOutputParser
import com.intellij.build.output.BuildOutputParserDispatcher
import com.intellij.build.output.BuildOutputText
import com.intellij.execution.process.ProcessOutputType
import kotlinx.coroutines.runBlocking
import org.jetbrains.annotations.ApiStatus.Internal
import java.util.concurrent.ConcurrentHashMap

@Internal
class ExternalSystemOutputMessageDispatcherImpl(
  buildId: BuildId,
  multicaster: EventMulticaster,
  parsers: List<BuildOutputParser>,
  consoleSettings: BuildViewSettingsProvider,
) : AbstractExternalSystemOutputMessageDispatcher(buildId, multicaster, parsers, consoleSettings) {

  private val parserDispatchers: MutableMap<ProcessOutputType, BuildOutputParserDispatcher> = ConcurrentHashMap()

  override suspend fun notifyParserTextAvailable(text: BuildOutputText, outputType: ProcessOutputType) {
    parserDispatchers.getOrPut(outputType) { createParserDispatcher(buildId) }
      .notifyTextAvailable(text)
  }

  override fun doClose() {
    @Suppress("RAW_RUN_BLOCKING")
    runBlocking {
      for (parserDispatcher in parserDispatchers.values) {
        parserDispatcher.close()
      }
    }
  }
}