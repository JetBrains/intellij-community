@file:Suppress("FunctionName")

package com.intellij.mcpserver.toolsets.general

import com.intellij.find.FindBundle
import com.intellij.find.FindManager
import com.intellij.find.impl.FindInProjectUtil
import com.intellij.mcpserver.McpServerBundle
import com.intellij.mcpserver.McpToolset
import com.intellij.mcpserver.annotations.McpDescription
import com.intellij.mcpserver.annotations.McpTool
import com.intellij.mcpserver.annotations.McpToolHintValue.FALSE
import com.intellij.mcpserver.annotations.McpToolHintValue.TRUE
import com.intellij.mcpserver.annotations.McpToolHints
import com.intellij.mcpserver.isCompactSearchOutput
import com.intellij.mcpserver.mcpFail
import com.intellij.mcpserver.project
import com.intellij.mcpserver.reportToolActivity
import com.intellij.mcpserver.toolsets.Constants
import com.intellij.mcpserver.util.checkIndexingInProgress
import com.intellij.mcpserver.util.projectDirectories
import com.intellij.mcpserver.util.projectDirectory
import com.intellij.mcpserver.util.relativizeIfPossible
import com.intellij.mcpserver.util.resolveInProject
import com.intellij.mcpserver.util.toNioPathIfValid
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.roots.ContentIterator
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.Segment
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.getPathMatcher
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.VirtualFileVisitor
import com.intellij.openapi.vfs.newvfs.NewVirtualFile
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.GlobalSearchScopes
import com.intellij.usageView.UsageInfo
import com.intellij.usages.FindUsagesProcessPresentation
import com.intellij.usages.UsageViewPresentation
import com.intellij.util.Processor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.TestOnly
import java.nio.file.FileSystems
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.PathMatcher
import java.util.regex.PatternSyntaxException
import kotlin.io.path.isDirectory
import kotlin.io.path.pathString
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@Internal
const val MAX_RESULTS_UPPER_BOUND: Int = 5000

@Internal
const val SEARCH_SCOPE_MULTIPLIER: Int = 5

@Internal
const val SEARCH_TIMEOUT_PARTIAL_RESULT_REASON: String =
  "The search timed out after 10 s. Narrow the query or pass paths."

@Service(Service.Level.PROJECT)
private class SearchTimeoutState {
  @Volatile
  var timeoutOverride: Duration? = null
}

internal suspend fun searchTimeout(project: Project): Duration {
  return project.serviceAsync<SearchTimeoutState>().timeoutOverride
         ?: Constants.MEDIUM_TIMEOUT_MILLISECONDS_VALUE.milliseconds
}

@TestOnly
suspend fun <T> withSearchTimeoutOverride(project: Project, timeout: Duration, action: suspend () -> T): T {
  val state = project.serviceAsync<SearchTimeoutState>()
  val previous = state.timeoutOverride
  state.timeoutOverride = timeout
  try {
    return action()
  }
  finally {
    state.timeoutOverride = previous
  }
}

@Internal
const val SYMBOL_SEARCH_DEFAULT_LIMIT: Int = 50

private const val MATCHED_LINE_LIMIT = 200

private const val PATHS_DESCRIPTION = "Optional list of project-relative glob patterns to filter results. " +
                                      "Supports '!' excludes. Trailing '/' expands to '**'. " +
                                      "Patterns without '/' are treated as '**/pattern'. Empty strings are ignored."

private val DEFAULT_FILE_SYSTEM = FileSystems.getDefault()

/**
 * Unified search toolset for MCP.
 *
 * The public API stays intentionally small for LLM friendliness, while the
 * implementation maps requests to the most efficient IDE backends and applies
 * precise post-filtering where needed.
 */
@Internal
class SearchToolset : McpToolset {
  override fun displayName(): String = McpServerBundle.message("toolset.display.name.search")

  override fun displayDescription(toolName: String): String? = McpServerBundle.message("tool.description.$toolName")

