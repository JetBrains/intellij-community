// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context.impl

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileCustomDataConsumer
import com.intellij.openapi.vfs.VirtualFileCustomDataProvider
import com.intellij.polySymbols.PolyContextKind
import com.intellij.polySymbols.PolyContextName
import com.intellij.polySymbols.context.PolyContext
import com.intellij.polySymbols.context.PolyContextChangeListener
import com.intellij.psi.PsiManager
import com.intellij.util.FileContentUtilCore
import com.intellij.util.messages.impl.subscribeAsFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import kotlin.reflect.KType
import kotlin.reflect.typeOf

/**
 * The wire form of [PolyContextSyncedData]: the context, and the raw version, the install state and the dependency kind of each package.
 * The wire form uses only types with built-in serializers, so the module needs no serialization plugin.
 */
internal typealias PolyContextSyncedWireData = Pair<Map<PolyContextKind, PolyContextName>, Map<String, Triple<String, Boolean, Boolean>>>

/**
 * Sends the [PolyContext] and the package versions of a file from the backend to the frontend in split mode.
 *
 * The backend sends the data of each file that the frontend opens. It sends nothing for a file whose context it cannot compute,
 * so that the frontend keeps its own discovery for that file.
 * It sends the data again after each [PolyContextChangeListener] event, if the data changed.
 * The frontend stores the data, and [PolyContext.get] and [PolyContext.getPackageVersion] use it.
 * The context providers of the frontend come first, and the local discovery runs only for a file without stored data.
 * When the context of a parsed file changes, or the version of a package with `rescanOnChange` changes,
 * the frontend reparses the file and publishes a [PolyContextChangeListener] event.
 * A change of another package only publishes the event.
 */
internal class PolyContextCustomDataSynchronizer
  : VirtualFileCustomDataProvider<PolyContextSyncedWireData>,
    VirtualFileCustomDataConsumer<PolyContextSyncedWireData> {

  override val id: String = "polyContext"

  override val dataType: KType
    get() = typeOf<PolyContextSyncedWireData>()

  override fun getValues(project: Project, virtualFile: VirtualFile): Flow<PolyContextSyncedWireData> =
    project.messageBus.subscribeAsFlow(PolyContextChangeListener.TOPIC) {
      trySend(Unit)
      PolyContextChangeListener { trySend(Unit) }
    }.mapNotNull {
      readAction {
        VirtualFileCustomDataProvider.getPsiFileSafe(virtualFile, project)
          ?.let { file ->
            buildPolyContextMap(file)?.let { PolyContextSyncedData(it, buildSyncedPackageVersions(file) ?: emptyMap()) }
          }
      }?.toWireData()
    }.distinctUntilChanged()

  override suspend fun consumeValue(project: Project, virtualFile: VirtualFile, value: PolyContextSyncedWireData) {
    val data = value.toSyncedData()
    val contextBefore = readAction { getParsedFileContext(project, virtualFile) }
    // The first data from the backend counts as a change of each package that it holds.
    val packagesBefore = getSyncedPolyContext(project, virtualFile)?.packages ?: emptyMap()
    setSyncedPolyContext(project, virtualFile, data)
    if (contextBefore == null) return

    val rescanPackageChanged = PolyContextPackageRegistry.getInstance(project).getAll()
      .any { it.rescanOnChange && packagesBefore[it.key] != data.packages[it.key] }
    if (rescanPackageChanged || contextBefore != readAction { getParsedFileContext(project, virtualFile) }) {
      withContext(Dispatchers.EDT) {
        FileContentUtilCore.reparseFiles(virtualFile)
      }
    }
    else if (packagesBefore == data.packages) {
      return
    }
    project.messageBus.syncPublisher(PolyContextChangeListener.TOPIC).contextMayHaveChanged()
  }

  private fun getParsedFileContext(project: Project, virtualFile: VirtualFile): Map<PolyContextKind, PolyContextName>? {
    if (project.isDisposed || !virtualFile.isValid) return null
    val viewProvider = PsiManager.getInstance(project).findCachedViewProvider(virtualFile) ?: return null
    return viewProvider.getPsi(viewProvider.baseLanguage)?.let { buildPolyContextMap(it) } ?: emptyMap()
  }
}

private fun PolyContextSyncedData.toWireData(): PolyContextSyncedWireData =
  Pair(context, packages.mapValues { (_, version) -> Triple(version.rawVersion, version.isInstalled, version.isDirectDependency) })

private fun PolyContextSyncedWireData.toSyncedData(): PolyContextSyncedData =
  PolyContextSyncedData(first, second.mapValues { (_, version) -> SyncedPackageVersion(version.first, version.second, version.third) })
