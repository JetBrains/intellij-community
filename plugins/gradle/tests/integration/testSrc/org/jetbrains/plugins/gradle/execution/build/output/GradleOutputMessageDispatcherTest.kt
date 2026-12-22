// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.build.output

import com.intellij.build.BuildEventDispatcher.EventMulticaster
import com.intellij.build.BuildViewSettingsProvider
import com.intellij.build.DefaultBuildDescriptor
import com.intellij.build.events.BuildEvent
import com.intellij.build.events.BuildId
import com.intellij.build.events.FinishBuildEvent
import com.intellij.build.events.FinishEvent
import com.intellij.build.events.MessageEvent
import com.intellij.build.events.OutputBuildEvent
import com.intellij.build.events.OutputReferenceEvent
import com.intellij.build.events.StartBuildEvent
import com.intellij.build.events.StartEvent
import com.intellij.build.events.StartId
import com.intellij.build.events.impl.SuccessResultImpl
import com.intellij.build.output.BuildOutputInstantReader
import com.intellij.build.output.BuildOutputInstantReaderImpl.BuildOutputLineParserBridge
import com.intellij.build.output.BuildOutputMulticaster
import com.intellij.build.output.BuildOutputParser
import com.intellij.build.output.BuildOutputReplayableLineReader
import com.intellij.build.output.BuildOutputText
import com.intellij.execution.process.ProcessOutputType
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.testFixture
import kotlinx.coroutines.channels.Channel
import org.jetbrains.plugins.gradle.execution.build.output.GradleOutputDispatcherFactory.GradleOutputMessageDispatcher
import org.jetbrains.plugins.gradle.execution.build.output.GradleOutputDispatcherFactory.TaskNameId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.provider.ValueSource
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Consumer
import kotlin.booleanArrayOf

@TestApplication
@ParameterizedClass
@ValueSource(booleans = [false, true])
class GradleOutputMessageDispatcherTest(useSingleConsole: Boolean) {

  private val settings: BuildViewSettingsProvider by testFixture {
    initialized(object : BuildViewSettingsProvider {
      override fun isSingleBuildConsoleView(): Boolean = useSingleConsole
    }) {}
  }