  @McpToolHints(readOnlyHint = TRUE, openWorldHint = FALSE)
  @McpTool
  @McpDescription("""
        |Searches for a text substring within project files.
        |Use this tool for fast text search with match coordinates.
        |Results include match coordinates when available (1-based line/column, end exclusive).
        |
        |Paths are glob patterns relative to the project root.
        |Examples: ["src/**", "!**/test/**"], ["**/*.kt"], ["foo/"].
    """)
  suspend fun search_text(
    @McpDescription("Text to search for") q: String,
    @McpDescription(PATHS_DESCRIPTION) paths: List<String>? = null,
    @McpDescription("Maximum number of results to return") limit: Int = 1000,
  ): SearchResult {
    if (q.isBlank()) mcpFail("Search text is empty")
    currentCoroutineContext().reportToolActivity(McpServerBundle.message("tool.activity.searching.files.for.text", q))
    return searchInFiles(q, paths, limit, isRegex = false).compactedIfEnabled()
  }

  @McpToolHints(readOnlyHint = TRUE, openWorldHint = FALSE)
  @McpTool
  @McpDescription("""
        |Searches for regex matches within project files.
        |Use this tool when you need regex search with match coordinates.
        |Results include match coordinates when available (1-based line/column, end exclusive).
        |
        |Paths are glob patterns relative to the project root.
        |Examples: ["src/**", "!**/test/**"], ["**/*.kt"], ["foo/"].
    """)
  suspend fun search_regex(
    @McpDescription("Regex pattern to search for") q: String,
    @McpDescription(PATHS_DESCRIPTION) paths: List<String>? = null,
    @McpDescription("Maximum number of results to return") limit: Int = 1000,
  ): SearchResult {
    if (q.isBlank()) mcpFail("Regex pattern is empty")
    currentCoroutineContext().reportToolActivity(McpServerBundle.message("tool.activity.searching.content.with.regex", q))
    return searchInFiles(q, paths, limit, isRegex = true).compactedIfEnabled()
  }

  @McpToolHints(readOnlyHint = TRUE, openWorldHint = FALSE)
  @McpTool
  @McpDescription("""
        |Searches for symbols (classes, methods, fields).
        |Use this tool for semantic lookup by identifier fragments.
        |Results include match coordinates when available (1-based line/column, end exclusive).
        |For call graph questions, use this only to locate the target symbol, then pass the fully qualified callable name
        |to `analyze_calls` instead of using text search or Find Usages manually.
        |
        |Paths are glob patterns relative to the project root.
        |By default this searches project symbols only.
        |If you don't find a suitable result, try again with include_external=true to search SDK and library symbols too.
    """)
  suspend fun search_symbol(
    @McpDescription("Symbol query text") q: String,
    @McpDescription(PATHS_DESCRIPTION) paths: List<String>? = null,
    @McpDescription("Whether to include SDK and library symbols. Disabled by default; if nothing suitable is found, try again with include_external=true.")
    include_external: Boolean = false,
    @McpDescription("Maximum number of results to return") limit: Int = SYMBOL_SEARCH_DEFAULT_LIMIT,
  ): SearchResult {
    if (q.isBlank()) mcpFail("Search query is empty")
    currentCoroutineContext().reportToolActivity(McpServerBundle.message("tool.activity.searching.files.for.text", q))
    val project = currentCoroutineContext().project
    val (result, partialResultReason) = checkIndexingInProgress(project) {
      try {
        searchSymbols(q, paths, include_external, limit)
      }
      catch (_: LinkageError) {
        mcpFail("search_symbol is not supported by this IDE version")
      }
    }
    return result.copy(partialResultReason = partialResultReason ?: result.partialResultReason).compactedIfEnabled()
  }

  @McpToolHints(readOnlyHint = TRUE, openWorldHint = FALSE)
  @McpTool
  @McpDescription("""
        |Searches for files by glob pattern within the project.
        |Use this tool when you need to match file paths using glob syntax.
        |
        |Glob patterns are relative to the project root.
        |Examples: "**/*.kt", "src/**/Foo*.java", "build.gradle.kts".
        |Patterns without '/' are treated as "**/pattern".
        |Paths are optional additional glob filters relative to the project root.
    """)
  suspend fun search_file(
    @McpDescription("Glob pattern to search for") q: String,
    @McpDescription(PATHS_DESCRIPTION) paths: List<String>? = null,
    @McpDescription("Whether to include excluded/ignored files in results") includeExcluded: Boolean = false,
    @McpDescription("Maximum number of results to return") limit: Int = 1000,
  ): SearchResult {
    if (q.isBlank()) mcpFail("Glob pattern is empty")
    currentCoroutineContext().reportToolActivity(McpServerBundle.message("tool.activity.finding.files.by.glob", q))
    return searchFiles(q, paths, includeExcluded, limit).compactedIfEnabled()
  }
}

