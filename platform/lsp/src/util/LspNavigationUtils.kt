// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.util

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorOpenRequest
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.platform.lsp.api.LspBundle
import com.intellij.platform.lsp.api.LspClient
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.awt.RelativePoint
import com.intellij.util.IconUtil
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.eclipse.lsp4j.Location
import org.jetbrains.annotations.Nls
import java.awt.event.MouseEvent
import javax.swing.JList

/**
 * Navigates to a single LSP location or shows a popup if there are multiple locations.
 *
 * @param client The LSP server instance
 * @param locations The list of locations to navigate to
 * @param title The title for the popup if multiple locations exist (e.g., "References", "Implementations")
 * @param mouseEvent Mouse event for popup positioning
 */
@RequiresEdt
fun navigateOrShowPopup(client: LspClient, locations: List<Location>, @Nls title: String, mouseEvent: MouseEvent?) {
  when {
    locations.isEmpty() -> return
    locations.size == 1 -> navigateToLocation(client, locations.first())
    else -> showLspNavigationPopup(client, locations, title, mouseEvent)
  }
}

/**
 * Opens [location] of [client] in an editor and focuses it.
 *
 * The target file is the one that [LspClient.findTargetFile] finds, as Go to Declaration does.
 * So a library class with text from the server (`jar:`, `jrt:` URIs) opens too.
 * A modal progress waits for the text of such a file.
 */
@RequiresEdt
fun navigateToLocation(client: LspClient, location: Location) {
  val file = findTargetFiles(client, listOf(location))[location.uri] ?: return
  openLocation(client, file, location)
}

private fun openLocation(client: LspClient, file: VirtualFile, location: Location) {
  val descriptor = OpenFileDescriptor(client.project, file, location.range.start.line, location.range.start.character)
  val fileEditorManager = FileEditorManager.getInstance(client.project)
  fileEditorManager.requestOpenTextEditor(descriptor, FileEditorOpenRequest.fromDescriptor(descriptor)
    .withRequestFocus(true))
}

/**
 * The target files of [locations] by URI, as [LspClient.findTargetFile] finds them.
 * The function requests the files of different URIs in parallel, under one modal progress.
 * A URI without a target file has no entry.
 */
private fun findTargetFiles(client: LspClient, locations: List<Location>): Map<String, VirtualFile> {
  val uris = locations.mapTo(LinkedHashSet()) { it.uri }
  return runWithModalProgressBlocking(client.project, LspBundle.message("lsp.navigation.progress.title")) {
    withContext(Dispatchers.IO) {
      coroutineScope {
        uris.map { uri -> async { client.findTargetFile(uri)?.let { uri to it } } }.awaitAll()
      }
    }
  }.filterNotNull().toMap()
}

/**
 * Creates and shows a popup for LSP locations (references, implementations, etc.).
 * Automatically resolves file content and handles navigation.
 * The target files are the ones that [LspClient.findTargetFile] finds, so the rows of library targets (`jar:`, `jrt:` URIs)
 * show the text from the server. A modal progress waits for these files before the popup shows.
 *
 * Consider using [navigateOrShowPopup] instead if you want to navigate directly when there's only one location.
 */
@RequiresEdt
fun showLspNavigationPopup(client: LspClient, locations: List<Location>, @Nls title: String, mouseEvent: MouseEvent?) {
  if (locations.isEmpty()) return

  val project = client.project
  val editor = FileEditorManager.getInstance(project).selectedTextEditor ?: return
  val files = findTargetFiles(client, locations)

  JBPopupFactory.getInstance().createPopupChooserBuilder(locations)
    .setTitle(title)
    .setRenderer(object : ColoredListCellRenderer<Location>() {
      @Suppress("HardCodedStringLiteral")
      override fun customizeCellRenderer(
        list: JList<out Location>,
        value: Location,
        index: Int,
        selected: Boolean,
        hasFocus: Boolean,
      ) {
        val file = files[value.uri]
        if (file == null) {
          append(value.uri, SimpleTextAttributes.GRAYED_ATTRIBUTES)
          return
        }
        icon = IconUtil.getIcon(file, 0, client.project)

        val document = runReadActionBlocking {
          FileDocumentManager.getInstance().getDocument(file)
        }
        val range = value.range

        // Handle case where file exists but content/range is invalid
        if (document == null || range.start.line < 0 || range.start.line >= document.lineCount) {
          append(" ${file.name}:${range.start.line + 1}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
          return
        }

        val lineStart = document.getLineStartOffset(range.start.line)
        val lineEnd = document.getLineEndOffset(range.start.line)
        val lineText = document.getText(TextRange(lineStart, lineEnd)).trim()

        val matchStart = range.start.character.coerceIn(0, lineText.length)
        val matchEnd = range.end.character.coerceIn(matchStart, lineText.length)

        val isSingleLine = range.start.line == range.end.line
        val isPartialLine = isSingleLine && (matchStart > 0 || matchEnd < lineText.length)
        val shouldHighlight = isPartialLine && matchStart < matchEnd

        if (shouldHighlight) {
          append(lineText.substring(0, matchStart))
          append(lineText.substring(matchStart, matchEnd), SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
          append(lineText.substring(matchEnd))
        }
        else {
          append(lineText)
          if (!isSingleLine) {
            val additionalLines = range.end.line - range.start.line
            append(" +$additionalLines ${if (additionalLines == 1) "line" else "lines"}", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
          }
        }

        append(" ${file.name}:${range.start.line + 1}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
      }
    })
    .setItemChosenCallback { location: Location -> files[location.uri]?.let { openLocation(client, it, location) } }
    .createPopup()
    .apply {
      if (mouseEvent != null) {
        show(RelativePoint(mouseEvent))
      }
      else {
        showInBestPositionFor(editor)
      }
    }
}