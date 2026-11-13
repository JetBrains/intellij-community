// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.search

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.platform.searchEverywhere.SeFilterState
import com.intellij.platform.searchEverywhere.SeItem
import com.intellij.platform.searchEverywhere.SeItemsProvider
import com.intellij.platform.searchEverywhere.SeParams
import com.intellij.platform.searchEverywhere.SeTypeFilterKeys
import com.intellij.platform.searchEverywhere.SeTypeVisibilityStateProvider
import com.intellij.platform.searchEverywhere.presentations.SeItemPresentation
import com.intellij.platform.searchEverywhere.providers.target.SeTargetsFilter
import com.intellij.platform.searchEverywhere.providers.target.SeTypeVisibilityStatePresentation
import com.intellij.psi.codeStyle.NameUtil
import com.intellij.util.text.matching.MatchingMode
import com.intellij.vcs.git.SeGitProviderIdUtils
import com.intellij.vcs.log.VcsCommitMetadata
import com.intellij.vcs.log.VcsRef
import com.intellij.vcs.log.data.VcsLogData
import com.intellij.vcs.log.data.VcsLogGraphData
import com.intellij.vcs.log.data.index.IndexDataGetter
import com.intellij.vcs.log.impl.VcsProjectLog
import com.intellij.vcs.log.util.containsAll
import com.intellij.vcs.log.visible.filters.VcsLogFilterObject
import git4idea.GitUtil
import git4idea.GitVcs
import git4idea.i18n.GitBundle
import git4idea.log.GitRefManager
import git4idea.repo.GitRepositoryManager
import git4idea.search.GitSearchEverywhereItemType.COMMIT_BY_HASH
import git4idea.search.GitSearchEverywhereItemType.COMMIT_BY_MESSAGE
import git4idea.search.GitSearchEverywhereItemType.LOCAL_BRANCH
import git4idea.search.GitSearchEverywhereItemType.REMOTE_BRANCH
import git4idea.search.GitSearchEverywhereItemType.TAG
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import it.unimi.dsi.fastutil.ints.IntArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.Nls
import java.util.EnumSet
import kotlin.time.Duration.Companion.seconds

/** A [VcsRef] or a [VcsCommitMetadata] that [SeGitItemsProvider] found. */
internal class SeGitItem(
  override val rawObject: Any,
  private val type: GitSearchEverywhereItemType,
  private val project: Project,
) : SeItem {
  override fun weight(): Int = type.weight
  override suspend fun presentation(): SeItemPresentation = SeGitPresentationProvider.getPresentation(rawObject, project)
}