/**
 * Runs Find-in-Project for text or regex search.
 *
 * Path scoping is applied in two stages:
 * 1) Best-effort narrowing via `FindModel.directoryName` and `FindModel.fileFilter`.
 * 2) Exact post-filtering via [PathScope.matches].
 */
@Internal
suspend fun searchInFiles(
  q: String,
  paths: List<String>?,
  limit: Int,
  isRegex: Boolean,
): SearchResult {
  val effectiveLimit = normalizeLimit(limit)
  val project = currentCoroutineContext().project
  val projectDir = project.projectDirectory
  val pathScope = buildPathScope(projectDir, paths)
  val projectDirectories = project.projectDirectories()
  val directoryFilterPath = resolveDirectoryFilter(project, pathScope)
  val fileFilterText = pathScope?.fileFilter

  val findModel = FindManager.getInstance(project).findInProjectModel.clone().apply {
    stringToFind = q
    isCaseSensitive = true
    isWholeWordsOnly = false
    isRegularExpressions = isRegex
    isProjectScope = directoryFilterPath == null
    isSearchInProjectFiles = false
    fileFilter = fileFilterText
    if (directoryFilterPath != null) {
      directoryName = directoryFilterPath.pathString
    }
  }

  val usages = ArrayList<UsageInfo>(minOf(effectiveLimit, 256))
  val usageLock = Any()
  val timedOut = withTimeoutOrNull(searchTimeout(project)) {
    val processor = Processor<UsageInfo> { usageInfo ->
      val file = usageInfo.virtualFile ?: return@Processor true
      val relativePath = relativizeInProject(projectDirectories, projectDir, file) ?: return@Processor true
      if (pathScope != null && !pathScope.matches(relativePath)) return@Processor true
      synchronized(usageLock) {
        if (usages.size >= effectiveLimit) return@Processor false
        usages.add(usageInfo)
        return@Processor usages.size < effectiveLimit
      }
    }

    withBackgroundProgress(
      project,
      FindBundle.message(
        "find.searching.for.string.in.file.progress",
        q,
        findModel.directoryName ?: FindBundle.message("find.scope.project.title")
      ),
      cancellable = true
    ) {
      coroutineToIndicator { indicator ->
        try {
          FindInProjectUtil.findUsages(
            findModel,
            project,
            indicator,
            FindUsagesProcessPresentation(UsageViewPresentation()),
            setOf(),
            processor,
          )
        }
        catch (e: PatternSyntaxException) {
          if (isRegex) {
            mcpFail("Invalid regex pattern: $q")
          }
          throw e
        }
      }
    }
  } == null

  val items = mapUsagesToItems(usages, projectDir)
  val reachedLimit = usages.size >= effectiveLimit
  return SearchResult(
    items = items,
    more = timedOut || reachedLimit,
    partialResultReason = if (timedOut) SEARCH_TIMEOUT_PARTIAL_RESULT_REASON else null,
  )
}

/**
 * The path a hit is matched and reported by, or `null` when the file is not part of the project.
 * Also `null` when the file name has no NIO path, for example a non-ASCII name under a POSIX locale.
 */
@ApiStatus.Internal
fun relativizeInProject(projectDirectories: List<Path>, projectDir: Path, file: VirtualFile): Path? {
  val filePath = file.toNioPathIfValid() ?: return null
  if (projectDirectories.none { filePath.startsWith(it) }) return null
  return try {
    projectDir.relativize(filePath)
  }
  catch (_: IllegalArgumentException) {
    filePath
  }
}

/**
 * Converts usage hits into [SearchItem]s with match coordinates.
 */