  @Test
  fun `test task output is routed to task reader with correct parentEventId`(): Unit = timeoutRunBlocking {
    val buildId = BuildId()
    val startBuildEvent = StartBuildEvent.builder("Build", DefaultBuildDescriptor(buildId, "Build", "/", 0L)).build()
    val startEvent = StartEvent.builder(StartId(), ":task").withParentId(startBuildEvent.id).build()
    val finishEvent = FinishEvent.builder(startEvent.id, ":task", SuccessResultImpl()).withParentId(startBuildEvent.id).build()
    val finishBuildEvent = FinishBuildEvent.builder(startBuildEvent.id, "Build", SuccessResultImpl()).build()

    val taskId = TaskNameId(":task")
    val parser = RecordingBuildOutputParser()
    val multicaster = RecordingBuildEventMulticaster()
    GradleOutputMessageDispatcher(buildId, multicaster, listOf(parser), settings)
      .use { dispatcher ->
        dispatcher.notifyBuildEvent(startBuildEvent)
        dispatcher.notifyBuildEvent(startEvent)
        dispatcher.notifyTextAvailable("> Task :task\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId, "> Task :task")
        dispatcher.notifyTextAvailable("task output\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId, "task output")
        dispatcher.notifyBuildEvent(finishEvent)
        dispatcher.notifyBuildEvent(finishBuildEvent)
      }
    parser.assertEndOfOutput()

    multicaster.assertEvents {
      root {
        event(startBuildEvent)
        rootOutput("> Task :task\n")
        rootOutput("task output\n")
        event(finishBuildEvent)
      }
      node(startBuildEvent.id) {
        event(startEvent)
        event(finishEvent)
      }
      node(startEvent.id) {
        taskOutput("> Task :task\n")
        taskOutput("task output\n")
      }
    }
  }

  @Test
  fun `test two tasks output is routed to their own readers`(): Unit = timeoutRunBlocking {
    val buildId = BuildId()
    val startBuildEvent = StartBuildEvent.builder("Build", DefaultBuildDescriptor(buildId, "Build", "/", 0L)).build()
    val startEvent1 = StartEvent.builder(StartId(), ":task1").withParentId(startBuildEvent.id).build()
    val startEvent2 = StartEvent.builder(StartId(), ":task2").withParentId(startBuildEvent.id).build()
    val finishEvent1 = FinishEvent.builder(startEvent1.id, ":task1", SuccessResultImpl()).withParentId(startBuildEvent.id).build()
    val finishEvent2 = FinishEvent.builder(startEvent2.id, ":task2", SuccessResultImpl()).withParentId(startBuildEvent.id).build()
    val finishBuildEvent = FinishBuildEvent.builder(startBuildEvent.id, "Build", SuccessResultImpl()).build()

    val taskId1 = TaskNameId(":task1")
    val taskId2 = TaskNameId(":task2")
    val parser = RecordingBuildOutputParser()
    val multicaster = RecordingBuildEventMulticaster()
    GradleOutputMessageDispatcher(buildId, multicaster, listOf(parser), settings)
      .use { dispatcher ->
        dispatcher.notifyBuildEvent(startBuildEvent)
        dispatcher.notifyBuildEvent(startEvent1)
        dispatcher.notifyBuildEvent(startEvent2)
        dispatcher.notifyTextAvailable("> Task :task1\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId1, "> Task :task1")
        dispatcher.notifyTextAvailable("task1 output\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId1, "task1 output")
        dispatcher.notifyTextAvailable("> Task :task2\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId2, "> Task :task2")
        dispatcher.notifyTextAvailable("task2 output\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId2, "task2 output")
        dispatcher.notifyBuildEvent(finishEvent1)
        dispatcher.notifyBuildEvent(finishEvent2)
        dispatcher.notifyBuildEvent(finishBuildEvent)
      }
    parser.assertEndOfOutput()

    multicaster.assertEvents {
      root {
        event(startBuildEvent)
        rootOutput("> Task :task1\n")
        rootOutput("task1 output\n")
        rootOutput("> Task :task2\n")
        rootOutput("task2 output\n")
        event(finishBuildEvent)
      }
      node(startBuildEvent.id) {
        event(startEvent1)
        event(startEvent2)
        event(finishEvent1)
        event(finishEvent2)
      }
      node(startEvent1.id) {
        taskOutput("> Task :task1\n")
        taskOutput("task1 output\n")
      }
      node(startEvent2.id) {
        taskOutput("> Task :task2\n")
        taskOutput("task2 output\n")
      }
    }
  }

  @Test
  fun `test task output is not split between parsers when the task header repeats`() {
    val buildId = BuildId()
    val startBuildEvent = StartBuildEvent.builder("Build", DefaultBuildDescriptor(buildId, "Build", "/", 0L)).build()
    val startEvent1 = StartEvent.builder(StartId(), ":task1").withParentId(startBuildEvent.id).build()
    val startEvent2 = StartEvent.builder(StartId(), ":task2").withParentId(startBuildEvent.id).build()
    val finishEvent1 = FinishEvent.builder(startEvent1.id, ":task1", SuccessResultImpl()).withParentId(startBuildEvent.id).build()
    val finishEvent2 = FinishEvent.builder(startEvent2.id, ":task2", SuccessResultImpl()).withParentId(startBuildEvent.id).build()
    val finishBuildEvent = FinishBuildEvent.builder(startBuildEvent.id, "Build", SuccessResultImpl()).build()

    val parserOutputs = ConcurrentHashMap<Any, List<String>>()
    val parser = BuildOutputParser { line, reader, _ ->
      parserOutputs[reader.parentEventId] = listOf(line) + reader.readAllLines()
      // returns once the parser dispatcher is closed
      true
    }

    GradleOutputMessageDispatcher(buildId, RecordingBuildEventMulticaster(), listOf(parser), settings)
      .use { dispatcher ->
        dispatcher.notifyBuildEvent(startBuildEvent)
        dispatcher.notifyBuildEvent(startEvent1)
        dispatcher.notifyBuildEvent(startEvent2)
        dispatcher.notifyTextAvailable("> Task :task1\n", ProcessOutputType.STDOUT)
        dispatcher.notifyTextAvailable("task1 output 1\n", ProcessOutputType.STDOUT)
        dispatcher.notifyTextAvailable("> Task :task2\n", ProcessOutputType.STDOUT)
        dispatcher.notifyTextAvailable("task2 output\n", ProcessOutputType.STDOUT)
        dispatcher.notifyTextAvailable("> Task :task1\n", ProcessOutputType.STDOUT)
        dispatcher.notifyTextAvailable("task1 output 2\n", ProcessOutputType.STDOUT)
        dispatcher.notifyTextAvailable("> Task :task1 FAILED\n", ProcessOutputType.STDOUT)
        dispatcher.notifyBuildEvent(finishEvent1)
        dispatcher.notifyBuildEvent(finishEvent2)
        dispatcher.notifyBuildEvent(finishBuildEvent)
      }

    assertEquals(
      mapOf(
        TaskNameId(":task1") to listOf("> Task :task1", "task1 output 1", "> Task :task1", "task1 output 2", "> Task :task1 FAILED"),
        TaskNameId(":task2") to listOf("> Task :task2", "task2 output"),
      ),
      parserOutputs
    )
  }

  @Test
  fun `test output after task finish event is not lost`(): Unit = timeoutRunBlocking {
    val buildId = BuildId()
    val startBuildEvent = StartBuildEvent.builder("Build", DefaultBuildDescriptor(buildId, "Build", "/", 0L)).build()
    val startEvent = StartEvent.builder(StartId(), ":task").withParentId(startBuildEvent.id).build()
    val finishEvent = FinishEvent.builder(startEvent.id, ":task", SuccessResultImpl()).withParentId(startBuildEvent.id).build()
    val finishBuildEvent = FinishBuildEvent.builder(startBuildEvent.id, "Build", SuccessResultImpl()).build()

    val taskId = TaskNameId(":task")
    val parser = RecordingBuildOutputParser()
    val multicaster = RecordingBuildEventMulticaster()
    GradleOutputMessageDispatcher(buildId, multicaster, listOf(parser), settings)
      .use { dispatcher ->
        dispatcher.notifyBuildEvent(startBuildEvent)
        dispatcher.notifyBuildEvent(startEvent)
        dispatcher.notifyTextAvailable("> Task :task\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId, "> Task :task")
        dispatcher.notifyBuildEvent(finishEvent)
        dispatcher.notifyTextAvailable("output after finish event\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId, "output after finish event")
        dispatcher.notifyBuildEvent(finishBuildEvent)
      }
    parser.assertEndOfOutput()

    multicaster.assertEvents {
      root {
        event(startBuildEvent)
        rootOutput("> Task :task\n")
        rootOutput("output after finish event\n")
        event(finishBuildEvent)
      }
      node(startBuildEvent.id) {
        event(startEvent)
        event(finishEvent)
      }
      node(startEvent.id) {
        taskOutput("> Task :task\n")
        taskOutput("output after finish event\n")
      }
    }
  }

  @Test
  fun `test up to date task with no output closes cleanly`(): Unit = timeoutRunBlocking {
    val buildId = BuildId()
    val startBuildEvent = StartBuildEvent.builder("Build", DefaultBuildDescriptor(buildId, "Build", "/", 0L)).build()
    val startEvent = StartEvent.builder(StartId(), ":task").withParentId(startBuildEvent.id).build()
    val finishEvent = FinishEvent.builder(startEvent.id, ":task", SuccessResultImpl()).withParentId(startBuildEvent.id).build()
    val finishBuildEvent = FinishBuildEvent.builder(startBuildEvent.id, "Build", SuccessResultImpl()).build()

    val parser = RecordingBuildOutputParser()
    val multicaster = RecordingBuildEventMulticaster()
    GradleOutputMessageDispatcher(buildId, multicaster, listOf(parser), settings)
      .use { dispatcher ->
        dispatcher.notifyBuildEvent(startBuildEvent)
        dispatcher.notifyBuildEvent(startEvent)
        dispatcher.notifyBuildEvent(finishEvent)
        dispatcher.notifyBuildEvent(finishBuildEvent)
      }
    parser.assertEndOfOutput()

    multicaster.assertEvents {
      root {
        event(startBuildEvent)
        event(finishBuildEvent)
      }
      node(startBuildEvent.id) {
        event(startEvent)
        event(finishEvent)
      }
    }
  }

  @Test
  fun `test task re-invocation both outputs parsed under task name`(): Unit = timeoutRunBlocking {
    val buildId = BuildId()
    val startBuildEvent = StartBuildEvent.builder("Build", DefaultBuildDescriptor(buildId, "Build", "/", 0L)).build()
    val startEvent1 = StartEvent.builder(StartId(), ":task").withParentId(startBuildEvent.id).build()
    val finishEvent1 = FinishEvent.builder(startEvent1.id, ":task", SuccessResultImpl()).withParentId(startBuildEvent.id).build()
    val startEvent2 = StartEvent.builder(StartId(), ":task").withParentId(startBuildEvent.id).build()
    val finishEvent2 = FinishEvent.builder(startEvent2.id, ":task", SuccessResultImpl()).withParentId(startBuildEvent.id).build()
    val finishBuildEvent = FinishBuildEvent.builder(startBuildEvent.id, "Build", SuccessResultImpl()).build()

    val taskId = TaskNameId(":task")
    val parser = RecordingBuildOutputParser()
    val multicaster = RecordingBuildEventMulticaster()
    GradleOutputMessageDispatcher(buildId, multicaster, listOf(parser), settings)
      .use { dispatcher ->
        dispatcher.notifyBuildEvent(startBuildEvent)
        dispatcher.notifyBuildEvent(startEvent1)
        dispatcher.notifyTextAvailable("> Task :task\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId, "> Task :task")
        dispatcher.notifyTextAvailable("first run\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId, "first run")
        dispatcher.notifyBuildEvent(finishEvent1)
        dispatcher.notifyBuildEvent(startEvent2)
        dispatcher.notifyTextAvailable("> Task :task\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId, "> Task :task")
        dispatcher.notifyTextAvailable("second run\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId, "second run")
        dispatcher.notifyBuildEvent(finishEvent2)
        dispatcher.notifyBuildEvent(finishBuildEvent)
      }
    parser.assertEndOfOutput()

    multicaster.assertEvents {
      root {
        event(startBuildEvent)
        rootOutput("> Task :task\n")
        rootOutput("first run\n")
        rootOutput("> Task :task\n")
        rootOutput("second run\n")
        event(finishBuildEvent)
      }
      node(startBuildEvent.id) {
        event(startEvent1)
        event(finishEvent1)
        event(startEvent2)
        event(finishEvent2)
      }
      node(startEvent1.id) {
        taskOutput("> Task :task\n")
        taskOutput("first run\n")
      }
      node(startEvent2.id) {
        taskOutput("> Task :task\n")
        taskOutput("second run\n")
      }
    }
  }

  @Test
  fun `test parser events of two task runs with the same name go to their own nodes`(): Unit = timeoutRunBlocking {
    val buildId = BuildId()
    val startBuildEvent = StartBuildEvent.builder("Build", DefaultBuildDescriptor(buildId, "Build", "/", 0L)).build()
    val startEvent1 = StartEvent.builder(StartId(), ":task").withParentId(startBuildEvent.id).build()
    val finishEvent1 = FinishEvent.builder(startEvent1.id, ":task", SuccessResultImpl()).withParentId(startBuildEvent.id).build()
    val startEvent2 = StartEvent.builder(StartId(), ":task").withParentId(startBuildEvent.id).build()
    val finishEvent2 = FinishEvent.builder(startEvent2.id, ":task", SuccessResultImpl()).withParentId(startBuildEvent.id).build()
    val finishBuildEvent = FinishBuildEvent.builder(startBuildEvent.id, "Build", SuccessResultImpl()).build()

    // Each run reports its messages before its line is recorded,
    // so the test controls whether a message comes before or after the next task start event.
    val taskId = TaskNameId(":task")
    val parser = RecordingBuildOutputParser()
    val multicaster = RecordingBuildEventMulticaster()
    GradleOutputMessageDispatcher(buildId, multicaster, listOf(ReportingBuildOutputParser(), parser), settings)
      .use { dispatcher ->
        dispatcher.notifyBuildEvent(startBuildEvent)
        dispatcher.notifyBuildEvent(startEvent1)
        dispatcher.notifyTextAvailable("> Task :task\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId, "> Task :task")
        dispatcher.notifyTextAvailable("first run\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId, "first run")
        dispatcher.notifyBuildEvent(finishEvent1)
        dispatcher.notifyBuildEvent(startEvent2)
        dispatcher.notifyTextAvailable("> Task :task\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId, "> Task :task")
        dispatcher.notifyTextAvailable("second run\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId, "second run")
        dispatcher.notifyBuildEvent(finishEvent2)
        dispatcher.notifyBuildEvent(finishBuildEvent)
      }
    parser.assertEndOfOutput()

    multicaster.assertEvents {
      root {
        event(startBuildEvent)
        rootOutput("> Task :task\n")
        rootOutput("first run\n")
        rootOutput("> Task :task\n")
        rootOutput("second run\n")
        event(finishBuildEvent)
      }
      node(startBuildEvent.id) {
        event(startEvent1)
        event(finishEvent1)
        event(startEvent2)
        event(finishEvent2)
      }
      node(startEvent1.id) {
        taskOutput("> Task :task\n")
        messageEvent(MessageEvent.Kind.INFO, "> Task :task")
        taskOutput("first run\n")
        messageEvent(MessageEvent.Kind.INFO, "first run")
      }
      node(startEvent2.id) {
        taskOutput("> Task :task\n")
        messageEvent(MessageEvent.Kind.INFO, "> Task :task")
        taskOutput("second run\n")
        messageEvent(MessageEvent.Kind.INFO, "second run")
      }
    }
  }

  @Test
  fun `test output before any start event falls back to root reader`(): Unit = timeoutRunBlocking {
    val buildId = BuildId()
    val startBuildEvent = StartBuildEvent.builder("Build", DefaultBuildDescriptor(buildId, "Build", "/", 0L)).build()
    val finishBuildEvent = FinishBuildEvent.builder(startBuildEvent.id, "Build", SuccessResultImpl()).build()

    val parser = RecordingBuildOutputParser()
    val multicaster = RecordingBuildEventMulticaster()
    GradleOutputMessageDispatcher(buildId, multicaster, listOf(parser), settings)
      .use { dispatcher ->
        dispatcher.notifyBuildEvent(startBuildEvent)
        dispatcher.notifyTextAvailable("root output\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(buildId, "root output")
        dispatcher.notifyBuildEvent(finishBuildEvent)
      }
    parser.assertEndOfOutput()

    multicaster.assertEvents {
      root {
        event(startBuildEvent)
        rootOutput("root output\n")
        event(finishBuildEvent)
      }
    }
  }

  @Test
  fun `test output after build successful goes to root reader`(): Unit = timeoutRunBlocking {
    val buildId = BuildId()
    val startBuildEvent = StartBuildEvent.builder("Build", DefaultBuildDescriptor(buildId, "Build", "/", 0L)).build()
    val startEvent = StartEvent.builder(StartId(), ":task").withParentId(startBuildEvent.id).build()
    val finishEvent = FinishEvent.builder(startEvent.id, ":task", SuccessResultImpl()).withParentId(startBuildEvent.id).build()
    val finishBuildEvent = FinishBuildEvent.builder(startBuildEvent.id, "Build", SuccessResultImpl()).build()

    val taskId = TaskNameId(":task")
    val parser = RecordingBuildOutputParser()
    val multicaster = RecordingBuildEventMulticaster()
    GradleOutputMessageDispatcher(buildId, multicaster, listOf(parser), settings)
      .use { dispatcher ->
        dispatcher.notifyBuildEvent(startBuildEvent)
        dispatcher.notifyBuildEvent(startEvent)
        dispatcher.notifyTextAvailable("> Task :task\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId, "> Task :task")
        dispatcher.notifyTextAvailable("task output\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId, "task output")
        dispatcher.notifyBuildEvent(finishEvent)
        dispatcher.notifyTextAvailable("BUILD SUCCESSFUL in 1s\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(buildId, "BUILD SUCCESSFUL in 1s")
        dispatcher.notifyTextAvailable("2 actionable tasks: 2 executed\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(buildId, "2 actionable tasks: 2 executed")
        dispatcher.notifyBuildEvent(finishBuildEvent)
      }
    parser.assertEndOfOutput()

    multicaster.assertEvents {
      root {
        event(startBuildEvent)
        rootOutput("> Task :task\n")
        rootOutput("task output\n")
        rootOutput("BUILD SUCCESSFUL in 1s\n")
        rootOutput("2 actionable tasks: 2 executed\n")
        event(finishBuildEvent)
      }
      node(startBuildEvent.id) {
        event(startEvent)
        event(finishEvent)
      }
      node(startEvent.id) {
        taskOutput("> Task :task\n")
        taskOutput("task output\n")
      }
    }
  }

  @Test
  fun `test parser-generated events are re-parented to task event id`() {
    val buildId = BuildId()
    val startBuildEvent = StartBuildEvent.builder("Build", DefaultBuildDescriptor(buildId, "Build", "/", 0L)).build()
    val startEvent = StartEvent.builder(StartId(), ":task").withParentId(startBuildEvent.id).build()
    val finishEvent = FinishEvent.builder(startEvent.id, ":task", SuccessResultImpl()).withParentId(startBuildEvent.id).build()
    val finishBuildEvent = FinishBuildEvent.builder(startBuildEvent.id, "Build", SuccessResultImpl()).build()

    val parser = BuildOutputParser { _, reader, messageConsumer ->
      reader.readAllLines()
      messageConsumer.accept(
        MessageEvent.builder("message", MessageEvent.Kind.ERROR)
          .withParentId(reader.parentEventId)
          .build()
      )
      true
    }

    val multicaster = RecordingBuildEventMulticaster()
    GradleOutputMessageDispatcher(buildId, multicaster, listOf(parser), settings).use { dispatcher ->
      dispatcher.notifyBuildEvent(startBuildEvent)
      dispatcher.notifyBuildEvent(startEvent)
      dispatcher.notifyTextAvailable("> Task :task\n", ProcessOutputType.STDOUT)
      dispatcher.notifyTextAvailable("task output\n", ProcessOutputType.STDOUT)
      dispatcher.notifyBuildEvent(finishEvent)
      dispatcher.notifyBuildEvent(finishBuildEvent)
    }

    multicaster.assertEvents {
      root {
        event(startBuildEvent)
        rootOutput("> Task :task\n")
        rootOutput("task output\n")
        event(finishBuildEvent)
      }
      node(startBuildEvent.id) {
        event(startEvent)
        event(finishEvent)
      }
      node(startEvent.id) {
        taskOutput("> Task :task\n")
        taskOutput("task output\n")
        messageEvent(MessageEvent.Kind.ERROR, "message")
      }
    }
  }

  @Test
  fun `test output arrives before start event has correct parentEventId`() {
    val buildId = BuildId()
    val startBuildEvent = StartBuildEvent.builder("Build", DefaultBuildDescriptor(buildId, "Build", "/", 0L)).build()
    val startEvent = StartEvent.builder(StartId(), ":task").withParentId(startBuildEvent.id).build()
    val finishEvent = FinishEvent.builder(startEvent.id, ":task", SuccessResultImpl()).withParentId(startBuildEvent.id).build()
    val finishBuildEvent = FinishBuildEvent.builder(startBuildEvent.id, "Build", SuccessResultImpl()).build()

    val multicaster = RecordingBuildEventMulticaster()
    GradleOutputMessageDispatcher(buildId, multicaster, emptyList(), settings).use { dispatcher ->
      dispatcher.notifyBuildEvent(startBuildEvent)
      dispatcher.notifyTextAvailable("> Task :task\n", ProcessOutputType.STDOUT)
      dispatcher.notifyTextAvailable("task output\n", ProcessOutputType.STDOUT)
      dispatcher.notifyBuildEvent(startEvent)
      dispatcher.notifyBuildEvent(finishEvent)
      dispatcher.notifyBuildEvent(finishBuildEvent)
    }

    multicaster.assertEvents {
      root {
        event(startBuildEvent)
        rootOutput("> Task :task\n")
        rootOutput("task output\n")
        event(finishBuildEvent)
      }
      node(startBuildEvent.id) {
        event(startEvent)
        event(finishEvent)
      }
      node(startEvent.id) {
        taskOutput("> Task :task\n")
        taskOutput("task output\n")
      }
    }
  }

  @Test
  fun `test output after configure line goes to root reader`(): Unit = timeoutRunBlocking {
    val buildId = BuildId()
    val startBuildEvent = StartBuildEvent.builder("", DefaultBuildDescriptor(buildId, "", "", 0L)).build()
    val finishBuildEvent = FinishBuildEvent.builder(startBuildEvent.id, "", SuccessResultImpl()).build()
    val startEvent = StartEvent.builder(StartId(), ":task").withParentId(startBuildEvent.id).build()
    val finishEvent = FinishEvent.builder(startEvent.id, ":task", SuccessResultImpl()).withParentId(startBuildEvent.id).build()

    val taskId = TaskNameId(":task")
    val parser = RecordingBuildOutputParser()
    val multicaster = RecordingBuildEventMulticaster()
    GradleOutputMessageDispatcher(buildId, multicaster, listOf(parser), settings)
      .use { dispatcher ->
        dispatcher.notifyBuildEvent(startBuildEvent)
        dispatcher.notifyBuildEvent(startEvent)
        dispatcher.notifyTextAvailable("> Task :task\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId, "> Task :task")
        dispatcher.notifyTextAvailable("task output\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId, "task output")
        dispatcher.notifyBuildEvent(finishEvent)
        dispatcher.notifyTextAvailable("> Configure project :project\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(buildId, "> Configure project :project")
        dispatcher.notifyTextAvailable("configure output\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(buildId, "configure output")
        dispatcher.notifyBuildEvent(finishBuildEvent)
      }
    parser.assertEndOfOutput()

    multicaster.assertEvents {
      root {
        event(startBuildEvent)
        rootOutput("> Task :task\n")
        rootOutput("task output\n")
        rootOutput("> Configure project :project\n")
        rootOutput("configure output\n")
        event(finishBuildEvent)
      }
      node(startBuildEvent.id) {
        event(startEvent)
        event(finishEvent)
      }
      node(startEvent.id) {
        taskOutput("> Task :task\n")
        taskOutput("task output\n")
      }
    }
  }

  @Test
  fun `test Gradle test runner output is skipped from task output`(): Unit = timeoutRunBlocking {
    // In the single flow mode, GradleTestsExecutionConsoleOutputProcessor drops this output before the process handler
    assumeFalse(settings.isSingleBuildConsoleView)

    val buildId = BuildId()
    val startBuildEvent = StartBuildEvent.builder("Build", DefaultBuildDescriptor(buildId, "Build", "/", 0L)).build()
    val startEvent = StartEvent.builder(StartId(), ":test").withParentId(startBuildEvent.id).build()
    val finishEvent = FinishEvent.builder(startEvent.id, ":test", SuccessResultImpl()).withParentId(startBuildEvent.id).build()
    val finishBuildEvent = FinishBuildEvent.builder(startBuildEvent.id, "Build", SuccessResultImpl()).build()

    val taskId = TaskNameId(":test")
    val parser = RecordingBuildOutputParser()
    val multicaster = RecordingBuildEventMulticaster()
    GradleOutputMessageDispatcher(buildId, multicaster, listOf(parser), settings)
      .use { dispatcher ->
        dispatcher.notifyBuildEvent(startBuildEvent)
        dispatcher.notifyBuildEvent(startEvent)
        dispatcher.notifyTextAvailable("> Task :test\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId, "> Task :test")
        dispatcher.notifyTextAvailable("<ijLog><event type='beforeTest'/></ijLog>\n", ProcessOutputType.STDOUT)
        dispatcher.notifyTextAvailable("task output\n", ProcessOutputType.STDOUT)
        parser.assertNextLine(taskId, "task output")
        dispatcher.notifyBuildEvent(finishEvent)
        dispatcher.notifyBuildEvent(finishBuildEvent)
      }
    parser.assertEndOfOutput()

    multicaster.assertEvents {
      root {
        event(startBuildEvent)
        event(finishBuildEvent)
      }
      node(startBuildEvent.id) {
        event(startEvent)
        event(finishEvent)
      }
      node(startEvent.id) {
        taskOutput("> Task :test\n")
        // no <ijLog>
        taskOutput("task output\n")
      }
    }
  }

  @Test
  fun `test output during close is ignored and parser events of the flush pass`() {
    val buildId = BuildId()
    val startBuildEvent = StartBuildEvent.builder("Build", DefaultBuildDescriptor(buildId, "Build", "/", 0L)).build()
    val finishBuildEvent = FinishBuildEvent.builder(startBuildEvent.id, "Build", SuccessResultImpl()).build()

    lateinit var dispatcher: GradleOutputMessageDispatcher

    val parserLines = CopyOnWriteArrayList<String>()
    val parser = BuildOutputParser { line, reader, messageConsumer ->
      parserLines.add(line)
      parserLines.addAll(reader.readAllLines()) // returns once the close flushes the parsers

      dispatcher.notifyTextAvailable("late output\n", ProcessOutputType.STDOUT)

      messageConsumer.accept(
        MessageEvent.builder("late message", MessageEvent.Kind.ERROR)
          .withParentId(reader.parentEventId)
          .build()
      )

      true
    }

    val multicaster = RecordingBuildEventMulticaster()
    dispatcher = GradleOutputMessageDispatcher(buildId, multicaster, listOf(parser), settings)
    dispatcher.use {
      dispatcher.notifyBuildEvent(startBuildEvent)
      dispatcher.notifyTextAvailable("root output 1\n", ProcessOutputType.STDOUT)
      dispatcher.notifyTextAvailable("root output 2\n", ProcessOutputType.STDOUT)
      dispatcher.notifyBuildEvent(finishBuildEvent)
    }

    assertEquals(listOf("root output 1", "root output 2"), parserLines)
    multicaster.assertEvents {
      root {
        event(startBuildEvent)
        rootOutput("root output 1\n")
        rootOutput("root output 2\n")
        event(finishBuildEvent)
      }
      node(startBuildEvent.id) {
        messageEvent(MessageEvent.Kind.ERROR, "late message")
      }
    }
  }

  @Test
  fun `test calls after close are ignored`(): Unit = timeoutRunBlocking {
    val buildId = BuildId()
    val startBuildEvent = StartBuildEvent.builder("Build", DefaultBuildDescriptor(buildId, "Build", "/", 0L)).build()
    val finishBuildEvent = FinishBuildEvent.builder(startBuildEvent.id, "Build", SuccessResultImpl()).build()
    val lateStartEvent = StartEvent.builder(StartId(), ":task").withParentId(startBuildEvent.id).build()
    val completionCounter = AtomicInteger()

    val parser = RecordingBuildOutputParser()
    val multicaster = RecordingBuildEventMulticaster()
    val dispatcher = GradleOutputMessageDispatcher(buildId, multicaster, listOf(parser), settings)
    dispatcher.use {
      dispatcher.notifyBuildEvent(startBuildEvent)
      dispatcher.notifyTextAvailable("root output\n", ProcessOutputType.STDOUT)
      parser.assertNextLine(buildId, "root output")
      dispatcher.notifyBuildEvent(finishBuildEvent)
      dispatcher.invokeOnCompletion { completionCounter.incrementAndGet() }
    }
    dispatcher.notifyTextAvailable("late output\n", ProcessOutputType.STDOUT)
    dispatcher.notifyBuildEvent(lateStartEvent)
    dispatcher.invokeOnCompletion { completionCounter.incrementAndGet() }
    dispatcher.close()
    parser.assertEndOfOutput()

    assertEquals(1, completionCounter.get())
    multicaster.assertEvents {
      root {
        event(startBuildEvent)
        rootOutput("root output\n")
        event(finishBuildEvent)
      }
    }
  }

  sealed class TestBuildOutputParser : BuildOutputParser {

    lateinit var beforeReadCallback: () -> Unit
    lateinit var afterReadCallback: () -> Unit

    fun onParserLifecycleEvent(beforeRead: () -> Unit, afterRead: () -> Unit) {
      this.beforeReadCallback = beforeRead
      this.afterReadCallback = afterRead
    }

    override fun parse(line: String, reader: BuildOutputInstantReader, messageConsumer: Consumer<in BuildEvent>): Boolean =
      getDelegate().parse(line, reader, messageConsumer)

    abstract fun getDelegate(): BuildOutputParser
  }

  class SuspendableParser : TestBuildOutputParser() {

    override fun toString(): String  = this.javaClass.simpleName

    override fun getDelegate(): BuildOutputParser = object : BuildOutputLineParserBridge() {
      override suspend fun parse(
        line: BuildOutputText,
        reader: BuildOutputReplayableLineReader,
        taskId: StartId,
        multicaster: BuildOutputMulticaster,
        isSingleFlow: Boolean,
      ): Boolean {
        beforeReadCallback()
        while (reader.readLine() != null) continue // suspends until EOO (End of Output)
        afterReadCallback()
        return true
      }
    }
  }

  class BlockingParser : TestBuildOutputParser() {

    override fun toString(): String  = this.javaClass.simpleName

    override fun getDelegate(): BuildOutputParser = BuildOutputParser { _, reader, _ ->
      beforeReadCallback()
      reader.readAllLines() // hangs until EOO (End of Output)
      afterReadCallback()
      true
    }
  }

  @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  @ParameterizedTest(name = "{0} builds x {1} tasks with {2}")
  @MethodSource("hangingParsersArguments")
  fun `test hanging parsers do not exhaust the parser dispatcher`(numBuilds: Int, numTasks: Int, parser: TestBuildOutputParser) {
    val parkedParsers = CountDownLatch(numBuilds + numBuilds * numTasks)
    val eooCounter = AtomicInteger()
    parser.onParserLifecycleEvent(
      beforeRead = { parkedParsers.countDown() },
      afterRead = { eooCounter.incrementAndGet() }
    )

    val buildIds = List(numBuilds) { BuildId() }
    val startBuildEvents = buildIds.map { StartBuildEvent.builder("Build", DefaultBuildDescriptor(it, "Build", "/", 0L)).build() }
    val finishBuildEvents = startBuildEvents.map { FinishBuildEvent.builder(it.id, "Build", SuccessResultImpl()).build() }
    val startEvents = List(numTasks) { taskIndex ->
      startBuildEvents.map { StartEvent.builder(StartId(), ":task$taskIndex").withParentId(it.id).build() }
    }
    val finishEvents = List(numTasks) { taskIndex ->
      startEvents[taskIndex].map { FinishEvent.builder(it.id, ":task$taskIndex", SuccessResultImpl()).withParentId(it.parentId).build() }
    }

    val dispatchers = List(numBuilds) { buildIndex ->
      GradleOutputMessageDispatcher(buildIds[buildIndex], {}, listOf(parser), settings)
    }

    repeat(numBuilds) { buildIndex ->
      dispatchers[buildIndex].notifyBuildEvent(startBuildEvents[buildIndex])
    }
    repeat(numTasks) { taskIndex ->
      repeat(numBuilds) { buildIndex ->
        dispatchers[buildIndex].notifyBuildEvent(startEvents[taskIndex][buildIndex])
      }
    }
    repeat(numTasks) { taskIndex ->
      repeat(numBuilds) { buildIndex ->
        dispatchers[buildIndex].notifyTextAvailable("> Task :task$taskIndex\n", ProcessOutputType.STDOUT)
        dispatchers[buildIndex].notifyTextAvailable("task$taskIndex output\n", ProcessOutputType.STDOUT)
      }
    }
    repeat(numTasks) { taskIndex ->
      repeat(numBuilds) { buildIndex ->
        dispatchers[buildIndex].notifyBuildEvent(finishEvents[taskIndex][buildIndex])
      }
    }
    repeat(numBuilds) { buildIndex ->
      dispatchers[buildIndex].notifyTextAvailable("BUILD SUCCESSFUL in 1s\n", ProcessOutputType.STDOUT)
      dispatchers[buildIndex].notifyBuildEvent(finishBuildEvents[buildIndex])
    }
    assertTrue(parkedParsers.await(5, TimeUnit.SECONDS)) {
      "A parser parked on an unfinished output holds a thread of the parser dispatcher"
    }
    repeat(numBuilds) { buildIndex ->
      dispatchers[buildIndex].close()
    }

    assertEquals(numBuilds + numBuilds * numTasks, eooCounter.get()) {
      "A parser parked on an output that is over holds a slot of the parser dispatcher"
    }
  }

  private fun expectedEvents(configure: ExpectedEventsBuilder.() -> Unit): Map<Any?, List<CollectedEvent>> =
    ExpectedEventsBuilder(settings)
      .apply(configure)
      .build()

  /**
   * Records each parsed line with its task and never consumes the line.
   */
  private class RecordingBuildOutputParser : BuildOutputLineParserBridge() {

    private val nextLines = Channel<Pair<StartId, String>>(Channel.UNLIMITED)

    /**
     * Suspends until the next line is parsed, so the test can assert in the middle of the output.
     */
    suspend fun assertNextLine(expectedTaskId: Any, expectedText: String) {
      assertEquals(expectedTaskId to expectedText, nextLines.receive())
    }

    /**
     * Asserts that no line is parsed after the lines checked by [assertNextLine],
     * call it after the output dispatcher is closed.
     */
    fun assertEndOfOutput() {
      assertNull(nextLines.tryReceive().getOrNull())
    }

    override suspend fun parse(
      line: BuildOutputText,
      reader: BuildOutputReplayableLineReader,
      taskId: StartId,
      multicaster: BuildOutputMulticaster,
      isSingleFlow: Boolean,
    ): Boolean {
      nextLines.send(taskId to line.text)
      return false
    }
  }

  /**
   * Reports each parsed line as a message under the task of its parser dispatcher and never consumes the line.
   */
  private class ReportingBuildOutputParser : BuildOutputLineParserBridge() {

    override suspend fun parse(
      line: BuildOutputText,
      reader: BuildOutputReplayableLineReader,
      taskId: StartId,
      multicaster: BuildOutputMulticaster,
      isSingleFlow: Boolean,
    ): Boolean {
      multicaster.notifyBuildEvent(
        MessageEvent.builder(line.text, MessageEvent.Kind.INFO)
          .withParentId(taskId)
          .build()
      )
      return false
    }
  }

  private inner class RecordingBuildEventMulticaster : EventMulticaster {

    private val events = CopyOnWriteArrayList<BuildEvent>()

    override fun notifyBuildEvent(event: BuildEvent) {
      events.add(event)
    }

    fun assertEvents(configure: ExpectedEventsBuilder.() -> Unit) {
      assertEquals(expectedEvents(configure), events.toCollectedEvents())
    }
  }

  private sealed interface CollectedEvent {
    data class Event(val event: BuildEvent) : CollectedEvent
    data class Output(val message: String) : CollectedEvent
    data class OutputReference(val outputs: List<Output>) : CollectedEvent
    data class Message(val kind: MessageEvent.Kind, val message: String) : CollectedEvent
  }

  private class ExpectedEventsBuilder(private val settings: BuildViewSettingsProvider) {

    private val nodes = LinkedHashMap<Any?, List<CollectedEvent>>()

    fun root(configure: ExpectedNodeBuilder.() -> Unit) {
      nodes[null] = ExpectedNodeBuilder(settings).apply(configure).build()
    }

    fun node(parentId: Any, configure: ExpectedNodeBuilder.() -> Unit) {
      nodes[parentId] = ExpectedNodeBuilder(settings).apply(configure).build()
    }

    fun build(): Map<Any?, List<CollectedEvent>> = nodes
  }

  private class ExpectedNodeBuilder(private val settings: BuildViewSettingsProvider) {

    private val events = ArrayList<CollectedEvent>()

    fun event(event: BuildEvent) {
      events.add(CollectedEvent.Event(event))
    }

    fun outputEvent(message: String) {
      events.add(CollectedEvent.Output(message))
    }

    fun rootOutput(message: String) {
      if (settings.isSingleBuildConsoleView) {
        outputEvent(message)
      }
    }

    fun outputReferenceEvent(configure: ExpectedOutputReferenceBuilder.() -> Unit) {
      events.add(ExpectedOutputReferenceBuilder().apply(configure).build())
    }

    fun messageEvent(kind: MessageEvent.Kind, message: String) {
      events.add(CollectedEvent.Message(kind, message))
    }

    fun taskOutput(message: String) {
      when (settings.isSingleBuildConsoleView) {
        true -> outputReferenceEvent { outputEvent(message) }
        else -> outputEvent(message)
      }
    }

    fun build(): List<CollectedEvent> = events
  }

  private class ExpectedOutputReferenceBuilder {

    private val events = ArrayList<CollectedEvent.Output>()

    fun outputEvent(message: String) {
      events.add(CollectedEvent.Output(message))
    }

    fun build(): CollectedEvent.OutputReference = CollectedEvent.OutputReference(events)
  }

  companion object {

    // `10 builds x 10 tasks` creates 110 dispatchers, one hanging parser each. That is above the 64
    // permits of Dispatchers.IO. The suspendable parser must park without a thread, so all parsers park together.
    @JvmStatic
    fun hangingParsersArguments(): List<Arguments> {
      val parserProviders: List<() -> TestBuildOutputParser> = listOf({ SuspendableParser() }, { BlockingParser() })
      return listOf(1, 10).flatMap { numBuilds ->
        listOf(1, 10).flatMap { numTasks ->
          parserProviders.map { parserProvider -> Arguments.of(numBuilds, numTasks, parserProvider()) }
        }
      }
    }

    private fun List<BuildEvent>.toCollectedEvents(): Map<Any?, List<CollectedEvent>> {
      val outputEvents = filterIsInstance<OutputBuildEvent>()
        .associate { it.id to CollectedEvent.Output(it.message) }
      return groupBy({ it.parentId }) { event ->
        when (event) {
          is OutputReferenceEvent -> CollectedEvent.OutputReference(event.outputIds.map { outputEvents.getValue(it) })
          is OutputBuildEvent -> CollectedEvent.Output(event.message)
          is MessageEvent -> CollectedEvent.Message(event.kind, event.message)
          else -> CollectedEvent.Event(event)
        }
      }
    }

    private fun BuildOutputInstantReader.readAllLines(): List<String> {
      val lines = ArrayList<String>()
      while (true) {
        val next = readLine() ?: break
        lines.add(next)
      }
      return lines
    }
  }
}
