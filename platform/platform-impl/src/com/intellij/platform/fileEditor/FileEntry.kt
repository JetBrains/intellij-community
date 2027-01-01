// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "ReplacePutWithAssignment")

package com.intellij.platform.fileEditor

import com.intellij.ide.util.treeView.findCachedImageIcon
import com.intellij.openapi.fileEditor.history.EDITOR_TYPE_ID_ATTRIBUTE
import com.intellij.openapi.fileEditor.history.HistoryEntry
import com.intellij.openapi.fileEditor.history.PREVIEW_ATTRIBUTE
import com.intellij.openapi.fileEditor.history.PROVIDER_ELEMENT
import com.intellij.openapi.fileEditor.history.SELECTED_ATTRIBUTE_VALUE
import com.intellij.openapi.fileEditor.history.STATE_ELEMENT
import com.intellij.openapi.fileEditor.impl.EditorAutoClosingHandler
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.composite
import com.intellij.openapi.fileEditor.workspace.impl.SavedTabPlace
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.vfs.FileIdAdapter
import com.intellij.openapi.workspace.impl.memberKey
import com.intellij.openapi.workspace.workspaceOrNull
import com.intellij.platform.ide.IdeFingerprint
import com.intellij.platform.ide.ideFingerprint
import com.intellij.ui.tabs.TabInfo
import com.intellij.util.xmlb.jdomToJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.jdom.CDATA
import org.jdom.Element
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.NonNls

private const val PINNED: @NonNls String = "pinned"
private const val CURRENT_IN_TAB = "current-in-tab"
private const val EXCLUDED_FROM_TAB_LIMIT = "excluded-from-tab-limit"
private const val MEMBER = "member"

@Internal
class FileEntry(
  @JvmField val tab: FileEntryTab,
  @JvmField val pinned: Boolean,
  @JvmField val currentInTab: Boolean,
  @JvmField val url: String,
  @JvmField val id: Int?,
  @JvmField val managingFsCreationTimestamp: Long?,
  @JvmField val protocol: String?,
  @JvmField val selectedProvider: String?,
  val ideFingerprint: IdeFingerprint?,
  @JvmField val isPreview: Boolean,
  @JvmField val providers: Map<String, Element?>,
  @JvmField val isExcludedFromTabLimit: Boolean,
  /** The key of the project of the tab, `Workspace.memberKey`. `null`: the host project. */
  @JvmField val memberKey: String? = null,
)

private const val TAB = "tab"

private val json = Json { ignoreUnknownKeys = true }

@Internal
@Serializable
class FileEntryTab(
  @NlsSafe @JvmField val tabTitle: String? = null,
  @NlsSafe @JvmField val foregroundColor: Int? = null,
  @NlsSafe @JvmField val textAttributes: JsonObject? = null,
  @NlsSafe @JvmField val icon: ByteArray? = null,
)

internal fun parseFileEntry(fileElement: Element, storedIdeFingerprint: IdeFingerprint): FileEntry {
  val historyElement = fileElement.getChild(HistoryEntry.TAG)

  var selectedProvider: String? = null
  // ordered
  val providerListElement = historyElement.getChildren(PROVIDER_ELEMENT)
  val providers = LinkedHashMap<String, Element?>(providerListElement.size)
  for (providerElement in providerListElement) {
    val typeId = providerElement.getAttributeValue(EDITOR_TYPE_ID_ATTRIBUTE)
    providers.put(typeId, providerElement.getChild(STATE_ELEMENT))
    if (providerElement.getAttributeValue(SELECTED_ATTRIBUTE_VALUE).toBoolean()) {
      selectedProvider = typeId
    }
  }

  return FileEntry(
    tab = json.decodeFromString<FileEntryTab>(fileElement.getChildText(TAB) ?: "{}"),
    pinned = fileElement.getAttributeBooleanValue(PINNED),
    currentInTab = fileElement.getAttributeBooleanValue(CURRENT_IN_TAB),
    isPreview = historyElement.getAttributeBooleanValue(PREVIEW_ATTRIBUTE),
    url = historyElement.getAttributeValue(HistoryEntry.FILE_ATTRIBUTE),
    id = historyElement.getAttributeValue(HistoryEntry.FILE_ID_ATTRIBUTE)?.toIntOrNull(),
    selectedProvider = selectedProvider,
    providers = providers,
    ideFingerprint = storedIdeFingerprint,
    managingFsCreationTimestamp = historyElement.getAttributeValue(HistoryEntry.MANAGING_FS_ATTRIBUTE)?.toLongOrNull(),
    protocol = historyElement.getAttributeValue(HistoryEntry.PROTOCOL_ATTRIBUTE),
    isExcludedFromTabLimit = fileElement.getAttributeBooleanValue(EXCLUDED_FROM_TAB_LIMIT),
    memberKey = fileElement.getAttributeValue(MEMBER),
  )
}