private suspend fun mapUsagesToItems(usages: List<UsageInfo>, projectDir: Path): List<SearchItem> {
  val fileDocumentManager = serviceAsync<FileDocumentManager>()
  val compact = isCompactSearchOutput()
  return readAction {
    usages.mapNotNull { usage ->
      val file = usage.virtualFile ?: return@mapNotNull null
      val document = fileDocumentManager.getDocument(file) ?: return@mapNotNull null
      val textRange = usage.navigationRange ?: return@mapNotNull null
      val snippet = buildSearchSnippet(document, textRange)
      val filePath = projectDir.relativizeIfPossible(file)
      if (filePath.isBlank()) return@mapNotNull null
      SearchItem(
        filePath = filePath,
        startLine = snippet.startLine,
        startColumn = snippet.startColumn,
        endLine = snippet.endLine,
        endColumn = snippet.endColumn,
        matchedLine = if (compact) matchedLine(document, snippet.startLine) else null,
      )
    }
  }
}

private fun matchedLine(document: Document, line: Int): String {
  if (document.lineCount == 0) return ""
  val index = (line - 1).coerceIn(0, document.lineCount - 1)
  val text = document.getText(TextRange(document.getLineStartOffset(index), document.getLineEndOffset(index)))
  val trimmed = text.trim()
  return if (trimmed.length <= MATCHED_LINE_LIMIT) trimmed else trimmed.take(MATCHED_LINE_LIMIT) + "…"
}

/**
 * Searches for files by glob pattern.
 *
 * Uses project indexes for content roots and optionally scans excluded roots
 * to include ignored/excluded files when requested.
 */
@Internal
suspend fun searchFiles(
  q: String,
  paths: List<String>?,
  includeExcluded: Boolean,
  limit: Int,
): SearchResult {
  val effectiveLimit = normalizeLimit(limit)
  val project = currentCoroutineContext().project
  val projectDir = project.projectDirectory
  val pathScope = buildPathScope(projectDir, paths)
  val projectDirectories = project.projectDirectories()
  val normalizedPattern = normalizeGlobPattern(q, projectDir)
  val matcher = createPathMatcher(normalizedPattern)
  val fileIndex = project.serviceAsync<ProjectRootManager>().fileIndex
  val results = ArrayList<SearchItem>(minOf(effectiveLimit, 256))
  val seenPaths = if (includeExcluded) HashSet<String>(minOf(effectiveLimit, 256)) else null
  var reachedLimit = false
  val searchRoot = resolveSearchRoot(project, pathScope, normalizedPattern)
  val indexedFileNamePattern = extractIndexedFileNamePattern(normalizedPattern)

  /**
   * Shared candidate processing for both indexed and excluded-root scans.
   * Returns false when the global limit is reached.
   */
  fun processCandidate(file: VirtualFile): Boolean {
    if (file.isDirectory) return true
    val relativePath = relativizeInProject(projectDirectories, projectDir, file) ?: return true
    if (!matcher.matches(toGlobPath(relativePath))) return true
    if (pathScope != null && !pathScope.matches(relativePath)) return true
    val relativePathString = relativePath.pathString
    if (seenPaths != null && !seenPaths.add(relativePathString)) return true
    results.add(SearchItem(filePath = relativePathString))
    if (results.size >= effectiveLimit) {
      reachedLimit = true
      return false
    }
    return true
  }

  val timedOut = withTimeoutOrNull(searchTimeout(project)) {
    withBackgroundProgress(
      project,
      McpServerBundle.message("progress.title.searching.for.files.by.glob.pattern", q),
      cancellable = true
    ) {
      // Fast path: use FilenameIndex when the path glob has a concrete filename segment, including wildcard masks like "*Service.kt".
      if (!includeExcluded && indexedFileNamePattern != null) {
        val baseScope = GlobalSearchScope.projectScope(project)
        val scope =
          if (searchRoot != null) GlobalSearchScopes.directoryScope(project, searchRoot, true).intersectWith(baseScope) else baseScope
        val coroutineContext = currentCoroutineContext()
        val usedIndex = try {
          processIndexedFileNameMatches(indexedFileNamePattern, scope) { file ->
            coroutineContext.ensureActive()
            processCandidate(file)
          }
          true
        }
        catch (_: IndexNotReadyException) {
          false
        }

        // An empty index pass is not proof of absence; fall through to content iteration.
        if (usedIndex && results.isNotEmpty()) return@withBackgroundProgress
      }

      val contentIterator = ContentIterator { file ->
        processCandidate(file)
      }

      if (searchRoot != null) {
        fileIndex.iterateContentUnderDirectory(searchRoot, contentIterator)
      }
      else {
        fileIndex.iterateContent(contentIterator)
      }

      if (includeExcluded && !reachedLimit) {
        // Excluded roots are a read-only disk probe and must leave no trace in the VFS: walking a cached root loads every
        // visited file into the persistent VFS (records plus a watch root per symlink) and that growth is never undone.
        // Build outputs (Bazel, pnpm) are huge symlink forests, so walk a cache-avoiding root and do not descend into symlinks.
        val excludedRoots = collectExcludedRoots(project)
        for (excludedRoot in excludedRoots) {
          val rootToScan = resolveExcludedSearchRoot(searchRoot, excludedRoot) ?: continue
          val transientRoot = (rootToScan as? NewVirtualFile)?.asCacheAvoiding() ?: rootToScan
          val completed = VfsUtilCore.iterateChildrenRecursively(transientRoot, null, ContentIterator { file ->
            processCandidate(file)
          }, VirtualFileVisitor.NO_FOLLOW_SYMLINKS)
          if (!completed || reachedLimit) break
        }
      }
    }
  } == null

  return SearchResult(
    items = results.toList(),
    more = timedOut || reachedLimit,
    partialResultReason = if (timedOut) SEARCH_TIMEOUT_PARTIAL_RESULT_REASON else null,
  )
}

