package com.intellij.python.processOutput

import com.intellij.platform.project.ProjectId
import com.intellij.python.junit5Tests.framework.applicationScope
import com.intellij.python.processOutput.common.ExecErrorDto
import com.intellij.python.processOutput.common.ExecErrorReasonDto
import com.intellij.python.processOutput.common.ExecutableDto
import com.intellij.python.processOutput.common.FrontendTopicListener
import com.intellij.python.processOutput.common.LoggedProcessDto
import com.intellij.python.processOutput.common.OutputKindDto
import com.intellij.python.processOutput.common.OutputLineDto
import com.intellij.python.processOutput.common.ProcessBinaryFileName
import com.intellij.python.processOutput.common.ProcessIcon
import com.intellij.python.processOutput.common.ProcessId
import com.intellij.python.processOutput.common.ProcessMatcher
import com.intellij.python.processOutput.common.ProcessOutputEventDto
import com.intellij.python.processOutput.common.TraceContextDto
import com.intellij.python.processOutput.common.TraceContextKind
import com.intellij.python.processOutput.common.TraceContextUuid
import com.intellij.python.processOutput.frontend.LoggedProcess
import com.intellij.python.processOutput.frontend.OutputFilter
import com.intellij.python.processOutput.frontend.ProcessOutputControllerImpl
import com.intellij.python.processOutput.frontend.Limits
import com.intellij.python.processOutput.frontend.ProcessOutputIconMappingData
import com.intellij.python.processOutput.frontend.ProcessStatus
import com.intellij.python.processOutput.frontend.ProcessTreeNode
import com.intellij.python.processOutput.frontend.TreeFilter
import com.intellij.python.processOutput.frontend.UiEvent
import com.intellij.python.processOutput.frontend.childrenOf
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

@TestApplication
private class ProcessOutputControllerImplTest {
  @Test
  fun `process limit is maintained`() = runOutputControllerImplTest(10.minutes) {
    // adding MAX_PROCESSES amount of processes
    repeat(Limits.MAX_PROCESSES) {
      addProcessAndAwait(it)
    }

    // the size of logged processes should equal to MAX_PROCESSES
    assertEquals(Limits.MAX_PROCESSES, loggedProcesses.size)

    // adding MAX_PROCESSES * 2 amount of processes
    repeat(Limits.MAX_PROCESSES * 2) {
      addProcessAndAwait(Limits.MAX_PROCESSES + it)
    }

    // the size of logged processes should STILL equal to MAX_PROCESSES
    assertEquals(Limits.MAX_PROCESSES, loggedProcesses.size)
  }

  @Test
  fun `process limits for interactive and background processes are maintained separately`() = runOutputControllerImplTest(10.minutes) {
    // enabling background process filter
    controller.treeSectionState.filters[TreeFilter.Item.SHOW_BACKGROUND_PROCESSES] = true

    // adding MAX_PROCESSES + 10 amount of interactive processes
    repeat(Limits.MAX_PROCESSES + 10) {
      addProcessAndAwait(it)
    }

    // the size of logged processes should equal to MAX_PROCESSES
    assertEquals(Limits.MAX_PROCESSES, loggedProcesses.size)
    assertEquals(Limits.MAX_PROCESSES + 9, loggedProcesses.last().data.id.value, "$loggedProcesses")
    assertEquals(10, loggedProcesses[0].data.id.value)

    // adding MAX_PROCESSES + 10 amount of background processes
    repeat(Limits.MAX_PROCESSES + 10) {
      addProcessAndAwait(it + 100_000, traceContext = nonInteractiveTraceContextDto)
    }

    // the size of logged processes should equal to MAX_PROCESSES * 2
    assertEquals(Limits.MAX_PROCESSES * 2, loggedProcesses.size)
    assertEquals(Limits.MAX_PROCESSES + 9 + 100_000, loggedProcesses.last().data.id.value)
    assertEquals(Limits.MAX_PROCESSES + 9, loggedProcesses[Limits.MAX_PROCESSES - 1].data.id.value)
    assertEquals(10, loggedProcesses[0].data.id.value)

    // adding one interactive and one background process
    addProcessAndAwait(200_000)
    addProcessAndAwait(200_001, traceContext = nonInteractiveTraceContextDto)

    // last two processes should be correct
    assertEquals(200_001, loggedProcesses.last().data.id.value)
    assertEquals(200_000, loggedProcesses.let { it[it.size - 2] }.data.id.value)
  }

