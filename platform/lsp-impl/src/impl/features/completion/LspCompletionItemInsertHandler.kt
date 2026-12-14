package com.intellij.platform.lsp.impl.features.completion

import com.intellij.codeInsight.completion.InsertHandler
import com.intellij.codeInsight.completion.InsertionContext
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementDecorator
import com.intellij.openapi.util.TextRange
import com.intellij.platform.lsp.api.customization.LspCommandsSupport
import com.intellij.platform.lsp.impl.LspClientImpl
import com.intellij.platform.lsp.util.Lsp4jService
import com.intellij.platform.lsp.util.applyTextEdits
import com.intellij.platform.lsp.util.getLsp4jPosition
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageEditorUtil
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.InsertTextFormat
import org.eclipse.lsp4j.Position

internal object LspCompletionItemInsertHandler : InsertHandler<LookupElement> {
  override fun handleInsert(context: InsertionContext, lookupElement: LookupElement) {
    handleAdditionalTextEdits(context, lookupElement)
    (lookupElement as? LookupElementDecorator<*>)?.delegate?.handleInsert(context)
    handleSnippetFormat(context, lookupElement)
    lookupElement.lsp4jCompletionItem?.command?.let { command ->
      val lspClient = lookupElement.lspClient
      val lspCommandsSupport = lspClient?.descriptor?.lspCustomization?.commandsCustomizer as? LspCommandsSupport
      lspCommandsSupport?.executeCommand(lspClient, context.file.virtualFile, command)
    }
  }

  private fun handleAdditionalTextEdits(context: InsertionContext, lookupElement: LookupElement) {
    val edits = lookupElement.lsp4jCompletionItem?.additionalTextEdits ?: return
    // With more than one caret, the platform calls this handler once for each caret, from the first caret in the document.
    // The edits apply once, at the first caret. Before its lookup string, the document has the text of the request.
    val caretModel = InjectedLanguageEditorUtil.getTopLevelEditor(context.editor).caretModel
    val hasMoreCarets = caretModel.caretCount > 1
    if (hasMoreCarets && caretModel.currentCaret != caretModel.allCarets.first()) return
    val mainEditRange = lookupElement.lsp4jCompletionItem?.textEdit?.map({ it.range }, { it.insert })
    val lookupStartPosition = getLsp4jPosition(context.document, context.startOffset)
    val mainEditStart = mainEditRange?.start ?: lookupStartPosition
    // The main edit belongs to the caret of the request, which can come after the first caret.
    val startPosition = if (hasMoreCarets && isBefore(lookupStartPosition, mainEditStart)) lookupStartPosition else mainEditStart

    // Full handling of additionalTextEdits is complicated
    // because we need to agree offsets returned by the language servers with the built-in IJ Platform completion.
    // For now, it's straightforward to apply offsets that come before the main textEdit offset, since they are not affected by the above.
    edits.filter { edit ->
      edit.range.start.line < startPosition.line ||
      (edit.range.start.line == startPosition.line && edit.range.start.character <= startPosition.character)
    }.let {
      applyTextEdits(context.document, it)
    }
  }

  private fun isBefore(position: Position, other: Position): Boolean =
    position.line < other.line || position.line == other.line && position.character < other.character

  private fun handleSnippetFormat(context: InsertionContext, lookupElement: LookupElement) {
    if (lookupElement.lsp4jCompletionItem?.insertTextFormat != InsertTextFormat.Snippet) return

    Lsp4jService.getInstance().startSnippet(context.editor, TextRange(context.startOffset, context.tailOffset), lookupElement.lookupString)
  }
}

private val LookupElement.lsp4jCompletionItem: CompletionItem?
  get() = (this.`object` as? LspCompletionObject)?.completionItem
          ?: this.`object` as? CompletionItem // for SnippetParsingTest

private val LookupElement.lspClient: LspClientImpl?
  get() = (this.`object` as? LspCompletionObject)?.lspClient