private fun extractIndexedFileNamePattern(globPattern: String): String? {
  val lastSegment = globPattern.substringAfterLast('/')
  if (lastSegment.isBlank()) return null
  if (lastSegment == "**" || lastSegment == "*") return null
  return lastSegment
}

private suspend fun processIndexedFileNameMatches(
  fileNamePattern: String,
  scope: GlobalSearchScope,
  processCandidate: (VirtualFile) -> Boolean,
) {
  readAction {
    if (indexOfGlobChar(fileNamePattern) < 0) {
      FilenameIndex.processFilesByName(fileNamePattern, true, scope, Processor { file ->
        processCandidate(file)
      })
      return@readAction
    }

    val fileNameMatcher = createPathMatcher(fileNamePattern)
    FilenameIndex.processAllFileNames(Processor { fileName ->
      val candidateFileName = try {
        Path.of(fileName)
      }
      catch (_: InvalidPathException) {
        return@Processor true
      }
      if (!fileNameMatcher.matches(candidateFileName)) return@Processor true
      FilenameIndex.processFilesByName(fileName, true, scope, Processor { file ->
        processCandidate(file)
      })
    }, scope, null)
  }
}

private fun toGlobPath(relativePath: Path): Path {
  return if (relativePath.fileSystem === DEFAULT_FILE_SYSTEM) relativePath else Path.of(relativePath.toString())
}

/**
 * Normalized include/exclude glob scope for project-relative paths.
 *
 * - [commonDirectory] is the longest shared prefix used for backend narrowing.
 * - [fileFilter] is a best-effort conversion to Find-in-Project file masks.
 */
@ApiStatus.Internal
data class PathScope(
  val includeMatchers: List<PathMatcher>,
  val excludeMatchers: List<PathMatcher>,
  val commonDirectory: Path?,
  val fileFilter: String?,
) {
  fun matches(relativePath: Path): Boolean {
    val matchPath = toGlobPath(relativePath)
    val included = includeMatchers.any { it.matches(matchPath) }
    return included && excludeMatchers.none { it.matches(matchPath) }
  }
}

private data class PathPattern(
  val pattern: String,
  val isExclude: Boolean,
)

/**
 * Builds include/exclude matchers and derive common prefix and file mask.
 */
@ApiStatus.Internal
fun buildPathScope(projectDir: Path, paths: List<String>?): PathScope? {
  if (paths == null) return null
  val normalized = paths.mapNotNull { normalizePattern(it, projectDir) }
  if (normalized.isEmpty()) return null

  val includes = normalized.filterNot { it.isExclude }.map { it.pattern }
  val excludes = normalized.filter { it.isExclude }.map { it.pattern }
  val includePatterns = includes.ifEmpty { listOf("**/*") }
  val includeMatchers = includePatterns.map(::createPathMatcher)
  val excludeMatchers = excludes.map(::createPathMatcher)
  val commonDirectory = computeCommonDirectory(includePatterns)
  val fileFilter = buildFileFilter(includes, excludes)

  return PathScope(includeMatchers, excludeMatchers, commonDirectory, fileFilter)
}

