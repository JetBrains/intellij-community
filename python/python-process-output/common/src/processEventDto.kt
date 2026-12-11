package com.intellij.python.processOutput.common

import com.intellij.openapi.components.Service
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.project.ProjectId
import com.intellij.platform.rpc.topics.ApplicationRemoteTopic
import com.intellij.platform.rpc.topics.ApplicationRemoteTopicListener
import com.intellij.platform.rpc.topics.sendToClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.Channel.Factory.UNLIMITED
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.util.UUID
import kotlin.time.Instant

@ApiStatus.Internal
@Serializable
enum class TraceContextKind {
  NON_INTERACTIVE,
  INTERACTIVE,
}

@ApiStatus.Internal
@Serializable
@JvmInline
value class TraceContextUuid(val value: String)

@ApiStatus.Internal
@Serializable
data class TraceContextDto(
  val title: @Nls String,
  val timestamp: Long,
  val uuid: TraceContextUuid,
  val kind: TraceContextKind,
  val parentUuid: TraceContextUuid?,
)

@ApiStatus.Internal
@Serializable
data class ExecutableDto(
  val path: String,
  val parts: List<String>,
)

@ApiStatus.Internal
@Serializable
enum class ProcessWeightDto {
  LIGHT,
  MEDIUM,
  HEAVY
}

@JvmInline
@Serializable
value class ProcessId(val value: Int)

@ApiStatus.Internal
@Serializable
data class LoggedProcessDto(
  val weight: ProcessWeightDto?,
  val traceContextUuid: TraceContextUuid?,
  val pid: Long?,
  val startedAt: Instant,
  val cwd: String?,
  val exe: ExecutableDto,
  val args: List<String>,
  val env: Map<String, String>,
  val target: String,
  val id: ProcessId,
)

@ApiStatus.Internal
@Serializable
enum class OutputKindDto {
  OUT,
  ERR,
}

@ApiStatus.Internal
@Serializable
data class OutputLineDto(
  val kind: OutputKindDto,
  val text: String,
)

@ApiStatus.Internal
@Serializable
data class ExecErrorDto(
  val message: @NlsSafe String,
  val command: String,
  val reason: ExecErrorReasonDto,
  val loggedProcessId: ProcessId? = null,
  val additionalMessageToUser: @NlsContexts.DialogTitle String? = null,
  /** The project that shows the error, or `null` when the sender knows none, see [isOf]. */
  val projectId: ProjectId? = null,
)

@ApiStatus.Internal
@Serializable
sealed interface ExecErrorReasonDto {
  @Serializable
  data class CantStart(val cantExecProcessError: String) : ExecErrorReasonDto

  @Serializable
  data class UnexpectedTermination(val stdout: String, val stderr: String, val exitCode: Int) : ExecErrorReasonDto

  @Serializable
  data object Timeout : ExecErrorReasonDto
}

@ApiStatus.Internal
@Serializable
sealed interface ProcessOutputEventDto {
  @Serializable
  data class NewProcess(val loggedProcess: LoggedProcessDto, val traceHierarchy: List<TraceContextDto>) : ProcessOutputEventDto

  @Serializable
  data class NewOutputLine(val processId: ProcessId, val outputLine: OutputLineDto) : ProcessOutputEventDto

  @Serializable
  data class ProcessExit(val processId: ProcessId, val exitedAt: Instant, val exitValue: Int) : ProcessOutputEventDto

  @Serializable
  data class ExecError(val execErrorDto: ExecErrorDto) : ProcessOutputEventDto

  /** Opens the tool window of the project [projectId] and selects the process of the trace [uuid]. */
  @Serializable
  data class OpenToolWindowByTraceUuid(val uuid: TraceContextUuid, val projectId: ProjectId, val openIfNotFound: Boolean) : ProcessOutputEventDto
}

private val PROCESS_OUTPUT_TOPIC: ApplicationRemoteTopic<ProcessOutputEventDto> =
  ApplicationRemoteTopic("PythonProcessOutputTopic", ProcessOutputEventDto.serializer())

@ApiStatus.Internal
interface ProcessOutputTopicSender {
  fun sendNewProcessEvent(loggedProcessDto: LoggedProcessDto, traceHierarchy: List<TraceContextDto>)
  fun sendNewOutputLineEvent(processId: ProcessId, outputLine: OutputLineDto)
  fun sendProcessExitEvent(processId: ProcessId, exitedAt: Instant, exitValue: Int)
  fun sendExecErrorEvent(execErrorDto: ExecErrorDto)
  fun sendOpenToolWindowByTraceUuidEvent(uuid: UUID, projectId: ProjectId, openIfNotFound: Boolean = false)
  fun sendOpenToolWindowByTraceUuidEvent(uuid: String, projectId: ProjectId, openIfNotFound: Boolean = false)
}

@ApiStatus.Internal
object ProcessOutputTopic : ProcessOutputTopicSender {
  override fun sendNewProcessEvent(loggedProcessDto: LoggedProcessDto, traceHierarchy: List<TraceContextDto>) {
    PROCESS_OUTPUT_TOPIC.sendToClient(ProcessOutputEventDto.NewProcess(loggedProcessDto, traceHierarchy))
  }

  override fun sendNewOutputLineEvent(processId: ProcessId, outputLine: OutputLineDto) {
    PROCESS_OUTPUT_TOPIC.sendToClient(ProcessOutputEventDto.NewOutputLine(processId, outputLine))
  }

  override fun sendProcessExitEvent(processId: ProcessId, exitedAt: Instant, exitValue: Int) {
    PROCESS_OUTPUT_TOPIC.sendToClient(ProcessOutputEventDto.ProcessExit(processId, exitedAt, exitValue))
  }

  override fun sendExecErrorEvent(execErrorDto: ExecErrorDto) {
    PROCESS_OUTPUT_TOPIC.sendToClient(ProcessOutputEventDto.ExecError(execErrorDto))
  }

  override fun sendOpenToolWindowByTraceUuidEvent(uuid: UUID, projectId: ProjectId, openIfNotFound: Boolean) {
    sendOpenToolWindowByTraceUuidEvent(uuid.toString(), projectId, openIfNotFound)
  }

  override fun sendOpenToolWindowByTraceUuidEvent(uuid: String, projectId: ProjectId, openIfNotFound: Boolean) {
    PROCESS_OUTPUT_TOPIC.sendToClient(
      ProcessOutputEventDto.OpenToolWindowByTraceUuid(
        TraceContextUuid(uuid),
        projectId,
        openIfNotFound,
      )
    )
  }
}

internal class ProcessOutputTopicListener : ApplicationRemoteTopicListener<ProcessOutputEventDto> {
  override val topic: ApplicationRemoteTopic<ProcessOutputEventDto> = PROCESS_OUTPUT_TOPIC

  override fun handleEvent(event: ProcessOutputEventDto) {
    eventsChannel.trySend(event)
  }
}

private val eventsChannel = Channel<ProcessOutputEventDto>(capacity = UNLIMITED)

@ApiStatus.Internal
interface FrontendTopicListener {
  val events: Flow<ProcessOutputEventDto>
}

@ApiStatus.Internal
@Service
class FrontendTopicService(coroutineScope: CoroutineScope) : FrontendTopicListener {
  override val events: Flow<ProcessOutputEventDto> =
    eventsChannel.receiveAsFlow().shareIn(coroutineScope, SharingStarted.Eagerly)
}