  @Test
  fun `line limit is maintained`() = runOutputControllerImplTest(10.minutes) {
    val process = addProcessAndAwait(0)

    // adding MAX_LINES amount of OUT lines
    repeat(Limits.MAX_LINES) {
      process.addOutLine("out$it")
    }

    // should find last added line, and the size of all lines should equal to MAX_LINES
    waitUntil {
      process.lastLine?.let { it.text == "out${Limits.MAX_LINES - 1}" && it.kind == OutputKindDto.OUT } == true
    }
    assertEquals(Limits.MAX_LINES, process.lines.value.size)

    // adding MAX_LINES amount of ERR lines
    repeat(Limits.MAX_LINES) {
      process.addErrLine("err${it + Limits.MAX_LINES}")
    }

    // should find last added line, and the size of all lines should STILL equal to MAX_LINES
    waitUntil {
      process.lastLine?.let { it.text == "err${Limits.MAX_LINES * 2 - 1}" && it.kind == OutputKindDto.ERR } == true
    }
    assertEquals(Limits.MAX_LINES, process.lines.value.size)

    // adding MAX_LINES amount of OUT lines again
    repeat(Limits.MAX_LINES) {
      process.addOutLine("out${it + Limits.MAX_LINES * 2}")
    }

    // should find last added line, and the size of all lines should STILL equal to MAX_LINES
    waitUntil {
      process.lastLine?.let { it.text == "out${Limits.MAX_LINES * 3 - 1}" && it.kind == OutputKindDto.OUT } == true
    }
    assertEquals(Limits.MAX_LINES, process.lines.value.size)
  }

  @Test
  fun `toolbar copy includes tags depending on whether the filter is enabled`() = runOutputControllerImplTest {
    val process = addProcessAndAwait(0)

    repeat(6) {
      process.addOutLine("out$it")
    }

    repeat(4) {
      process.addErrLine("err${it + 6}")
    }

    process.exit(0)

    waitUntil {
      when (val status = process.status.value) {
        is ProcessStatus.Done -> status.exitCode == 0
        ProcessStatus.Running -> false
      }
    }

    // copying output
    controller.copyOutputToClipboard(process)

    // copied output should include tags
    assertEquals(
      """
        [stdout] out0
                 out1
                 out2
                 out3
                 out4
                 out5
        [stderr] err6
                 err7
                 err8
                 err9
          [exit] 0
        
      """.trimIndent(),
      clipboardStrings[0],
    )

    // toggling the show tags filter
    controller.outputSectionState.filters[OutputFilter.Item.SHOW_TAGS] = false

    // copying output
    controller.copyOutputToClipboard(process)

    // copied output should not include tags
    assertEquals(
      """
        out0
        out1
        out2
        out3
        out4
        out5
        err6
        err7
        err8
        err9
        0
        
      """.trimIndent(),
      clipboardStrings[1]
    )
  }

  @Test
  fun `non-ascii output lines are reflected properly`() = runOutputControllerImplTest {
    val nonAsciiText = "Привет, Мир"
    val asciiText = "Hello, world!"

    val process = addProcessAndAwait(0)
    process.addOutLine(nonAsciiText)
    process.addOutLine(asciiText)

    waitUntil { process.lines.value.size == 2 }

    assertEquals(nonAsciiText, process.lines.value[0].text)
    assertEquals(asciiText, process.lines.value[1].text)
  }