/**
 * Writes the `file` element of [tab]. A tab of a workspace member gets the key of its project in `member`.
 * The `entry` element holds a `provider` element with the editor state for each editor of the tab.
 * A restore reads this state first and `EditorHistoryManager` second.
 */
internal fun writeFileEntry(
  project: Project,
  tab: TabInfo,
  isSelected: Boolean,
  delayedStates: Map<EditorComposite, FileEntry>,
): Element {
  val fileElement = Element("file")

  val composite = tab.composite

  val delayedState = delayedStates.get(composite)
  if (delayedState == null) {
    fileElement.addContent(composite.writeCurrentStateAsHistoryEntry(project))
  }
  else {
    fileElement.addContent(composite.writeDelayedStateAsHistoryEntry(delayedState))
  }

  if (composite.isPinned) {
    fileElement.setAttribute(PINNED, "true")
  }
  if (isSelected) {
    fileElement.setAttribute(CURRENT_IN_TAB, "true")
  }
  memberKeyOf(composite.project)?.let {
    fileElement.setAttribute(MEMBER, it)
  }

  if (!EditorAutoClosingHandler.isClosingAllowed(composite)) {
    fileElement.setAttribute(EXCLUDED_FROM_TAB_LIMIT, "true")
  }

  fileElement.addContent(Element(TAB).addContent(CDATA(json.encodeToString(FileEntryTab.serializer(), FileEntryTab(
    tabTitle = tab.text,
    foregroundColor = tab.defaultForeground?.rgb,
    textAttributes = tab.editorAttributes?.let { editorAttributes ->
      jdomToJson(Element("a").also { editorAttributes.writeExternal(it) })
    },
    icon = tab.icon?.let { findCachedImageIcon(it) }?.encodeToByteArray(),
  )))))

  return fileElement
}

/** The [memberKey] of [project]. `null` also where the project has no workspace, as in codeServer. */
private fun memberKeyOf(project: Project): String? {
  return project.workspaceOrNull?.memberKey(project)
}

/** The tabs of [window] that the save writes. */
private fun savedTabs(window: EditorWindow): List<TabInfo> {
  return window.tabbedPane.tabs.tabs.filter { tab -> FileIdAdapter.getInstance().shouldSaveEditorState(tab.composite.file) }
}

private fun writeWindowEntry(window: EditorWindow, tab: TabInfo, delayedStates: Map<EditorComposite, FileEntry>): Element {
  return writeFileEntry(tab.composite.project, tab, tab.composite === window.selectedComposite, delayedStates)
}

/** Writes the tabs of [window] into [result]. Each pending tab of the window goes back to its place. */
internal fun writeWindow(result: Element, window: EditorWindow, delayedStates: Map<EditorComposite, FileEntry>) {
  for (place in window.savedTabOrder.places(savedTabs(window))) {
    result.addContent(when (place) {
      is SavedTabPlace.Live -> writeWindowEntry(window, place.tab, delayedStates)
      // the window keeps the element for the next save, so the result gets a copy
      is SavedTabPlace.Pending -> place.tab.element.clone()
    })
  }
}

@Internal
fun createFileEntriesForWindow(window: EditorWindow): List<FileEntry> {
  val ideFingerprint = ideFingerprint()
  return savedTabs(window).map { parseFileEntry(writeWindowEntry(window, it, emptyMap()), ideFingerprint) }
}
