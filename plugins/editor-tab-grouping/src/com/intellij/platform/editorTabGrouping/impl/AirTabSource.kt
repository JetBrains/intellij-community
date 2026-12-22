// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.openapi.application.EDT
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.util.io.toNioPathOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.lang.reflect.InvocationTargetException

private val LOG = fileLogger()

/** The project folder of the Air session tab of [file]. Air is an optional plugin, so this reads the file by reflection. */
internal fun airTabSources(file: Any): Flow<TabSource> = flow { emitAll(airTabPaths(file)) }
  .map { path -> path?.toNioPathOrNull()?.let { TabSource.Known(scope = it) } ?: TabSource.Unavailable }
  .catch { thrown ->
    // A failure of Air itself is not an unknown layout of the file.
    val error = (thrown as? InvocationTargetException)?.targetException ?: thrown
    if (error !is ReflectiveOperationException && error !is LinkageError) throw error
    LOG.debug("Cannot read the Air session project", error)
    emit(TabSource.Unavailable)
  }

/** The folder that the project selector of a draft shows, then the folder of the launched session. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun airTabPaths(file: Any): Flow<String?> {
  val revisions = file.field("snapshotRevision") as? StateFlow<*> ?: return flowOf(null)
  val drafts = file.field("draftContentState")?.field("content") as? StateFlow<*> ?: flowOf(null)
  val workspaceId = file.javaClass.getMethod("getSessionWorkspaceId")
  val pendingThread = file.javaClass.getMethod("isPendingThread")
  return revisions.combine(drafts) { _, draft ->
    val session = workspaceId.invoke(file)
    val path = session?.javaClass?.getMethod("getValue")?.invoke(session) as? String
    val pending = pendingThread.invoke(file) == true
    path to draft.takeIf { pending }
  }.distinctUntilChanged().flatMapLatest { (path, draft) ->
    val selection = draft?.let { draftSelection(it) }
    selection?.map { it?.javaClass?.getMethod("getSelectedPath")?.invoke(it) as? String } ?: flowOf(path)
  }.distinctUntilChanged()
}

private suspend fun draftSelection(draft: Any): StateFlow<*>? = withContext(Dispatchers.EDT) {
  val card = draft.field("component")?.field("card")
  val controller = card?.field("content")?.field("sessionController")
  controller?.field("projectSelectorViewModel")?.field("viewState") as? StateFlow<*>
}

private fun Any.field(name: String): Any? {
  return try {
    val field = javaClass.getDeclaredField(name)
    if (field.trySetAccessible()) field.get(this) else null
  }
  catch (_: NoSuchFieldException) {
    null
  }
}
