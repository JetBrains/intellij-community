// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.build

import com.intellij.build.events.BuildEvent
import com.intellij.build.events.BuildId
import com.intellij.build.events.MessageEvent
import com.intellij.openapi.Disposable
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.to

@TestApplication
class BuildProgressDispatcherTest {

  private val project by projectFixture()
  private val testDisposable by disposableFixture()

  @ParameterizedTest
  @CsvSource("4, 4, 100")
  fun `test events of parallel sources reach the listeners one at a time`(
    numDispatchers: Int,
    numSourcesPerDispatcher: Int,
    numEventsPerSource: Int,
  ): Unit = timeoutRunBlocking {

    val registrarListeners = ArrayList<UnsafeListeners>()
    BuildProgressListenerRegistrar.EP_NAME.point.registerExtension(object : BuildProgressListenerRegistrar {
      override fun register(project: Project, buildProgressObservable: BuildProgressObservable) {
        registrarListeners.add(UnsafeListeners.subscribe(buildProgressObservable, testDisposable))
      }
    }, testDisposable)

    val dispatchers = (0 until numDispatchers).map { dispatcher ->
      BuildProgressDispatcher(project) to (0 until numSourcesPerDispatcher).map { source ->
        BuildId() to (0 until numEventsPerSource).map { index ->
          MessageEvent.builder("message $dispatcher-$source-$index", MessageEvent.Kind.INFO).build()
        }
      }
    }
    val dispatcherListeners = dispatchers.map { UnsafeListeners.subscribe(it.first, testDisposable) }

    withContext(Dispatchers.IO.limitedParallelism(numDispatchers * numSourcesPerDispatcher)) {
      val start = Job()
      for ((dispatcher, sources) in dispatchers) {
        for ((buildId, events) in sources) {
          launch {
            start.join()
            events.forEach { dispatcher.notifyBuildEvent(buildId, it) }
          }
        }
      }
      start.complete()
    }

    for ((listeners, sources) in dispatcherListeners.zip(dispatchers)) {
      listeners.assertEvents(sources.second)
    }
    registrarListeners.single().assertEvents(dispatchers.flatMap { it.second })
  }

  @Test
  fun `test a failing listener does not stop the other listeners`() {
    val listenerEvents = CopyOnWriteArrayList<BuildEvent>()
    val dispatcher = BuildProgressDispatcher(project)
    dispatcher.addListener(testDisposable) { _, _ -> throw IllegalStateException("The listener fails") }
    dispatcher.addListener(testDisposable) { _, event -> listenerEvents.add(event) }

    val event = MessageEvent.builder("message", MessageEvent.Kind.INFO).build()
    dispatcher.notifyBuildEvent(BuildId(), event)

    assertThat(listenerEvents).containsExactly(event)
  }

  @Test
  fun `test a cancellation in a listener goes to the caller`() {
    val dispatcher = BuildProgressDispatcher(project)
    dispatcher.addListener(testDisposable) { _, _ -> throw ProcessCanceledException() }

    val event = MessageEvent.builder("message", MessageEvent.Kind.INFO).build()
    assertThatThrownBy { dispatcher.notifyBuildEvent(BuildId(), event) }
      .isInstanceOf(ProcessCanceledException::class.java)
  }

  private class UnsafeListeners {

    val eventCounter = UnsafeCounter()
    val listener1Events = ArrayList<Pair<BuildId, BuildEvent>>()
    val listener2Events = ArrayList<Pair<BuildId, BuildEvent>>()

    fun assertEvents(sources: List<Pair<BuildId, List<BuildEvent>>>) {
      assertThat(eventCounter.getValue())
        .describedAs("The processing of two events overlapped")
        .isEqualTo(sources.sumOf { it.second.size })

      for ((buildId, events) in sources) {
        assertThat(listener1Events.filter { it.first == buildId }.map { it.second })
          .containsExactlyElementsOf(events)
      }
      assertThat(listener2Events).containsExactlyElementsOf(listener1Events)
    }

    companion object {

      fun subscribe(observable: BuildProgressObservable, disposable: Disposable): UnsafeListeners {
        val listeners = UnsafeListeners()
        observable.addListener({ _, _ -> listeners.eventCounter.slowIncrement() }, disposable)
        observable.addListener({ buildId, event -> listeners.listener1Events.add(buildId to event) }, disposable)
        observable.addListener({ buildId, event -> listeners.listener2Events.add(buildId to event) }, disposable)
        return listeners
      }

      fun subscribe(dispatcher: BuildProgressDispatcher, disposable: Disposable): UnsafeListeners =
        subscribe({ l, d -> dispatcher.addListener(d, l) }, disposable)
    }
  }

  private class UnsafeCounter {

    private var value: Int = 0

    fun getValue(): Int = value

    fun slowIncrement() {
      val current = value
      Thread.yield()
      value = current + 1
    }
  }
}
