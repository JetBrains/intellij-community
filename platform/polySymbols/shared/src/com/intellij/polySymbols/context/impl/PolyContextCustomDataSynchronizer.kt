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
 * Sends the [PolyContext] of a file from the backend to the frontend in split mode.
 *
 * The backend sends the context of each file that the frontend opens. It sends nothing for a file whose context it cannot compute,
 * so that the frontend keeps its own discovery for that file.
 * It sends the context again after each [PolyContextChangeListener] event, if the context changed.
 * The frontend stores the context, and [PolyContext.get] uses it.
 * The context providers of the frontend come first, and the local discovery runs only for a file without a stored context.
 * When the context of a parsed file changes, the frontend reparses the file and publishes a [PolyContextChangeListener] event.
 */
internal class PolyContextCustomDataSynchronizer
  : VirtualFileCustomDataProvider<Map<PolyContextKind, PolyContextName>>,
    VirtualFileCustomDataConsumer<Map<PolyContextKind, PolyContextName>> {

  override val id: String = "polyContext"

  override val dataType: KType
    get() = typeOf<Map<PolyContextKind, PolyContextName>>()

  override fun getValues(project: Project, virtualFile: VirtualFile): Flow<Map<PolyContextKind, PolyContextName>> =
    project.messageBus.subscribeAsFlow(PolyContextChangeListener.TOPIC) {
      trySend(Unit)
      PolyContextChangeListener { trySend(Unit) }
    }.mapNotNull {
      readAction {
        VirtualFileCustomDataProvider.getPsiFileSafe(virtualFile, project)
          ?.let { buildPolyContextMap(it) }
      }
    }.distinctUntilChanged()

  override suspend fun consumeValue(project: Project, virtualFile: VirtualFile, value: Map<PolyContextKind, PolyContextName>) {
    val contextBefore = readAction { getParsedFileContext(project, virtualFile) }
    setSyncedPolyContext(project, virtualFile, value)
    if (contextBefore == null || contextBefore == readAction { getParsedFileContext(project, virtualFile) }) return
    withContext(Dispatchers.EDT) {
      FileContentUtilCore.reparseFiles(virtualFile)
    }
    project.messageBus.syncPublisher(PolyContextChangeListener.TOPIC).contextMayHaveChanged()
  }

  private fun getParsedFileContext(project: Project, virtualFile: VirtualFile): Map<PolyContextKind, PolyContextName>? {
    if (project.isDisposed || !virtualFile.isValid) return null
    val viewProvider = PsiManager.getInstance(project).findCachedViewProvider(virtualFile) ?: return null
    return viewProvider.getPsi(viewProvider.baseLanguage)?.let { buildPolyContextMap(it) } ?: emptyMap()
  }
}