/** Finds the Git objects for the All tab when [isAllTab] is `true`, and for the Git tab when it is `false`. */
internal class SeGitItemsProvider(
  private val project: Project,
  private val isAllTab: Boolean,
) : SeItemsProvider, SeTypeVisibilityStateProvider {
  override val id: String get() = SeGitProviderIdUtils.GIT_OBJECTS_ID
  override val displayName: @Nls String get() = GitBundle.message("search.everywhere.group.name")

  private val filterConfiguration: GitSearchEverywhereFilterConfiguration
    get() = project.service<GitSearchEverywhereFilterConfiguration>()

  override suspend fun collectItems(params: SeParams, collector: SeItemsProvider.Collector) {
    search(params.inputQuery, visibleTypes(params.filter), collector)
  }

  /**
   * The All tab shows every type. The Git tab sends its type filter, and this provider saves it.
   * A Git tab without the type filter sends no hidden types, and it shows every type.
   */
  private fun visibleTypes(filter: SeFilterState): Set<GitSearchEverywhereItemType> {
    if (isAllTab) return EnumSet.allOf(GitSearchEverywhereItemType::class.java)

    val hiddenTypeNames = SeTargetsFilter.from(filter).hiddenTypes[SeTypeFilterKeys.DEFAULT]
                          ?: return EnumSet.allOf(GitSearchEverywhereItemType::class.java)
    saveHiddenTypes(hiddenTypeNames)
    return GitSearchEverywhereItemType.entries.filterTo(EnumSet.noneOf(GitSearchEverywhereItemType::class.java)) {
      it.displayName !in hiddenTypeNames
    }
  }

  private fun saveHiddenTypes(hiddenTypeNames: List<String>) {
    val configuration = filterConfiguration
    for (type in GitSearchEverywhereItemType.entries) {
      val isVisible = type.displayName !in hiddenTypeNames
      if (configuration.isVisible(type) != isVisible) {
        configuration.setVisible(type, isVisible)
      }
    }
  }

  /** Stops when [collector] returns `false`. */
  private suspend fun search(pattern: String, visibleTypes: Set<GitSearchEverywhereItemType>, collector: SeItemsProvider.Collector) {
    if (pattern.isEmpty()) return
    if (!ProjectLevelVcsManager.getInstance(project).checkVcsIsActive(GitVcs.NAME)) return

    val dataManager = VcsProjectLog.getInstance(project).logManager?.dataManager ?: return
    val graphData = awaitFullGraphData(dataManager) ?: return

    suspend fun put(item: Any, type: GitSearchEverywhereItemType): Boolean = collector.put(SeGitItem(item, type, project))

    if (COMMIT_BY_HASH in visibleTypes && pattern.length >= MIN_HASH_LENGTH && GitUtil.isPossibleHash(pattern)) {
      val commit = findCommitByHash(dataManager, graphData, pattern)
      if (commit != null && !put(commit, COMMIT_BY_HASH)) return
    }

    val matcher = NameUtil.buildMatcher("*$pattern")
      .withMatchingMode(MatchingMode.IGNORE_CASE)
      .typoTolerant()
      .build()

    for (ref in graphData.refsModel.allRefs()) {
      currentCoroutineContext().ensureActive()
      val type = when (ref.type) {
        GitRefManager.LOCAL_BRANCH, GitRefManager.HEAD -> LOCAL_BRANCH
        GitRefManager.REMOTE_BRANCH -> REMOTE_BRANCH
        GitRefManager.TAG -> TAG
        else -> continue
      }
      if (type in visibleTypes && matcher.matches(ref.name) && !put(ref, type)) return
    }

    if (COMMIT_BY_MESSAGE in visibleTypes && Registry.`is`("git.search.everywhere.commit.by.message")) {
      if (pattern.length < MIN_MESSAGE_PATTERN_LENGTH) return

      val index = dataManager.index
      val allRootsIndexed = GitRepositoryManager.getInstance(project).repositories.all { index.isIndexed(it.root) }
      if (!allRootsIndexed) return
      val dataGetter = index.dataGetter ?: return

      searchByMessage(pattern, dataManager, dataGetter) { put(it, COMMIT_BY_MESSAGE) }
    }
  }

  /**
   * Puts the commits whose message matches [pattern], in the order of the index scan.
   * The scan stops when [put] returns `false`.
   *
   * The scan must not wait for [put]. It can hold the lock of the index storage, and [loadCommits] needs the same lock.
   */
  private suspend fun searchByMessage(
    pattern: String,
    dataManager: VcsLogData,
    dataGetter: IndexDataGetter,
    put: suspend (VcsCommitMetadata) -> Boolean,
  ): Unit = coroutineScope {
    val commits = Channel<Int>(Channel.UNLIMITED)
    val scan = launch(Dispatchers.IO) {
      try {
        coroutineToIndicator {
          dataGetter.filterMessages(VcsLogFilterObject.fromPattern(pattern)) { commit ->
            ProgressManager.checkCanceled()
            commits.trySend(commit)
          }
        }
      }
      finally {
        commits.close()
      }
    }

    try {
      while (true) {
        val chunk = IntArrayList(COMMITS_CHUNK_SIZE)
        chunk.add(commits.receiveCatching().getOrNull() ?: break)
        while (chunk.size < COMMITS_CHUNK_SIZE) {
          chunk.add(commits.tryReceive().getOrNull() ?: break)
        }
        for (details in loadCommits(dataManager, chunk)) {
          if (!put(details)) return@coroutineScope
        }
      }
    }
    finally {
      scan.cancel()
    }
  }

  private suspend fun awaitFullGraphData(dataManager: VcsLogData): VcsLogGraphData? {
    if (!Registry.`is`("vcs.log.keep.up.to.date")) return null
    while (true) {
      val graphData = dataManager.graphData
      if (graphData.isFull) return graphData
      delay(1.seconds)
    }
  }

  private suspend fun findCommitByHash(dataManager: VcsLogData, graphData: VcsLogGraphData, hash: String): VcsCommitMetadata? {
    val storage = dataManager.storage
    val commitIndex = coroutineToIndicator {
      storage.findCommitId {
        ProgressManager.checkCanceled()
        it.hash.asString().startsWith(hash, true) && graphData.containsAll(listOf(it), storage)
      }?.let { storage.getCommitIndex(it.hash, it.root) }
    } ?: return null
    return loadCommits(dataManager, listOf(commitIndex)).firstOrNull()
  }

  /** Loads the details of [commits], in the order of [commits]. */
  private suspend fun loadCommits(dataManager: VcsLogData, commits: List<Int>): List<VcsCommitMetadata> =
    coroutineToIndicator { indicator ->
      val details = Int2ObjectOpenHashMap<VcsCommitMetadata>()
      dataManager.miniDetailsGetter.loadCommitsDataSynchronously(commits, indicator) { commit, metadata ->
        details.put(commit, metadata)
      }
      commits.mapNotNull { details.get(it) }
    }

  override suspend fun itemSelected(item: SeItem, modifiers: Int, searchText: String): Boolean {
    val (hash, root) = when (val rawObject = (item as? SeGitItem)?.rawObject) {
      is VcsRef -> rawObject.commitHash to rawObject.root
      is VcsCommitMetadata -> rawObject.id to rawObject.root
      else -> return false
    }

    withContext(Dispatchers.EDT) {
      VcsProjectLog.showRevisionInMainLog(project, root, hash)
    }
    return true
  }

  override suspend fun canBeShownInFindResults(): Boolean = false

  override suspend fun getTypeVisibilityStates(key: String): List<SeTypeVisibilityStatePresentation> {
    if (key != SeTypeFilterKeys.DEFAULT) return emptyList()

    val configuration = filterConfiguration
    return GitSearchEverywhereItemType.entries.map {
      SeTypeVisibilityStatePresentation(it.displayName, null, configuration.isVisible(it))
    }
  }

  override fun dispose() {}

  private companion object {
    const val MIN_HASH_LENGTH = 7
    const val MIN_MESSAGE_PATTERN_LENGTH = 3
    const val COMMITS_CHUNK_SIZE = 20
  }
}