/**
 * Converts simple include/exclude globs into a Find-in-Project file mask string.
 * Complex patterns fall back to post-filtering only.
 */
private fun buildFileFilter(includePatterns: List<String>, excludePatterns: List<String>): String? {
  val includeMasks = mutableListOf<String>()
  var hasNonMaskInclude = false
  for (pattern in includePatterns) {
    val mask = extractFileMask(pattern)
    if (mask == null) {
      hasNonMaskInclude = true
    }
    else {
      includeMasks.add(mask)
    }
  }

  val excludeMasks = excludePatterns.mapNotNull { extractFileMask(it) }.map { "!$it" }
  if (includePatterns.isEmpty() || hasNonMaskInclude) {
    return excludeMasks.distinct().joinToString(",").takeIf { it.isNotEmpty() }
  }

  val masks = (includeMasks + excludeMasks).distinct()
  return masks.joinToString(",").takeIf { it.isNotEmpty() }
}

/**
 * Extracts a file-name mask from a normalized glob when safe.
 */
private fun extractFileMask(pattern: String): String? {
  val lastSegment = pattern.substringAfterLast('/')
  if (lastSegment.isEmpty()) return null
  if (lastSegment == "**") return null
  if (lastSegment.contains("**")) return null
  if (lastSegment.any { it == '{' || it == '}' || it == '[' || it == ']' }) return null
  return lastSegment
}

/**
 * Normalizes a single include/exclude pattern against the project root.
 */
private fun normalizePattern(raw: String, projectDir: Path): PathPattern? {
  var value = raw.trim()
  if (value.isEmpty()) return null

  var isExclude = false
  if (value.startsWith("!")) {
    isExclude = true
    value = value.drop(1).trim()
    if (value.isEmpty()) mcpFail("Exclude pattern is empty")
  }
  val normalized = normalizeGlobPattern(value, projectDir, raw)
  val expanded = expandDirectoryPatternIfNeeded(normalized, projectDir)
  return PathPattern(expanded, isExclude)
}

private fun expandDirectoryPatternIfNeeded(pattern: String, projectDir: Path): String {
  if (indexOfGlobChar(pattern) >= 0) return pattern
  val resolved = projectDir.resolve(pattern).normalize()
  if (!resolved.startsWith(projectDir)) return pattern
  return if (resolved.isDirectory()) "$pattern/**" else pattern
}

/**
 * Normalizes a glob pattern and guards against escaping the project root.
 */
@ApiStatus.Internal
fun normalizeGlobPattern(raw: String, projectDir: Path, originalPattern: String = raw): String {
  var value = raw.trim()
  if (value.isEmpty()) {
    mcpFail("Glob pattern is empty")
  }
  value = FileUtilRt.toSystemIndependentName(value)
  while (value.startsWith("./")) {
    value = value.removePrefix("./")
  }

  if (value.endsWith('/')) {
    value = value.trimEnd('/')
    value = if (value.isEmpty()) "**" else "$value/**"
  }

  if (!value.contains('/')) {
    value = "**/$value"
  }

  value = normalizePathPattern(value, projectDir)
  if (value.isEmpty()) {
    mcpFail("Invalid glob pattern: $originalPattern")
  }
  return value
}

/**
 * Resolves the non-glob prefix to a project-relative path.
 */
private fun normalizePathPattern(pattern: String, projectDir: Path): String {
  val globIndex = indexOfGlobChar(pattern)
  val prefix = if (globIndex < 0) pattern else pattern.substring(0, globIndex)
  val prefixTrimmed = prefix.trimEnd('/')
  if (prefixTrimmed.isEmpty()) {
    if (isAbsolutePattern(pattern)) {
      mcpFail("Specified path '$pattern' points to the location outside of the project directory")
    }
    return pattern
  }

  val prefixPath = try {
    Path.of(prefixTrimmed)
  }
  catch (_: InvalidPathException) {
    mcpFail("Invalid path: $prefixTrimmed")
  }
  val absolutePrefix = if (prefixPath.isAbsolute) prefixPath.normalize() else projectDir.resolve(prefixPath).normalize()
  if (!absolutePrefix.startsWith(projectDir)) {
    mcpFail("Specified path '$pattern' points to the location outside of the project directory")
  }

  val relativePrefix = FileUtilRt.toSystemIndependentName(projectDir.relativize(absolutePrefix).toString())
  val suffix = pattern.substring(prefix.length).trimStart('/')
  return when {
    relativePrefix.isEmpty() -> suffix
    suffix.isEmpty() -> relativePrefix
    else -> "$relativePrefix/$suffix"
  }
}

