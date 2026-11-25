package com.intellij.mcpserver.elicitation

import com.intellij.concurrency.IntelliJContextElement
import com.intellij.lang.Language
import com.intellij.mcpserver.McpExpectedError
import com.intellij.mcpserver.projectOrNull
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import io.modelcontextprotocol.kotlin.sdk.server.ServerSession
import io.modelcontextprotocol.kotlin.sdk.shared.RequestOptions
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.serializer
import org.jetbrains.annotations.ApiStatus
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Returns the applicable [McpElicitationProvider] for the current session, or `null`. An in-process call gets the
 * provider of its caller first, see [McpCallerElicitationElement].
 */
suspend fun elicitationProvider(): McpElicitationProvider? {
  val context = currentCoroutineContext()
  context[McpCallerElicitationElement]?.let { return it.provider }
  val kind = context[McpSessionElement]?.elicitationKind ?: return null
  return McpElicitationProvider.EP.extensionList.firstOrNull { it.isApplicable(kind) }
}

/** Returns true if elicitation is supported for the current session. */
@ApiStatus.Internal
suspend fun currentClientSupportsElicitation(): Boolean =
  currentCoroutineContext()[McpSessionElement]?.session?.clientCapabilities?.elicitation != null

/**
 * Strategy for satisfying an elicitation request for a given [McpElicitationKind].
 *
 * Implementations are contributed via [EP] and selected by [elicitationProvider] using
 * [isApplicable]. The built-in [McpElicitationCliProvider] handles CLI sessions over the MCP
 * transport; other environments (e.g. in-IDE AI chat with custom UI) can contribute their own.
 */
interface McpElicitationProvider {

  /** True if this provider can serve elicitation for a session of the given [kind]. */
  fun isApplicable(kind: McpElicitationKind): Boolean

  /**
   * Presents [form] to the user and decodes the accepted content via [deserializer].
   * Returns `null` if this provider cannot serve the current call (caller then falls back).
   */
  suspend fun <T> requestElicitation(
    form: ElicitationForm,
    deserializer: DeserializationStrategy<T>,
  ): ElicitationResult<T>?

  companion object {
    val EP: ExtensionPointName<McpElicitationProvider> =
      ExtensionPointName.create("com.intellij.mcpServer.elicitationProvider")
  }

}

suspend inline fun <reified T> McpElicitationProvider.requestElicitation(
  noinline block: ElicitationFormBuilder.() -> Unit,
): ElicitationResult<T>? =
  requestElicitation(buildElicitationForm(block), serializer<T>())

/**
 * Base for providers that answer elicitation over the MCP transport: sends a real `elicitation/create`
 * request to the client over the current session's [ServerSession] (read from the coroutine context via
 * [McpSessionElement]), maps the [ElicitationForm] to the SDK's `RequestedSchema`, and decodes the
 * `ElicitResult` into a typed [ElicitationResult].
 *
 * Returns `null` when there is no current session or the client did not advertise the elicitation
 * capability, so the caller can fall back.
 *
 * Subclasses differ only in [isApplicable] and in the [renderer] that encodes the message body.
 */
abstract class McpTransportElicitationProvider : McpElicitationProvider {

  /** Encoding of the message body, chosen for what this provider's clients can render. */
  protected abstract val renderer: ElicitationFormRenderer

  override suspend fun <T> requestElicitation(
    form: ElicitationForm,
    deserializer: DeserializationStrategy<T>,
  ): ElicitationResult<T>? {
    val session = currentCoroutineContext()[McpSessionElement]?.session ?: return null
    // checking client capabilities (it's not related to CLI/no-CLI checks)
    if (session.clientCapabilities?.elicitation == null) return null
    // Code highlighting and styling are safe only in the read-only message.
    val message = renderer.render(form.messageParts, currentProjectOrNull())
    return session
      .createElicitation(message, form.toRequestedSchema(), RequestOptions(timeout = elicitationTimeout()))
      .toElicitationResult(deserializer)
  }
}

/** How long to wait for the answer of the user. After it, the request fails with the SDK timeout error. */
private fun elicitationTimeout(): Duration = Registry.intValue("mcp.server.elicitation.timeout.seconds").seconds

/**
 * The project a highlighting [ElicitationFormRenderer] may want, or `null`.
 *
 * [projectOrNull] throws when several projects are open and the call named none. That must not abort a
 * consent prompt: the project is optional to every renderer here, so an unresolved one degrades to
 * unhighlighted code rather than a failed tool call.
 */
