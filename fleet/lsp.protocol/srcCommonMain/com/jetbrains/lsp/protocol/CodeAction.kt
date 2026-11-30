package com.jetbrains.lsp.protocol

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.encoding.decodeStructure
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlin.jvm.JvmInline

interface CodeActionOptions : WorkDoneProgressOptions {
    /**
     * CodeActionKinds that this server may return.
     *
     * The list of kinds may be generic, such as `CodeActionKind.Refactor`,
     * or the server may list out every specific kind they provide.
     */
    val codeActionKinds: List<CodeActionKind>?

    /**
     * The server provides support to resolve additional
     * information for a code action.
     *
     * @since 3.16.0
     */
    val resolveProvider: Boolean?
}

/**
 * @see <a href="https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#codeActionOptions">codeActionOptions (LSP spec)</a>
 */
@Serializable
data class CodeActionRegistrationOptions(
    /**
     * CodeActionKinds that this server may return.
     *
     * The list of kinds may be generic, such as `CodeActionKind.Refactor`,
     * or the server may list out every specific kind they provide.
     */
    override val codeActionKinds: List<CodeActionKind>? = null,

    /**
     * The server provides support to resolve additional
     * information for a code action.
     *
     * @since 3.16.0
     */
    override val resolveProvider: Boolean? = null,
    override val workDoneProgress: Boolean? = null,
    override val documentSelector: DocumentSelector? = null,
) : CodeActionOptions, TextDocumentRegistrationOptions

/**
 * The kind of code action.
 *
 * Kinds are a hierarchical list of identifiers separated by `.`,
 * e.g. `"refactor.extract.function"`.
 *
 * The set of kinds is open and client needs to announce the kinds it supports
 * to the server during initialization.
 *
 * @see <a href="https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#codeActionKind">codeActionKind (LSP spec)</a>
 */
@Serializable
@JvmInline
value class CodeActionKind(val value: String) {
    companion object {
        /**
         * Empty kind.
         */
        val Empty: CodeActionKind = CodeActionKind("")

        /**
         * Base kind for quickfix actions: "quickfix".
         */
        val QuickFix: CodeActionKind = CodeActionKind("quickfix")

        /**
         * Base kind for refactoring actions: "refactor".
         */
        val Refactor: CodeActionKind = CodeActionKind("refactor")

        /**
         * Base kind for refactoring extraction actions: "refactor.extract".
         *
         * Example extract actions:
         *
         * - Extract method
         * - Extract function
         * - Extract variable
         * - Extract interface from class
         * - ...
         */
        val RefactorExtract: CodeActionKind = CodeActionKind("refactor.extract")

        /**
         * Base kind for refactoring inline actions: "refactor.inline".
         *
         * Example inline actions:
         *
         * - Inline function
         * - Inline variable
         * - Inline constant
         * - ...
         */
        val RefactorInline: CodeActionKind = CodeActionKind("refactor.inline")

        /**
         * Base kind for refactoring rewrite actions: "refactor.rewrite".
         *
         * Example rewrite actions:
         *
         * - Convert JavaScript function to class
         * - Add or remove parameter
         * - Encapsulate field
         * - Make method static
         * - Move method to base class
         * - ...
         */
        val RefactorRewrite: CodeActionKind = CodeActionKind("refactor.rewrite")

        /**
         * Base kind for source actions: `source`.
         *
         * Source code actions apply to the entire file.
         */
        val Source: CodeActionKind = CodeActionKind("source")

        /**
         * Base kind for an organize imports source action:
         * `source.organizeImports`.
         */
        val SourceOrganizeImports: CodeActionKind = CodeActionKind("source.organizeImports")

        /**
         * Base kind for a "fix all" source action: `source.fixAll`.
         *
         * "Fix all" actions automatically fix errors that have a clear fix that
         * do not require user input. They should not suppress errors or perform
         * unsafe fixes such as generating new types or classes.
         *
         * @since 3.17.0
         */
        val SourceFixAll: CodeActionKind = CodeActionKind("source.fixAll")
    }

    /**
     * LSP hierarchical kind matching: this kind matches the [requested] kind if it is equal to it
     * or is one of its sub-kinds (e.g. `source.organizeImports` matches `source`).
     *
     * This is the matching semantics clients use when filtering code actions by [CodeActionContext.only].
     * For example, VS Code's "Source Action…" menu requests actions with `only = ["source"]`, which must
     * match providers/actions of kind `source.organizeImports`, `source.fixAll`, etc.
     */
    fun isKindOf(requested: CodeActionKind): Boolean =
        this == requested || value.startsWith(requested.value + ".")
}

