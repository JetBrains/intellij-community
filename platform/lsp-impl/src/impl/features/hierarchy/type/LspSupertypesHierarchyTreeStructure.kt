package com.intellij.platform.lsp.impl.features.hierarchy.type

import com.intellij.openapi.project.Project
import com.intellij.platform.lsp.api.LspClient.Companion.DEFAULT_REQUEST_TIMEOUT_MS
import com.intellij.platform.lsp.impl.features.hierarchy.Lsp4jHierarchyItem
import com.intellij.platform.lsp.impl.features.hierarchy.LspHierarchyNodeDescriptor
import com.intellij.platform.lsp.impl.util.decodeTypedChunk
import org.eclipse.lsp4j.TypeHierarchyItem
import org.eclipse.lsp4j.TypeHierarchySupertypesParams

internal class LspSupertypesHierarchyTreeStructure(
  project: Project,
  baseDescriptor: LspHierarchyNodeDescriptor,
) : LspTypeHierarchyTreeStructure(project, baseDescriptor) {

  override fun fetchItems(nodeDescriptor: LspHierarchyNodeDescriptor): List<Lsp4jHierarchyItem> {
    val typeHierarchyItem = nodeDescriptor.item?.toTypeHierarchyItem()
    if (typeHierarchyItem == null) return emptyList()
    val result = nodeDescriptor.client.requestExecutor.collectPartialResultsSync(
      idleTimeoutMs = DEFAULT_REQUEST_TIMEOUT_MS,
      chunkDecoder = { decodeTypedChunk(it, Array<TypeHierarchyItem>::class.java) },
    ) { server, partialResultToken ->
      val params = TypeHierarchySupertypesParams(typeHierarchyItem)
      params.partialResultToken = partialResultToken
      server.textDocumentService.typeHierarchySupertypes(params)
    }
    return (result.chunkItems + result.response.orEmpty()).distinct().map { Lsp4jHierarchyItem.from(it) }
  }
}