private suspend fun currentProjectOrNull(): Project? =
  runCatching { currentCoroutineContext().projectOrNull }.getOrNull()

/**
 * An elicitation request: ordered [messageParts] shown to the user plus the [fields] to fill in.
 * Build it with [buildElicitationForm].
 */
@ConsistentCopyVisibility
data class ElicitationForm internal constructor(
  val messageParts: List<ElicitationMessagePart>,
  val fields: List<ElicitationField>,
)

/**
 * One segment of an [ElicitationForm] message. The provider renders the parts in order and joins them
 * with no separator (line breaks live inside [Text]). Each session kind renders its own way (the CLI
 * provider emits Markdown or ANSI, depending on the client). Not serialized.
 */
sealed interface ElicitationMessagePart {
  val text: String

  /** Plain text, shown as is. Put newlines here. */
  data class Text(override val text: String) : ElicitationMessagePart

  /** Source code, syntax-highlighted for [language]. */
  data class Code(override val text: String, val language: Language) : ElicitationMessagePart

  /** Styled text: font [styles] and an optional [color]. */
  data class Styled(
    override val text: String,
    val styles: Set<FontStyle> = emptySet(),
    val color: TextColor? = null,
  ) : ElicitationMessagePart

  /** Font style for a [Styled] segment. */
  enum class FontStyle { BOLD, ITALIC, UNDERLINE }

  /**
   * Color for a [Styled] segment, named after the basic terminal colors. The renderer maps each color
   * to its concrete output; the terminal picks the real shade, so it follows the terminal theme.
   * Names show intent, not an exact color.
   */
  enum class TextColor { RED, GREEN, YELLOW }
}

/**
 * One field in an [ElicitationForm]. Each concrete variant maps to a primitive MCP
 * elicitation schema type (string, number, integer, boolean, enum). Created via the
 * builder DSL, not directly.
 */
sealed interface ElicitationField {
  val name: String
  val title: String?
  val description: String?
  val required: Boolean
}

/**
 * Outcome of an elicitation request. [T] is the type the accepted form content is
 * decoded into and must be `@Serializable`.
 */
sealed interface ElicitationResult<out T> {
  /** User submitted the form; [value] holds the decoded content. */
  data class Accept<T>(val value: T) : ElicitationResult<T>

  /** User explicitly declined the request. */
  data object Decline : ElicitationResult<Nothing>

  /** User dismissed the request without choosing. */
  data object Cancel : ElicitationResult<Nothing>
}

/**
 * Whether a session may receive MCP elicitation, fixed at session creation.
 *
 * - [CLI] — terminal / external clients: a real `elicitation/create` request is sent.
 * - [IDE] — in-IDE agents (AI chat, ACP, qodana, embedded): no elicitation UI yet, so callers fall back.
 */
enum class McpElicitationKind {
  CLI,
  IDE,
}

/**
 * Carries the current MCP session's [session] and [elicitationKind] in the coroutine context
 * for the duration of a tool call. Installed by the MCP session handler.
 * Read by [elicitationProvider] (for [elicitationKind]) and [McpElicitationCliProvider] (for [session]).
 * Internal: keeps the SDK [ServerSession] type out of the public API.
 */
internal class McpSessionElement(
  val session: ServerSession,
  val elicitationKind: McpElicitationKind,
) : AbstractCoroutineContextElement(McpSessionElement) {
  companion object Key : CoroutineContext.Key<McpSessionElement>
}

/**
 * Carries the [provider] of the caller of an in-process tool call, see `McpServerService.callTool`. [elicitationProvider]
 * returns [provider] for each elicitation of the call, also for a tool that the router tool dispatches.
 */
internal class McpCallerElicitationElement(
  val provider: McpElicitationProvider,
) : AbstractCoroutineContextElement(McpCallerElicitationElement), IntelliJContextElement {
  companion object Key : CoroutineContext.Key<McpCallerElicitationElement>
}

/**
 * The provider of an in-process call whose caller asks no user. Each request fails the call with [McpExpectedError], so
 * the tool neither waits for an answer nor opens its IDE dialog.
 */
internal object McpRefusedElicitationProvider : McpElicitationProvider {
  override fun isApplicable(kind: McpElicitationKind): Boolean = false

  override suspend fun <T> requestElicitation(form: ElicitationForm, deserializer: DeserializationStrategy<T>): ElicitationResult<T> =
    throw McpExpectedError("This step asks the user, and the caller of this tool asks no user. Ask the user to do this step in the IDE.")
}