  @Test
  fun `tree is built with nested contexts and root-level processes`() = runOutputControllerImplTest {
    val parentContext = traceContextDto("parent context")
    val childContext = traceContextDto("child context", parentContext.uuid)

    val process1 = addProcessAndAwait(0)
    val process2 = addProcessAndAwait(1, traceContext = parentContext, traceHierarchy = listOf(parentContext))
    val process3 = addProcessAndAwait(2, traceContext = childContext, traceHierarchy = listOf(childContext, parentContext))
    val process4 = addProcessAndAwait(3, traceContext = parentContext, traceHierarchy = listOf(parentContext))

    // wait until root has two expected entries: Context(parentContext) and Process(process1)
    lateinit var rootLevel: List<ProcessTreeNode>
    waitUntil {
      rootLevel = controller.treeSectionState.treeRoot.value
      rootLevel.size >= 2
      && rootLevel.any { it is ProcessTreeNode.Context && it.uuid == parentContext.uuid }
      && rootLevel.any { it is ProcessTreeNode.Process && it.loggedProcess.data.id == process1.data.id }
    }

    // two root items: parentContext and process1
    Assertions.assertEquals(2, rootLevel.size)
    val parentContextNode = rootLevel[0] as ProcessTreeNode.Context
    val process1Node = rootLevel[1] as ProcessTreeNode.Process
    Assertions.assertEquals(parentContext.uuid, parentContextNode.uuid)
    Assertions.assertEquals(process1.data.id, process1Node.loggedProcess.data.id)

    // parentContext's children: process4, childContext, process2
    val parentContextChildren = parentContextNode.childrenOf<ProcessTreeNode>()
    Assertions.assertEquals(3, parentContextChildren.size)
    Assertions.assertEquals(process4.data.id, (parentContextChildren[0] as ProcessTreeNode.Process).loggedProcess.data.id)
    val childContextNode = parentContextChildren[1] as ProcessTreeNode.Context
    Assertions.assertEquals(childContext.uuid, childContextNode.uuid)
    Assertions.assertEquals(process2.data.id, (parentContextChildren[2] as ProcessTreeNode.Process).loggedProcess.data.id)

    // childContext's children: process3
    val childContextChildren = childContextNode.childrenOf<ProcessTreeNode>()
    Assertions.assertEquals(1, childContextChildren.size)
    Assertions.assertEquals(process3.data.id, (childContextChildren[0] as ProcessTreeNode.Process).loggedProcess.data.id)
  }

  @Test
  fun `tree is rebuilt on search query change`() = runOutputControllerImplTest {
    val pythonProcess = addProcessAndAwait(0, exeParts = listOf("testpython.py"))
    val nodeProcess = addProcessAndAwait(1, exeParts = listOf("testnode.py"))
    val cargoProcess = addProcessAndAwait(2, exeParts = listOf("testcargo.py"))

    val processIdsInTree = {
      controller.treeSectionState.treeRoot.value
        .filterIsInstance<ProcessTreeNode.Process>()
        .map { it.loggedProcess.data.id }
        .toSet()
    }

    // default empty search: all three processes are visible
    waitUntil { processIdsInTree() == setOf(pythonProcess.data.id, nodeProcess.data.id, cargoProcess.data.id) }

    // "python" matches only the python exe
    controller.search("testpython")
    waitUntil { processIdsInTree() == setOf(pythonProcess.data.id) }

    // search is case-insensitive: "NODE" still matches the node exe
    controller.search("TESTNODE")
    waitUntil { processIdsInTree() == setOf(nodeProcess.data.id) }

    // substring match: "estcarg" is a substring of "testcargo" only
    controller.search("estcarg")
    waitUntil { processIdsInTree() == setOf(cargoProcess.data.id) }

    // tree is empty when no matches were found
    controller.search("nothingatall")
    waitUntil { processIdsInTree().isEmpty() }

    // clearing the query brings every process back
    controller.search("")
    waitUntil {
      processIdsInTree() == setOf(pythonProcess.data.id, nodeProcess.data.id, cargoProcess.data.id)
    }
  }

