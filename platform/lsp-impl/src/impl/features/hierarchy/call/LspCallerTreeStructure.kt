package com.intellij.platform.lsp.impl.features.hierarchy.call

import com.intellij.openapi.project.Project
import com.intellij.platform.lsp.api.LspClient.Companion.DEFAULT_REQUEST_TIMEOUT_MS
import com.intellij.platform.lsp.impl.features.hierarchy.Lsp4jHierarchyItem
import com.intellij.platform.lsp.impl.features.hierarchy.LspHierarchyNodeDescriptor
import com.intellij.platform.lsp.impl.util.decodeTypedChunk
import org.eclipse.lsp4j.CallHierarchyIncomingCall
import org.eclipse.lsp4j.CallHierarchyIncomingCallsParams

internal class LspCallerTreeStructure(
  project: Project,
  baseDescriptor: LspHierarchyNodeDescriptor,
) : LspCallHierarchyTreeStructure(project, baseDescriptor) {

  override fun fetchItems(nodeDescriptor: LspHierarchyNodeDescriptor): List<Lsp4jHierarchyItem> {
    val callHierarchyItem = nodeDescriptor.item?.toCallHierarchyItem()
    if (callHierarchyItem == null) return emptyList()
    val result = nodeDescriptor.client.requestExecutor.collectPartialResultsSync(
      idleTimeoutMs = DEFAULT_REQUEST_TIMEOUT_MS,
      chunkDecoder = { decodeTypedChunk(it, Array<CallHierarchyIncomingCall>::class.java) },
    ) { server, partialResultToken ->
      val params = CallHierarchyIncomingCallsParams(callHierarchyItem)
      params.partialResultToken = partialResultToken
      server.textDocumentService.callHierarchyIncomingCalls(params)
    }
    return (result.chunkItems + result.response.orEmpty()).distinct().map { Lsp4jHierarchyItem.from(it.from) }
  }
}