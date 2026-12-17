// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.openapi.application.EDT
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.project.Project
import com.intellij.openapi.workspace.Workspace
import com.intellij.openapi.workspace.WorkspaceMembersListener
import com.intellij.openapi.workspace.workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private val LOG = fileLogger()

/** Air is optional. Only session tabs expose a workspace and a live draft selector. */
internal fun airTabProjects(tab: TabFile): Flow<Project>? {
  if (tab.file.javaClass.name != AIR_SESSION_FILE) return null
  return flow {
    val workspace = tab.project.workspace
    val paths = tab.file.javaClass.classLoader.loadClass("com.intellij.air.shared.core.AirProjectPathsKt")
    val basePath = paths.getMethod("airProjectBasePath", Project::class.java, Function1::class.java)
    val localPath: (Project) -> String? = Project::getBasePath
    val projects = airTabPaths(tab.file).combine(workspace.memberChanges()) { path, _ ->
      if (path == null) return@combine tab.project
      workspace.projects.firstOrNull { !it.isDisposed && basePath.invoke(null, it, localPath) == path } ?: tab.project
    }
    emitAll(projects.distinctUntilChanged())
  }.catch { error ->
    if (error !is ReflectiveOperationException && error !is LinkageError) throw error
    LOG.debug("Cannot read the Air session project", error)
    emit(tab.project)
  }
}

private fun Workspace.memberChanges(): Flow<Unit> = callbackFlow {
  messageBus.connect(this).subscribe(WorkspaceMembersListener.TOPIC, object : WorkspaceMembersListener {
    override fun memberAdded(project: Project) {
      trySend(Unit)
    }

    override fun memberRemoved(project: Project) {
      trySend(Unit)
    }
  })
  trySend(Unit)
  awaitClose()
}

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
    selection?.map { it?.javaClass?.getMethod("getSelectedPath")?.invoke(it) as? String ?: path } ?: flowOf(path)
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