/**
 * Parameters for a code action request.
 *
 * @see <a href="https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#codeActionParams">codeActionParams (LSP spec)</a>
 */
@Serializable
data class CodeActionParams(
    /**
     * Params for the CodeActionRequest
     */
    val textDocument: TextDocumentIdentifier,

    /**
     * The range for which the command was invoked.
     */
    val range: Range,

    /**
     * Context carrying additional information.
     */
    val context: CodeActionContext,
    override val workDoneToken: ProgressToken? = null,
    override val partialResultToken: ProgressToken? = null,
) : WorkDoneProgressParams, PartialResultParams {
    fun shouldProvideKind(kind: CodeActionKind): Boolean =
        context.only == null || context.only.any { kind.isKindOf(it) }
}

/**
 * Contains additional diagnostic information about the context in which
 * a code action is run.
 *
 * @see <a href="https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#codeActionContext">codeActionContext (LSP spec)</a>
 */
@Serializable
data class CodeActionContext(
    /**
     * An array of diagnostics known on the client side overlapping the range
     * provided to the `textDocument/codeAction` request. They are provided so
     * that the server knows which errors are currently presented to the user
     * for the given range. There is no guarantee that these accurately reflect
     * the error state of the resource. The primary parameter
     * to compute code actions is the provided range.
     */
    val diagnostics: List<Diagnostic>,

    /**
     * Requested kind of actions to return.
     *
     * Actions not of this kind are filtered out by the client before being
     * shown. So servers can omit computing them.
     */
    val only: List<CodeActionKind>? = null,

    /**
     * The reason why code actions were requested.
     *
     * @since 3.17.0
     */
    val triggerKind: CodeActionTriggerKind? = null
)

/**
 * @see <a href="https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#codeActionTriggerKind">codeActionTriggerKind (LSP spec)</a>
 */
@Serializable(with = CodeActionTriggerKind.Serializer::class)
enum class CodeActionTriggerKind(val value: Int) {
    Invoked(1),
    Automatic(2),

    ;

    class Serializer : EnumAsIntSerializer<CodeActionTriggerKind>(
        serialName = CodeActionTriggerKind::class.simpleName!!,
        serialize = CodeActionTriggerKind::value,
        deserialize = { entries.getOrNull(it - 1) },
        fallback = CodeActionTriggerKind.Invoked,
    )
}

/**
 * A code action represents a change that can be performed in code, e.g., to fix
 * a problem or to refactor code.
 *
 * A CodeAction must set either `edit` and/or a `command`. If both are supplied,
 * the `edit` is applied first, then the `command` is executed.
 *
 * @see <a href="https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#codeAction">codeAction (LSP spec)</a>
 */
