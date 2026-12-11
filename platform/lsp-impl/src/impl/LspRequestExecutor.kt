package com.intellij.platform.lsp.impl

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspClient.Companion.DEFAULT_REQUEST_TIMEOUT_MS
import com.intellij.platform.lsp.impl.cache.LspCache
import com.intellij.platform.lsp.impl.cache.LspPerFileCache
import com.intellij.platform.lsp.impl.cache.LspSingleSlotCache
import com.intellij.platform.lsp.impl.cache.getOrCompute
import com.intellij.platform.lsp.impl.features.completion.createCompletionContext
import com.intellij.platform.lsp.impl.features.completion.toCompletionList
import com.intellij.platform.lsp.impl.features.documentSymbol.toDocumentSymbols
import com.intellij.platform.lsp.impl.features.documentation.HoverResultCache
import com.intellij.platform.lsp.impl.features.documentation.TextRangeAndMarkupContent
import com.intellij.platform.lsp.impl.features.highlighting.LspDocumentHighlightCache
import com.intellij.platform.lsp.impl.features.highlighting.TextRangeAndHighlightKind
import com.intellij.platform.lsp.impl.features.navigation.LspDefinitionCache
import com.intellij.platform.lsp.impl.features.navigation.TextRangeAndLocationLinks
import com.intellij.platform.lsp.impl.features.workspaceSymbol.toWorkspaceSymbol
import com.intellij.platform.lsp.impl.util.decodeDocumentSymbolsChunk
import com.intellij.platform.lsp.impl.util.decodeLocationLinksChunk
import com.intellij.platform.lsp.impl.util.decodeWorkspaceSymbolsChunk
import com.intellij.platform.lsp.impl.util.decodeTypedChunk
import com.intellij.platform.lsp.impl.util.toLocationLink
import com.intellij.psi.PsiManager
import com.intellij.util.Processor
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.eclipse.lsp4j.CompletionList
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.DocumentHighlight
import org.eclipse.lsp4j.DocumentHighlightParams
import org.eclipse.lsp4j.DocumentSymbol
import org.eclipse.lsp4j.DocumentSymbolParams
import org.eclipse.lsp4j.Hover
import org.eclipse.lsp4j.HoverParams
import org.eclipse.lsp4j.ImplementationParams
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.LocationLink
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ReferenceParams
import org.eclipse.lsp4j.SelectionRange
import org.eclipse.lsp4j.SelectionRangeParams
import org.eclipse.lsp4j.SignatureHelp
import org.eclipse.lsp4j.SignatureHelpParams
import org.eclipse.lsp4j.TypeDefinitionParams
import org.eclipse.lsp4j.WorkspaceSymbol
import org.eclipse.lsp4j.WorkspaceSymbolParams
import org.jetbrains.annotations.ApiStatus
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

