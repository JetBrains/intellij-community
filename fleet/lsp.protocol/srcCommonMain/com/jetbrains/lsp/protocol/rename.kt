package com.jetbrains.lsp.protocol

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonContentPolymorphicSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlin.jvm.JvmInline

@Serializable
data class PrepareRenameParams(
    override val textDocument: TextDocumentIdentifier,
    override val position: Position,
    override val workDoneToken: ProgressToken? = null,
) : TextDocumentPositionParams, WorkDoneProgressParams

@Serializable(with = PrepareRenameResult.Serializer::class)
sealed interface PrepareRenameResult {
    @Serializable
    @JvmInline
    value class Range(val value: com.jetbrains.lsp.protocol.Range) : PrepareRenameResult

    @Serializable
    data class Labeled(
        val range: com.jetbrains.lsp.protocol.Range,
        val placeholder: String,
    ) : PrepareRenameResult

    @Serializable
    data class Default(val defaultBehavior: Boolean) : PrepareRenameResult

    class Serializer : JsonContentPolymorphicSerializer<PrepareRenameResult>(PrepareRenameResult::class) {
        override fun selectDeserializer(element: JsonElement): DeserializationStrategy<PrepareRenameResult> {
            return when (element) {
                is JsonObject -> when {
                    element.containsKey("range") -> Labeled.serializer()
                    element.containsKey("defaultBehavior") -> Default.serializer()
                    else -> Range.serializer()
                }
                else -> throw SerializationException("Expected either a Range, labeled Range or the default behavior object.")
            }
        }
    }
}

@Serializable
data class RenameParams(
    /**
     * The text document.
     */
    override val textDocument: TextDocumentIdentifier,

    /**
     * The position inside the text document.
     */
    override val position: Position,

    /**
     * The new name of the symbol. If the given name is not valid the
     * request must return a [ResponseError](#ResponseError) with an
     * appropriate message set.
     */
    val newName: String,

    /**
     * An optional token that a server can use to report work done progress.
     */
    override val workDoneToken: ProgressToken? = null,

    /**
     * JetBrains extension: sent only by a client that declares `capabilities.experimental.inlineRename: true`.
     * Other clients never send it. With it, an empty [newName] asks the server for its form of the new name and the search options.
     */
    val intellij: RenameParamsIntellij? = null,
) : TextDocumentPositionParams, WorkDoneProgressParams

/**
 * JetBrains extension of [RenameParams]: the rename options that the user chose in the client.
 */
@Serializable
data class RenameParamsIntellij(
    /** Whether the rename also changes the name in comments and strings. Null: the server asks. */
    val searchInComments: Boolean? = null,
    /** Whether the rename also changes the text occurrences of the name. Null: the server asks. */
    val searchTextOccurrences: Boolean? = null,
    /** The name that the form shows first when the new name is empty, such as the name that the user typed inline. Null: the old name. */
    val nameInForm: String? = null,
)

val PrepareRenameRequestType: RequestType<PrepareRenameParams, PrepareRenameResult?, Unit> =
    RequestType("textDocument/prepareRename", PrepareRenameParams.serializer(), PrepareRenameResult.serializer().nullable, Unit.serializer())

val RenameRequestType: RequestType<RenameParams, WorkspaceEdit?, Unit> =
    RequestType("textDocument/rename", RenameParams.serializer(), WorkspaceEdit.serializer().nullable, Unit.serializer())