@Serializable
data class CodeAction(
    /**
     * A short, human-readable, title for this code action.
     */
    val title: String,

    /**
     * The kind of the code action.
     *
     * Used to filter code actions.
     */
    val kind: CodeActionKind? = null,

    /**
     * The diagnostics that this code action resolves.
     */
    val diagnostics: List<Diagnostic>? = null,

    /**
     * Marks this as a preferred action. Preferred actions are used by the
     * `auto fix` command and can be targeted by keybindings.
     *
     * A quick fix should be marked preferred if it properly addresses the
     * underlying error. A refactoring should be marked preferred if it is the
     * most reasonable choice of actions to take.
     *
     * @since 3.15.0
     */
    val isPreferred: Boolean? = null,

    /**
     * Marks that the code action cannot currently be applied.
     *
     * Clients should follow the following guidelines regarding disabled code
     * actions:
     *
     * - Disabled code actions are not shown in automatic lightbulbs code
     *   action menus.
     *
     * - Disabled actions are shown as faded out in the code action menu when
     *   the user requests a more specific type of code action, such as
     *   refactorings.
     *
     * - If the user has a keybinding that auto-applies a code action and only
     *   a disabled code action is returned, the client should show the user
     *   an error message with `reason` in the editor.
     *
     * @since 3.16.0
     */
    val disabled: Disabled? = null,

    /**
     * The workspace edit this code action performs.
     */
    val edit: WorkspaceEdit? = null,

    /**
     * A command this code action executes. If a code action
     * provides an edit and a command, first the edit is
     * executed and then the command.
     */
    val command: Command? = null,

    /**
     * A data entry field that is preserved on a code action between
     * a `textDocument/codeAction` and a `codeAction/resolve` request.
     *
     * @since 3.16.0
     */
    val data: JsonElement? = null
) {
    /**
     * Returns true if this action has a requested kind
     */
    fun isKindOf(requested: CodeActionKind): Boolean {
        val myKind = kind ?: return false
        return myKind.isKindOf(requested)
    }

    /**
     * Represents a disabled state for a CodeAction with a reason.
     */
    @Serializable
    data class Disabled(
        /**
         * Human-readable description of why the code action is currently disabled.
         *
         * This is displayed in the code actions UI.
         */
        val reason: String
    )
}

@Serializable(with = CommandOrCodeAction.Serializer::class)
sealed interface CommandOrCodeAction {
    @Serializable
    @JvmInline
    value class Command(val command: com.jetbrains.lsp.protocol.Command) : CommandOrCodeAction

    @Serializable
    @JvmInline
    value class CodeAction(val codeAction: com.jetbrains.lsp.protocol.CodeAction) : CommandOrCodeAction

    /**
     * Streams the object with no tree, with the members of both variants: a `command` member that is a string makes a
     * [Command], as the tree way did, anything else a [CodeAction]. `command` is read as a [JsonElement] (the variant is
     * known only at the end) and decoded as the [com.jetbrains.lsp.protocol.Command] of a code action from it. Encode
     * writes the variant with its own serializer.
     */
    class Serializer : KSerializer<CommandOrCodeAction> {
        private val diagnosticsSerializer = ListSerializer(Diagnostic.serializer()).nullable
        private val argumentsSerializer = ListSerializer(JsonElement.serializer()).nullable

        override val descriptor: SerialDescriptor = unionDescriptor("CommandOrCodeAction")

        /** Every member optional and nullable: a member of one variant is absent from the other, and `null` is not skipped. */
        private val merged: SerialDescriptor = buildClassSerialDescriptor("com.jetbrains.lsp.protocol.CommandOrCodeActionMerged") {
            annotations = ignoreUnknownKeys
            element("title", String.serializer().nullable.descriptor, isOptional = true)
            element("kind", CodeActionKind.serializer().nullable.descriptor, isOptional = true)
            element("diagnostics", diagnosticsSerializer.descriptor, isOptional = true)
            element("isPreferred", Boolean.serializer().nullable.descriptor, isOptional = true)
            element("disabled", com.jetbrains.lsp.protocol.CodeAction.Disabled.serializer().nullable.descriptor, isOptional = true)
            element("edit", WorkspaceEdit.serializer().nullable.descriptor, isOptional = true)
            element("command", JsonElement.serializer().nullable.descriptor, isOptional = true)
            element("data", JsonElement.serializer().nullable.descriptor, isOptional = true)
            element("arguments", argumentsSerializer.descriptor, isOptional = true)
        }

        override fun serialize(encoder: Encoder, value: CommandOrCodeAction) {
            when (value) {
                is Command -> encoder.encodeSerializableValue(Command.serializer(), value)
                is CodeAction -> encoder.encodeSerializableValue(CodeAction.serializer(), value)
            }
        }