@Suppress("RedundantIf")
private fun isAbsolutePattern(pattern: String): Boolean {
  if (pattern.startsWith("/")) return true
  return pattern.length >= 3 && pattern[1] == ':' && pattern[2] == '/'
}

private fun indexOfGlobChar(pattern: String): Int {
  for (index in pattern.indices) {
    when (pattern[index]) {
      '*', '?', '[', ']', '{', '}' -> return index
    }
  }
  return -1
}

/**
 * Creates a glob matcher with correct "**" semantics.
 */
private fun createPathMatcher(pattern: String): PathMatcher {
  return try {
    getPathMatcher(pattern, ignorePatternSyntaxException = false)
  }
  catch (_: PatternSyntaxException) {
    mcpFail("Invalid glob pattern: $pattern")
  }
}

/**
 * Computes the longest shared directory prefix across include patterns.
 */
private fun computeCommonDirectory(patterns: List<String>): Path? {
  val prefixes = patterns.mapNotNull(::extractDirectoryPrefix)
  if (prefixes.isEmpty()) return null
  val segments = prefixes.map { it.split('/').filter(String::isNotEmpty) }
  var common = segments.first()
  for (parts in segments.drop(1)) {
    val max = minOf(common.size, parts.size)
    var index = 0
    while (index < max && common[index] == parts[index]) {
      index++
    }
    if (index == 0) return null
    common = common.subList(0, index)
  }
  return if (common.isEmpty()) null else Path.of(common.joinToString("/"))
}

/**
 * Excluded roots as the platform enumerates them: module exclude folders, legacy exclude policies, and every root a
 * `WorkspaceFileIndexContributor` registered as excluded, which is how IDEs without modules exclude their build output.
 * Exclusion patterns and conditions have no URL and are not covered. Only roots present in the VFS are returned, without
 * roots nested under another root; resolving a root URL records at most the root itself.
 */
private suspend fun collectExcludedRoots(project: Project): List<VirtualFile> {
  val excludedUrls = readAction { ProjectManagerEx.getInstanceEx().getAllExcludedUrls(project) }
  @Suppress("SplitModeApiUsage") // the module already resolves VFS files in every toolset
  val virtualFileManager = VirtualFileManager.getInstance()
  val roots = excludedUrls.mapNotNull { url -> virtualFileManager.findFileByUrl(url) }.distinct()
  return roots.filter { root -> roots.none { other -> other != root && VfsUtilCore.isAncestor(other, root, true) } }
}

/**
 * Resolves an excluded root intersected with an optional search root.
 */
private fun resolveExcludedSearchRoot(searchRoot: VirtualFile?, excludedRoot: VirtualFile): VirtualFile? {
  if (searchRoot == null) return excludedRoot
  return when {
    VfsUtilCore.isAncestor(excludedRoot, searchRoot, false) -> searchRoot
    VfsUtilCore.isAncestor(searchRoot, excludedRoot, false) -> excludedRoot
    else -> null
  }
}

/**
 * Extracts the non-glob directory prefix from a pattern for scope narrowing.
 */
private fun extractDirectoryPrefix(pattern: String): String? {
  val globIndex = indexOfGlobChar(pattern)
  val prefix = if (globIndex < 0) pattern else pattern.substring(0, globIndex)
  val trimmed = prefix.trimEnd('/')
  if (trimmed.isEmpty()) return null
  if (globIndex < 0) {
    val slashIndex = trimmed.lastIndexOf('/')
    return if (slashIndex < 0) null else trimmed.substring(0, slashIndex).ifEmpty { null }
  }
  return trimmed
}

/**
 * Resolves an optional root directory to reduce traversal cost.
 */
private fun resolveSearchRoot(
  project: Project,
  pathScope: PathScope?,
  globPattern: String,
): VirtualFile? {
  val candidates = listOfNotNull(
    pathScope?.commonDirectory,
    extractDirectoryPrefix(globPattern)?.let { Path.of(it) },
  )
  if (candidates.isEmpty()) return null
  for (candidate in candidates) {
    val resolved = project.resolveInProject(candidate.pathString)
    if (!resolved.isDirectory()) continue
    val virtualFile = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(resolved)
    if (virtualFile != null) return virtualFile
  }
  return null
}

