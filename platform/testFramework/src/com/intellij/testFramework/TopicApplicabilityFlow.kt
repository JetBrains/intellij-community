// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.extensions.TechnologyFilterListener
import com.intellij.openapi.project.Project
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * The flow of [FakeTechnologyFilter.isApplicableFlow]. It keeps no state.
 *
 * [value] asks the current [TechnologyFilter] service, so a flow follows a later fake filter of the same test.
 * Each collector follows [TechnologyFilter.TOPIC] with its own subscription.
 */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
internal class TopicApplicabilityFlow(private val module: PluginDescriptor, private val project: Project) : StateFlow<Boolean> {
  override val value: Boolean
    get() = TechnologyFilter.getInstance().isApplicable(module, project)

  override val replayCache: List<Boolean>
    get() = listOf(value)

  override suspend fun collect(collector: FlowCollector<Boolean>): Nothing {
    val changes = callbackFlow {
      ApplicationManager.getApplication().messageBus.connect(this).subscribe(TechnologyFilter.TOPIC, TechnologyFilterListener { changed ->
        if (changed === project) {
          trySend(Unit)
        }
      })
      // The read after the subscription, so no change between the read and the subscription is lost
      send(Unit)
      awaitClose()
    }
    changes.buffer(Channel.CONFLATED).map { value }.distinctUntilChanged().collect(collector)
    awaitCancellation()
  }
}