        override fun deserialize(decoder: Decoder): CommandOrCodeAction {
            require(decoder is JsonDecoder) { "CommandOrCodeAction can only be deserialized from JSON" }
            var title: String? = null
            var kind: CodeActionKind? = null
            var diagnostics: List<Diagnostic>? = null
            var isPreferred: Boolean? = null
            var disabled: com.jetbrains.lsp.protocol.CodeAction.Disabled? = null
            var edit: WorkspaceEdit? = null
            var command: JsonElement? = null
            var data: JsonElement? = null
            var arguments: List<JsonElement>? = null
            decoder.decodeStructure(merged) {
                while (true) {
                    when (val index = decodeElementIndex(merged)) {
                        TITLE -> title = decodeNullableSerializableElement(merged, index, String.serializer())
                        KIND -> kind = decodeNullableSerializableElement(merged, index, CodeActionKind.serializer())
                        DIAGNOSTICS -> diagnostics = decodeSerializableElement(merged, index, diagnosticsSerializer)
                        IS_PREFERRED -> isPreferred = decodeNullableSerializableElement(merged, index, Boolean.serializer())
                        DISABLED -> disabled = decodeNullableSerializableElement(merged, index, com.jetbrains.lsp.protocol.CodeAction.Disabled.serializer())
                        EDIT -> edit = decodeNullableSerializableElement(merged, index, WorkspaceEdit.serializer())
                        COMMAND -> command = decodeNullableSerializableElement(merged, index, JsonElement.serializer())
                        DATA -> data = decodeNullableSerializableElement(merged, index, JsonElement.serializer())
                        ARGUMENTS -> arguments = decodeSerializableElement(merged, index, argumentsSerializer)
                        CompositeDecoder.DECODE_DONE -> break
                        else -> throw SerializationException("Unexpected index $index")
                    }
                }
            }
            // copies: the decode lambda wrote the vars, so they do not smart cast
            val name = title
            val member = command
            if (member is JsonPrimitive && member.isString) {
                if (name == null) throw missingFields(com.jetbrains.lsp.protocol.Command.serializer().descriptor, "title" to null)
                return Command(com.jetbrains.lsp.protocol.Command(title = name, command = member.content, arguments = arguments))
            }
            if (name == null) throw missingFields(com.jetbrains.lsp.protocol.CodeAction.serializer().descriptor, "title" to null)
            val codeActionCommand = member?.let { decoder.json.decodeFromJsonElement(com.jetbrains.lsp.protocol.Command.serializer(), it) }
            return CodeAction(com.jetbrains.lsp.protocol.CodeAction(title = name, kind = kind, diagnostics = diagnostics,
                                                                    isPreferred = isPreferred, disabled = disabled, edit = edit,
                                                                    command = codeActionCommand, data = data))
        }

        private companion object {
            const val TITLE = 0
            const val KIND = 1
            const val DIAGNOSTICS = 2
            const val IS_PREFERRED = 3
            const val DISABLED = 4
            const val EDIT = 5
            const val COMMAND = 6
            const val DATA = 7
            const val ARGUMENTS = 8
        }
    }
}

object CodeActions {
  /**
   * @see <a href="https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_codeAction">textDocument/codeAction (LSP spec)</a>
   */
  val CodeActionRequest: RequestType<CodeActionParams, List<CommandOrCodeAction>?, Unit> = RequestType(
    method = "textDocument/codeAction",
    paramsSerializer = CodeActionParams.serializer(),
    resultSerializer = ListSerializer(elementSerializer = CommandOrCodeAction.serializer()).nullable,
    errorSerializer = Unit.serializer(),
  )

  /**
   * @see <a href="https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_codeAction">textDocument/codeAction (LSP spec)</a>
   */
  val ResolveCodeAction: RequestType<CodeAction, CodeAction, Unit> = RequestType(
    method = "codeAction/resolve",
    paramsSerializer = CodeAction.serializer(),
    resultSerializer = CodeAction.serializer(),
    errorSerializer = Unit.serializer(),
  )
}