  @Test
  fun `tree hides background processes when SHOW_BACKGROUND_PROCESSES filter is toggled`() = runOutputControllerImplTest {
    val backgroundContext = nonInteractiveTraceContextDto
    val interactiveContext = traceContextDto("interactive context")

    addProcess(0, traceContext = backgroundContext)
    addProcessAndAwait(1, traceContext = interactiveContext)

    val nodeIdsInTree = {
      controller.treeSectionState.treeRoot.value
        .map { it.nodeId }
        .toSet()
    }

    // by default, background processes are hidden
    waitUntil {
      nodeIdsInTree() == setOf(interactiveContext.treeId)
    }

    // enabling the filter makes background processes visible
    controller.treeSectionState.filters[TreeFilter.Item.SHOW_BACKGROUND_PROCESSES] = true
    waitUntil {
      nodeIdsInTree() == setOf(interactiveContext.treeId, ProcessTreeNode.Id.Process(ProcessId(0)))
    }

    // disabling it again hides the background process
    controller.treeSectionState.filters[TreeFilter.Item.SHOW_BACKGROUND_PROCESSES] = false
    waitUntil {
      nodeIdsInTree() == setOf(interactiveContext.treeId)
    }
  }

  @Test
  fun `ExecError event resolves the associated process from loggedProcessId and updates its exit message`() =
    runOutputControllerImplTest(30.seconds) {
      val process = addProcessAndAwait(0)
      // Exited first on purpose: the handler only appends the message to a Done status, never to a Running one.
      process.exit(1)
      waitUntil { process.status.value is ProcessStatus.Done }

      // Red when the id lookup in the ExecError branch is replaced by null — the revert this was checked against.
      val displayed = awaitDisplayExecError {
        sendExecError(
          ExecErrorDto(
            message = "unexpected termination",
            command = "bin/exe",
            reason = ExecErrorReasonDto.UnexpectedTermination(stdout = "", stderr = "boom", exitCode = 1),
            loggedProcessId = process.data.id,
            additionalMessageToUser = "boom happened",
          )
        )
      }

      assertEquals(process.data.id, displayed.associatedProcess?.data?.id)
      val status = process.status.value as ProcessStatus.Done
      assertEquals("boom happened", status.additionalMessageToUser)
    }

  @Test
  fun `ExecError event with an unresolved loggedProcessId reports no associated process`() =
    runOutputControllerImplTest(30.seconds) {
      // A known process is registered on purpose: with none, a fallback to "the latest process" would be
      // invisible. This case guards against that implementation rather than against a revert — there is no
      // line to remove, so it stays green under the revert the case above names.
      addProcessAndAwait(0)

      val unknownProcessIdResult = awaitDisplayExecError {
        sendExecError(
          ExecErrorDto(
            message = "could not start",
            command = "bin/exe",
            reason = ExecErrorReasonDto.CantStart(cantExecProcessError = "no such file"),
            loggedProcessId = ProcessId(999_999),
          )
        )
      }
      assertNull(unknownProcessIdResult.associatedProcess)

      val noProcessIdResult = awaitDisplayExecError {
        sendExecError(
          ExecErrorDto(
            message = "could not start",
            command = "bin/exe",
            reason = ExecErrorReasonDto.CantStart(cantExecProcessError = "no such file"),
            loggedProcessId = null,
          )
        )
      }
      assertNull(noProcessIdResult.associatedProcess)
    }

  /** Each open project has a controller, and an error shows only in the controller whose rule accepts it (PY-94878). */
  @Test
  fun `ExecError event that the controller does not show reports nothing`() =
    runOutputControllerImplTest(30.seconds, showsExecError = { it.command == "shown" }) {
      fun error(command: String) = ExecErrorDto(
        message = "could not start",
        command = command,
        reason = ExecErrorReasonDto.CantStart(cantExecProcessError = "no such file"),
      )

      val displayed = awaitDisplayExecError {
        sendExecError(error("hidden"))
        sendExecError(error("shown"))
      }

      // The controller handles the events in order, so a shown "hidden" error would come first.
      assertEquals("shown", displayed.execErrorDto.command)
    }

  /** Each open project has a controller, and a request to open the tool window acts only in its own project (PY-93151). */
  @Test
  fun `request to open the tool window of another project does nothing`() =
    runOutputControllerImplTest(30.seconds, isOwnProject = { it == OWN_PROJECT }) {
      val otherTrace = traceContextDto("other")
      val ownTrace = traceContextDto("own")
      addProcessAndAwait(0, traceContext = otherTrace)
      val ownProcess = addProcessAndAwait(1, traceContext = ownTrace)

      val displayed = awaitDisplayToolWindow {
        openToolWindow(otherTrace.uuid, OTHER_PROJECT)
        openToolWindow(ownTrace.uuid, OWN_PROJECT)
      }

      // Only the request of the own project emits, so the first event selects its process.
      assertEquals(ownProcess.data.id, displayed.processToSelect?.data?.id)
    }