/**
 * Resolves a directory filter for Find-in-Project from the common prefix.
 */
@ApiStatus.Internal
fun resolveDirectoryFilter(project: Project, pathScope: PathScope?): Path? {
  val commonDirectory = pathScope?.commonDirectory ?: return null
  val resolved = project.resolveInProject(commonDirectory.pathString)
  return resolved.takeIf { it.isDirectory() }
}

/**
 * Validates and clamps the result limit.
 */
@ApiStatus.Internal
fun normalizeLimit(limit: Int): Int {
  if (limit <= 0) mcpFail("limit must be > 0")
  return limit.coerceAtMost(MAX_RESULTS_UPPER_BOUND)
}

@Internal
data class SearchSnippet(
  @JvmField val startLine: Int,
  @JvmField val startColumn: Int,
  @JvmField val endLine: Int,
  @JvmField val endColumn: Int,
)

@Internal
@Serializable
data class SearchItem(
  /*
   * Search results are always serialized as SearchItem objects, so all search_* tools
   * share one stable, predictable schema. This keeps client parsing simple and
   * allows adding optional fields later without breaking existing consumers.
   * For search_file we only populate filePath; other fields remain null
   * because there is no text match to report for pure glob-based file search.
   * Match coordinates use 1-based line/column; end is exclusive.
   * Only search_symbol populates name, presentation and container.
   * Only the compact format populates matchedLine.
   */
  @JvmField val filePath: String,
  @JvmField val startLine: Int? = null,
  @JvmField val startColumn: Int? = null,
  @JvmField val endLine: Int? = null,
  @JvmField val endColumn: Int? = null,
  @JvmField @EncodeDefault(mode = EncodeDefault.Mode.NEVER) val name: String? = null,
  @JvmField @EncodeDefault(mode = EncodeDefault.Mode.NEVER) val presentation: String? = null,
  @JvmField @EncodeDefault(mode = EncodeDefault.Mode.NEVER) val container: String? = null,
  @JvmField @EncodeDefault(mode = EncodeDefault.Mode.NEVER) val matchedLine: String? = null,
) {
  /** Renders the hit as `path:line:column name (container) matchedLine`, without the absent parts. */
  fun toCompactLine(): String = buildString {
    append(filePath)
    if (startLine != null) {
      append(':').append(startLine)
      if (startColumn != null) append(':').append(startColumn)
    }
    if (name != null) append(' ').append(name)
    if (container != null) append(" (").append(container).append(')')
    if (matchedLine != null) append(' ').append(matchedLine)
  }
}

@Internal
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SearchResult(
  @JvmField @EncodeDefault(mode = EncodeDefault.Mode.NEVER) val items: List<SearchItem> = emptyList(),
  @JvmField @EncodeDefault(mode = EncodeDefault.Mode.NEVER) val more: Boolean = false,
  @JvmField @EncodeDefault(mode = EncodeDefault.Mode.NEVER) val partialResultReason: String? = null,
  /** The hits as text lines in the compact format, in place of [items]. */
  @JvmField @EncodeDefault(mode = EncodeDefault.Mode.NEVER) val hits: String? = null,
) {
  fun compactedIfEnabled(): SearchResult {
    if (items.isEmpty() || !isCompactSearchOutput()) return this
    return SearchResult(
      more = more,
      partialResultReason = partialResultReason,
      hits = items.joinToString("\n") { it.toCompactLine() },
    )
  }
}

@Internal
fun buildSearchSnippet(document: Document, textRange: Segment): SearchSnippet {
  val startOffset = textRange.startOffset
  val endOffset = textRange.endOffset
  val startLineNumber = document.getLineNumber(startOffset)
  val startLineStartOffset = document.getLineStartOffset(startLineNumber)
  val endLineNumber = document.getLineNumber(endOffset)
  val endLineStartOffset = document.getLineStartOffset(endLineNumber)
  return SearchSnippet(
    startLine = startLineNumber + 1,
    startColumn = startOffset - startLineStartOffset + 1,
    endLine = endLineNumber + 1,
    endColumn = endOffset - endLineStartOffset + 1,
  )
}