@ApiStatus.Internal
class LspRequestExecutor(
  private val lspClient: LspClientImpl,
  private val documentMapping: LspDocumentMapping,
) : LspRequestExecutorBase(lspClient) {

  private val allCaches = mutableListOf<LspCache>()

  private val hoverResultCache = register(HoverResultCache(lspClient.project))
  private val definitionCache = register(LspDefinitionCache(lspClient.project))
  private val typeDefinitionCache = register(LspDefinitionCache(lspClient.project))
  private val workspaceSymbolCache = register(LspSingleSlotCache<String, List<WorkspaceSymbol>>(lspClient.project))
  // The ranges from `workspaceSymbol/resolve` for the symbols of the list in `workspaceSymbolCache`.
  // The symbols stay as the server sent them, because a navigation item uses its symbol in `equals` and `hashCode`.
  private val resolvedWorkspaceSymbolRanges = ConcurrentHashMap<WorkspaceSymbol, Range>()
  // documentSymbol and selectionRange results depend only on the requested document,
  // so a change in another file must not evict them.
  private val documentSymbolCache = register(LspPerFileCache<Unit, List<DocumentSymbol>>(lspClient.project, invalidateOnlyOnDocumentChange = true))
  private val documentHighlightCache = register(LspDocumentHighlightCache(lspClient.project))
  private val selectionRangeCache = register(LspPerFileCache<Int, SelectionRange>(lspClient.project, invalidateOnlyOnDocumentChange = true))
  // Parameter Info asks for the signature help when it opens, and again when its hint updates right after it shows
  private val signatureHelpCache = register(LspPerFileCache<Int, SignatureHelp>(lspClient.project))

  private fun <T : LspCache> register(cache: T): T {
    allCaches.add(cache)
    return cache
  }

  /** The stamp of an in-flight request about [file], see [LspInFlightRequests]: a new document version outdates the request. */
  private fun documentStamp(file: VirtualFile): Long =
    lspClient.documentSyncManager.currentDocumentVersion(file).toLong()

  override fun afterShutdown() {
    clearCaches()
  }

  /** Drops every cached response, so the next reader asks the server again. */
  internal fun clearCaches() {
    allCaches.forEach { it.clearCache() }
    resolvedWorkspaceSymbolRanges.clear()
  }

  @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  fun getCompletionList(file: VirtualFile, offset: Int, isAutoPopup: Boolean): CompletionList? =
    getCompletionListAsync(file, offset, isAutoPopup)
      .awaitSync()

  @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  fun getCompletionListAsync(file: VirtualFile, offset: Int, isAutoPopup: Boolean): CompletableFuture<CompletionList?> {
    val host = documentMapping.unwrapInjection(file, offset) ?: return CompletableFuture.completedFuture(null)
    val completionContext = createCompletionContext(lspClient, host.hostFile, host.hostDocument, host.hostOffset, isAutoPopup)
    return documentMapping.withDocumentAtOffset(host.hostFile, host.hostDocument, host.hostOffset) { lspDocument, position ->
      val params = CompletionParams(lspDocument.id, position, completionContext)
      val source = doSendRequestAsync { it.textDocumentService.completion(params) }
                   ?: return@withDocumentAtOffset CompletableFuture.completedFuture(null)

      val result = CompletableFuture<CompletionList?>()
      source.whenComplete { lsp4jResponse, throwable ->
        if (throwable != null) {
          result.completeExceptionally(throwable)
        }
        else {
          try {
            result.complete(lsp4jResponse?.toCompletionList())
          }
          catch (t: Throwable) {
            result.completeExceptionally(t)
          }
        }
      }
      // CompletableFuture cancellation does not propagate upstream through derived stages.
      // Wire it explicitly: a cancellation of `result` (the caller typed on, or the coroutine got cancelled)
      // cancels `source`, and doSendRequestAsync then sends $/cancelRequest to the server.
      result.whenComplete { _, _ -> if (result.isCancelled) source.cancel(true) }
      result
    } ?: CompletableFuture.completedFuture(null)
  }

  @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  fun getElementDefinitions(file: VirtualFile, offset: Int): List<LocationLink> {
    return definitionCache.getOrCompute(file, offset) {
      documentMapping.withDocumentAtFileOffset(file, offset) { lspDocument, position ->
        val result = collectPartialResultsSyncShared(
          key = LspInFlightKey("textDocument/definition", file.url, offset),
          stamp = documentStamp(file),
          chunkDecoder = ::decodeLocationLinksChunk,
        ) { server, partialResultToken ->
          val params = DefinitionParams(lspDocument.id, position)
          params.partialResultToken = partialResultToken
          server.textDocumentService.definition(params)
        }
        if (result.response == null && result.chunkItems.isEmpty()) return@withDocumentAtFileOffset null
        val finalLinks = result.response?.map({ items -> items.map { it.toLocationLink() } }, { it }).orEmpty()
        toHostLocationLinks(result.chunkItems + finalLinks, file, offset)
      }
    }?.locationLinks ?: emptyList()
  }

  @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  internal fun getSignatureHelpCaching(file: VirtualFile, offset: Int): SignatureHelp? {
    return signatureHelpCache.getOrCompute(file, offset) {
      documentMapping.withDocumentAtFileOffset(file, offset) { lspDocument, position ->
        val params = SignatureHelpParams(lspDocument.id, position)
        sendRequestSyncShared(LspInFlightKey("textDocument/signatureHelp", file.url, offset), documentStamp(file)) {
          it.textDocumentService.signatureHelp(params)
        }
      }
    }
  }

  @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  internal fun getTypeDefinitions(file: VirtualFile, offset: Int): List<LocationLink> {
    return typeDefinitionCache.getOrCompute(file, offset) {
      documentMapping.withDocumentAtFileOffset(file, offset) { lspDocument, position ->
        val result = collectPartialResultsSyncShared(
          key = LspInFlightKey("textDocument/typeDefinition", file.url, offset),
          stamp = documentStamp(file),
          chunkDecoder = ::decodeLocationLinksChunk,
        ) { server, partialResultToken ->
          val params = TypeDefinitionParams(lspDocument.id, position)
          params.partialResultToken = partialResultToken
          server.textDocumentService.typeDefinition(params)
        }
        if (result.response == null && result.chunkItems.isEmpty()) return@withDocumentAtFileOffset null
        val finalLinks = result.response?.map({ items -> items.map { it.toLocationLink() } }, { it }).orEmpty()
        toHostLocationLinks(result.chunkItems + finalLinks, file, offset)
      }
    }?.locationLinks ?: emptyList()
  }

  /**
   * Maps the targets of [locationLinks] to host-file coordinates and pairs them with the origin range reported by the server,
   * which is what [LspDefinitionCache] matches subsequent lookups against.
   */
  private fun toHostLocationLinks(locationLinks: List<LocationLink>, file: VirtualFile, offset: Int): TextRangeAndLocationLinks {
    val hostLocationLinks = locationLinks
      .map { documentMapping.findDocumentByUrl(it.targetUri)?.mapLocationLink(it) ?: it }
      .distinct()
    val document = FileDocumentManager.getInstance().getDocument(file)
    return TextRangeAndLocationLinks.fromLocationLinks(hostLocationLinks, document, offset)
  }

  /**
   * Streams the implementations at the offset to [processor], in the order the server sends them.
   * A server that supports partial results delivers them before its final response.
   * Returns `false` when [processor] stopped the search. The request to the server is then cancelled.
   */
  @RequiresReadLock
  @RequiresBackgroundThread
  internal fun processImplementations(file: VirtualFile, offset: Int, processor: Processor<in LocationLink>): Boolean {
    return documentMapping.withDocumentAtFileOffset(file, offset) { lspDocument, position ->
      val seenLinks = HashSet<LocationLink>()
      var keepGoing = true

      fun feed(locationLinks: List<LocationLink>) {
        for (locationLink in locationLinks) {
          if (!keepGoing) return
          val hostLink = documentMapping.findDocumentByUrl(locationLink.targetUri)?.mapLocationLink(locationLink) ?: locationLink
          if (!seenLinks.add(hostLink)) continue
          if (!processor.process(hostLink)) {
            keepGoing = false
          }
        }
      }

      val lsp4jResponse = sendRequestWithPartialResultsSync(
        chunkConsumer = { chunks ->
          feed(chunks.flatMap(::decodeLocationLinksChunk))
          keepGoing
        },
      ) { server, partialResultToken ->
        val params = ImplementationParams(lspDocument.id, position)
        params.partialResultToken = partialResultToken
        server.textDocumentService.implementation(params)
      }
      // A server that streams returns an empty final response. A server that ignores the token answers only here.
      // `seenLinks` keeps a result that a misbehaving server puts in both places from reaching the processor twice.
      if (keepGoing && lsp4jResponse != null) {
        feed(lsp4jResponse.map({ items -> items.map { it.toLocationLink() } }, { it }))
      }
      keepGoing
    } ?: true
  }

  /**
   * Streams the workspace symbols for [query] to [processor], in the order the server sends them.
   * A cache hit replays the cached list. Returns `false` when [processor] stopped the search.
   * The request to the server is then cancelled, and the incomplete result is not cached.
   */
  @RequiresBackgroundThread
  internal fun processWorkspaceSymbols(query: String, processor: Processor<in WorkspaceSymbol>): Boolean {
    workspaceSymbolCache.getCached(query)?.let { cached ->
      for (symbol in cached) {
        if (!processor.process(symbol)) return false
      }
      return true
    }

    val psiModificationCount = PsiManager.getInstance(lspClient.project).modificationTracker.modificationCount
    var keepGoing = true
    val seenSymbols = LinkedHashSet<WorkspaceSymbol>()

    fun feed(symbols: List<WorkspaceSymbol>) {
      for (symbol in symbols) {
        if (!keepGoing) return
        if (!seenSymbols.add(symbol)) continue
        if (!processor.process(symbol)) {
          keepGoing = false
        }
      }
    }

    val lsp4jResponse = sendRequestWithPartialResultsSync(
      idleTimeoutMs = DEFAULT_REQUEST_TIMEOUT_MS,
      chunkConsumer = { chunks ->
        feed(chunks.flatMap(::decodeWorkspaceSymbolsChunk))
        keepGoing
      },
    ) { server, partialResultToken ->
      val params = WorkspaceSymbolParams(query)
      params.partialResultToken = partialResultToken
      server.workspaceService.symbol(params)
    }
    // A server that streams returns an empty final response. A server that ignores the token answers only here.
    if (keepGoing && lsp4jResponse != null) {
      feed(lsp4jResponse.map({ items -> items.map { it.toWorkspaceSymbol() } }, { it }))
    }
    // An incomplete result must not become the cached answer of the query
    if (keepGoing && (lsp4jResponse != null || seenSymbols.isNotEmpty())) {
      // The ranges of a new list can differ.
      resolvedWorkspaceSymbolRanges.clear()
      workspaceSymbolCache.store(query, seenSymbols.toList(), psiModificationCount)
    }
    return keepGoing
  }

  /**
   * Returns the range of [workspaceSymbol] from the `workspaceSymbol/resolve` request.
   * Sends the request one time for a symbol of the cached symbol list.
   * The caller checks that the server supports the request.
   */
  internal suspend fun resolveWorkspaceSymbolRangeCaching(workspaceSymbol: WorkspaceSymbol): Range? {
    val cached = resolvedWorkspaceSymbolRanges[workspaceSymbol]
    if (cached != null) return cached
    val resolved = sendRequest { it.workspaceService.resolveWorkspaceSymbol(workspaceSymbol) }
    val range = resolved?.location?.left?.range
    if (range == null) return null
    resolvedWorkspaceSymbolRanges[workspaceSymbol] = range
    return range
  }

  /**
   * Streams the references for [params] to [processor] in host coordinates, one list per arrived chunk,
   * and the final response as the last list. The caller holds no read lock. The mapping to the host
   * coordinates takes its own read action per batch, and [processor] may also take one.
   * The request has no idle timeout: a cancellation of the calling progress ends the wait.
   * Returns `false` when [processor] stopped the search. The request to the server is then cancelled.
   */
  @RequiresBackgroundThread
  internal fun processReferences(params: ReferenceParams, processor: Processor<in List<Location>>): Boolean {
    val seenLocations = HashSet<Location>()
    var keepGoing = true

    fun feed(locations: List<Location>) {
      val hostLocations = runReadActionBlocking {
        locations.map { documentMapping.findDocumentByUrl(it.uri)?.mapLocation(it) ?: it }
      }.filter(seenLocations::add)
      if (hostLocations.isEmpty()) return
      if (!processor.process(hostLocations)) {
        keepGoing = false
      }
    }

    val lsp4jResponse = sendRequestWithPartialResultsSync(
      chunkConsumer = { chunks ->
        feed(chunks.flatMap { decodeTypedChunk(it, Array<Location>::class.java) })
        keepGoing
      },
    ) { server, partialResultToken ->
      params.partialResultToken = partialResultToken
      server.textDocumentService.references(params)
    }
    // A server that streams returns an empty final response. A server that ignores the token answers only here.
    if (keepGoing && lsp4jResponse != null) {
      feed(lsp4jResponse)
    }
    return keepGoing
  }

  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  internal fun getDocumentSymbolsCaching(file: VirtualFile): List<DocumentSymbol>? {
    return documentSymbolCache.getOrCompute(file) {
      val lspDocuments = documentMapping.getDocumentsInFileSync(file)
      val perDocument = lspDocuments.map { lspDocument ->
        val result = collectPartialResultsSyncShared(
          key = LspInFlightKey("textDocument/documentSymbol", lspDocument.id.uri, null),
          stamp = documentStamp(file),
          chunkDecoder = ::decodeDocumentSymbolsChunk,
        ) { server, partialResultToken ->
          val params = DocumentSymbolParams(lspDocument.id)
          params.partialResultToken = partialResultToken
          server.textDocumentService.documentSymbol(params)
        }
        if (result.response == null && result.chunkItems.isEmpty()) return@map null
        // One tree build over the merged set: `toDocumentSymbols` nests `SymbolInformation` items by containment
        (result.chunkItems + result.response.orEmpty()).distinct()
          .toDocumentSymbols().map(lspDocument::mapDocumentSymbol)
      }
      perDocument.aggregatePerDocumentResults()
    }
  }

  @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  internal fun getDocumentHighlightsCaching(file: VirtualFile, offset: Int): List<TextRangeAndHighlightKind>? {
    return documentHighlightCache.getOrCompute(file, offset) {
      documentMapping.withDocumentAtFileOffset(file, offset) { lspDocument, position ->
        val result = collectPartialResultsSyncShared(
          key = LspInFlightKey("textDocument/documentHighlight", file.url, offset),
          stamp = documentStamp(file),
          chunkDecoder = { decodeTypedChunk(it, Array<DocumentHighlight>::class.java) },
        ) { server, partialResultToken ->
          val params = DocumentHighlightParams(lspDocument.id, position)
          params.partialResultToken = partialResultToken
          server.textDocumentService.documentHighlight(params)
        }
        if (result.response == null && result.chunkItems.isEmpty()) return@withDocumentAtFileOffset null
        val highlights = (result.chunkItems + result.response.orEmpty()).distinct()
        val document = FileDocumentManager.getInstance().getDocument(file)
                       ?: return@withDocumentAtFileOffset null
        val hostMappedHighlights = highlights.map { DocumentHighlight(lspDocument.toHostRange(it.range), it.kind) }
        TextRangeAndHighlightKind.fromDocumentHighlights(hostMappedHighlights, document)
      }
    }
  }

  @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  internal fun getSelectionRangeCaching(file: VirtualFile, offset: Int): SelectionRange? {
    return selectionRangeCache.getOrCompute(file, offset) {
      documentMapping.withDocumentAtFileOffset(file, offset) { lspDocument, position ->
        val params = SelectionRangeParams(lspDocument.id, listOf(position))
        // Healthy servers respond instantly, typically much faster than 100 ms. A larger timeout may cause unwanted modal progress dialog
        val result: List<SelectionRange>? =
          sendRequestSyncShared(LspInFlightKey("textDocument/selectionRange", file.url, offset), documentStamp(file), timeoutMs = 100) {
            it.textDocumentService.selectionRange(params)
          }
        // SelectionRangeParams include exactly one Position, so the result should contain at most one SelectionRange
        result?.firstOrNull()?.let(lspDocument::mapSelectionRange)
      }
    }
  }

  @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  fun getHoverCaching(file: VirtualFile, offset: Int, timeoutMs: Int = DEFAULT_REQUEST_TIMEOUT_MS): TextRangeAndMarkupContent? {
    return hoverResultCache.getOrCompute(file, offset) {
      val hover = documentMapping.withDocumentAtFileOffset(file, offset) { lspDocument, position ->
        val params = HoverParams(lspDocument.id, position)
        val hover = sendRequestSyncShared(LspInFlightKey("textDocument/hover", file.url, offset), documentStamp(file), timeoutMs) {
                      it.textDocumentService.hover(params)
                    } ?: return@withDocumentAtFileOffset null
        Hover().also {
          it.contents = hover.contents
          it.range = hover.range?.let { range -> lspDocument.toHostRange(range) }
        }
      } ?: return@getOrCompute null
      val document = FileDocumentManager.getInstance().getDocument(file)
      TextRangeAndMarkupContent.fromHover(hover, document, offset)
    }
  }
}