  companion object {
    val testScope = applicationScope("ProcessOutputControllerImplTestScope")
    val OWN_PROJECT: ProjectId = ProjectId.deserializeFromString("own")
    val OTHER_PROJECT: ProjectId = ProjectId.deserializeFromString("other")

    fun createProcessDto(
      id: Int,
      exeParts: List<String> = listOf("bin", "exe"),
      traceContext: TraceContextUuid? = null,
    ) =
      LoggedProcessDto(
        weight = null,
        traceContextUuid = traceContext,
        pid = null,
        startedAt = Instant.fromEpochMilliseconds(id.toLong()),
        cwd = null,
        exe = ExecutableDto(
          path = exeParts.joinToString("/"),
          parts = exeParts,
        ),
        args = emptyList(),
        env = emptyMap(),
        target = "",
        id = ProcessId(id),
      )

    private class TestContext(
      val controller: ProcessOutputControllerImpl,
      private val eventsFlow: MutableSharedFlow<ProcessOutputEventDto>,
      val clipboardStrings: List<String>,
    ) {
      val LoggedProcess.lastLine
        get() =
          lines.value.lastOrNull()

      suspend fun addProcess(
        id: Int,
        exeParts: List<String> = listOf("bin", "exe"),
        traceContext: TraceContextDto? = null,
        traceHierarchy: List<TraceContextDto> = traceContext?.let { listOf(it) } ?: emptyList(),
      ) {
        emitFeEvent(
          ProcessOutputEventDto.NewProcess(
            loggedProcess = createProcessDto(id, exeParts = exeParts, traceContext = traceContext?.uuid),
            traceHierarchy = traceHierarchy
          )
        )
      }

      suspend fun addProcessAndAwait(
        id: Int,
        exeParts: List<String> = listOf("bin", "exe"),
        traceContext: TraceContextDto? = null,
        traceHierarchy: List<TraceContextDto> = traceContext?.let { listOf(it) } ?: emptyList(),
      ): LoggedProcess {
        addProcess(id, exeParts, traceContext, traceHierarchy)

        lateinit var loggedProcess: LoggedProcess

        waitUntil {
          loggedProcess = loggedProcesses.findLast { it.data.id.value == id } ?: return@waitUntil false

          true
        }

        return loggedProcess
      }

      suspend fun LoggedProcess.addOutLine(text: String) {
        emitFeEvent(
          ProcessOutputEventDto.NewOutputLine(
            processId = data.id,
            outputLine =
              OutputLineDto(
                kind = OutputKindDto.OUT,
                text = text
              )
          )
        )
      }

      suspend fun LoggedProcess.addErrLine(text: String) {
        emitFeEvent(
          ProcessOutputEventDto.NewOutputLine(
            processId = data.id,
            outputLine =
              OutputLineDto(
                kind = OutputKindDto.ERR,
                text = text
              )
          )
        )
      }

      suspend fun LoggedProcess.exit(exitCode: Int, exitedAt: Instant = Instant.fromEpochMilliseconds(0)) {
        emitFeEvent(
          ProcessOutputEventDto.ProcessExit(
            processId = data.id,
            exitedAt = exitedAt,
            exitValue = exitCode
          )
        )
      }

      private suspend fun emitFeEvent(event: ProcessOutputEventDto) {
        testScope.get().async { eventsFlow.emit(event) }.await()
      }

      suspend fun sendExecError(execErrorDto: ExecErrorDto) {
        emitFeEvent(ProcessOutputEventDto.ExecError(execErrorDto))
      }

      /**
       * Subscribes to [ProcessOutputControllerImpl.uiEvents], then runs [sendError] and returns the first [UiEvent.DisplayExecError].
       * `uiEvents` is `MutableSharedFlow()` with no replay: an emit with no subscriber is dropped, not held, so the
       * subscription is awaited through `onSubscription` before anything is sent.
       */
      suspend fun awaitDisplayExecError(sendError: suspend () -> Unit): UiEvent.DisplayExecError = awaitUiEvent(sendError)

      /** [awaitDisplayExecError] for the request to open the tool window. */
      suspend fun awaitDisplayToolWindow(send: suspend () -> Unit): UiEvent.DisplayToolWindow = awaitUiEvent(send)

      suspend inline fun <reified T : UiEvent> awaitUiEvent(noinline send: suspend () -> Unit): T {
        val subscribed = CompletableDeferred<Unit>()
        val received = testScope.get().async {
          // Declared as Flow<UiEvent>; onSubscription exists only on SharedFlow, which the backing field is.
          @Suppress("UNCHECKED_CAST")
          (controller.uiEvents as SharedFlow<UiEvent>)
            .onSubscription { subscribed.complete(Unit) }
            .filterIsInstance<T>()
            .first()
        }

        withTimeout(10.seconds) { subscribed.await() }
        send()
        return withTimeout(10.seconds) { received.await() }
      }

      suspend fun openToolWindow(uuid: TraceContextUuid, projectId: ProjectId) {
        emitFeEvent(ProcessOutputEventDto.OpenToolWindowByTraceUuid(uuid, projectId, openIfNotFound = false))
      }

      private fun List<ProcessTreeNode>.recurse(callback: (ProcessTreeNode) -> Unit) {
        for (node in this) {
          callback(node)
          when (node) {
            is ProcessTreeNode.Context -> {
              node.childrenOf<ProcessTreeNode>().recurse(callback)
            }
            is ProcessTreeNode.Process -> {}
          }
        }
      }

      val loggedProcesses: List<LoggedProcess>
        get() {
          val processes = mutableListOf<LoggedProcess>()

          controller.treeSectionState.treeRoot.value.recurse {
            when (it) {
              is ProcessTreeNode.Process -> {
                processes += it.loggedProcess
              }
              is ProcessTreeNode.Context -> {}
            }
          }

          return processes.reversed()
        }
    }

    private fun runOutputControllerImplTest(
      timeout: Duration = 10.seconds,
      showsExecError: (ExecErrorDto) -> Boolean = { true },
      isOwnProject: (ProjectId) -> Boolean = { true },
      testBody: suspend TestContext.() -> Unit,
    ) {
      timeoutRunBlocking(timeout) {
        val eventsFlow = MutableSharedFlow<ProcessOutputEventDto>(extraBufferCapacity = 1024, replay = 1024)
        val copiedStrings = mutableListOf<String>()
        val controller = ProcessOutputControllerImpl(
          coroutineScope = testScope.get(),
          frontendTopic =
            object : FrontendTopicListener {
              override val events: Flow<ProcessOutputEventDto> = eventsFlow
            },
          iconMappingData =
            object : ProcessOutputIconMappingData {
              override val mapping: Map<ProcessBinaryFileName, ProcessIcon> = emptyMap()
              override val matchers: List<ProcessMatcher> = emptyList()
            },
          usageCollector = {},
          clipboardCopier = { copiedStrings += it },
          showsExecError = showsExecError,
          isOwnProject = isOwnProject,
        )

        TestContext(controller, eventsFlow, copiedStrings).testBody()
      }
    }

    private fun traceContextDto(title: String, parentUuid: TraceContextUuid? = null) =
      TraceContextDto(
        title = title,
        timestamp = 0,
        uuid = TraceContextUuid(UUID.randomUUID().toString()),
        kind = TraceContextKind.INTERACTIVE,
        parentUuid = parentUuid
      )

    private val nonInteractiveTraceContextDto: TraceContextDto =
      TraceContextDto(
        title = "non interactive",
        timestamp = 0,
        uuid = TraceContextUuid("aaa-bbb-ccc"),
        kind = TraceContextKind.NON_INTERACTIVE,
        parentUuid = null,
      )

    private val TraceContextDto.treeId
      get() =
        ProcessTreeNode.Id.Context(uuid)

    private val LoggedProcess.treeId
      get() =
        ProcessTreeNode.Id.Process(data.id)
  }
}