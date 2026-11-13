// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.search

import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.components.service
import com.intellij.platform.searchEverywhere.SeFilterState
import com.intellij.platform.searchEverywhere.SeParams
import com.intellij.platform.searchEverywhere.SeTypeFilterKeys
import com.intellij.platform.searchEverywhere.providers.SeEverywhereFilterImpl
import com.intellij.platform.searchEverywhere.providers.target.SeTargetsFilter
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.vcs.log.VcsCommitMetadata
import com.intellij.vcs.log.VcsRef
import com.intellij.vcs.log.data.VcsLogData
import com.intellij.vcs.log.impl.VcsProjectLog
import git4idea.log.refreshAndWait
import git4idea.search.GitSearchEverywhereItemType.COMMIT_BY_HASH
import git4idea.search.GitSearchEverywhereItemType.COMMIT_BY_MESSAGE
import git4idea.search.GitSearchEverywhereItemType.LOCAL_BRANCH
import git4idea.test.GitSingleRepoContext
import git4idea.test.branch
import git4idea.test.commit
import git4idea.test.file
import git4idea.test.git
import git4idea.test.gitSingleRepoContextFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
internal class SeGitItemsProviderTest {
  private val contextFixture = gitSingleRepoContextFixture()
  private val context: GitSingleRepoContext get() = contextFixture.get()

  @BeforeEach
  fun setUp() {
    VcsLogData.getIndexingRegistryValue().setValue(true)
    assertThat(VcsProjectLog.ensureLogCreated(context.project)).isTrue()
  }

  @AfterEach
  fun tearDown() {
    VcsLogData.getIndexingRegistryValue().resetToDefault()
  }

  @Test
  fun `finds a local branch by a part of its name`(): Unit = with(context) {
    repo.branch("feature-search")
    refreshLog()

    val found = search("search", gitTabFilter(LOCAL_BRANCH))

    assertThat(found.map { (it.rawObject as VcsRef).name }).containsExactly("feature-search")
    assertThat(found.map { it.weight() }).containsOnly(LOCAL_BRANCH.weight)
  }

  @Test
  fun `finds a commit by the start of its hash`(): Unit = with(context) {
    file("1.txt").create("content").add()
    val hash = repo.commit("add a file")
    refreshLog()

    val found = search(hash.substring(0, 8), gitTabFilter(COMMIT_BY_HASH))

    assertThat(found.map { (it.rawObject as VcsCommitMetadata).id.asString() }).containsExactly(hash)
  }

  @Test
  fun `finds commits by a part of the message`(): Unit = with(context) {
    file("1.txt").create("content").add()
    val first = repo.commit("fix the search")
    file("2.txt").create("content").add()
    repo.commit("add a file")
    file("3.txt").create("content").add()
    val second = repo.commit("speed up the search")
    refreshLog(waitIndexFinishing = true)

    val found = search("search", gitTabFilter(COMMIT_BY_MESSAGE))

    assertThat(found.map { (it.rawObject as VcsCommitMetadata).id.asString() }).containsExactlyInAnyOrder(first, second)
    assertThat(found.map { it.weight() }).containsOnly(COMMIT_BY_MESSAGE.weight)
  }

  @Test
  fun `finds commits by a part of the message that has no trigram`(): Unit = with(context) {
    // Without a trigram, the index reads all messages under the lock of its storage.
    repeat(50) { repo.git("commit --allow-empty -m 'release 1.0 part $it'") }
    refreshLog(waitIndexFinishing = true)
    // The details then come from the index, not from the cache.
    VcsProjectLog.getInstance(project).dataManager!!.topCommitsCache.clear()

    val found = search("1.0", gitTabFilter(COMMIT_BY_MESSAGE))

    assertThat(found).hasSize(50)
  }

  @Test
  fun `finds nothing for an empty pattern`(): Unit = with(context) {
    repo.branch("feature-search")
    refreshLog()

    assertThat(search("", allTabFilter(), isAllTab = true)).isEmpty()
    assertThat(search("", gitTabFilter(LOCAL_BRANCH))).isEmpty()
    assertThat(savedVisibleTypes()).containsExactly(LOCAL_BRANCH)
  }

  @Test
  fun `skips a type that is hidden`(): Unit = with(context) {
    repo.branch("feature-search")
    refreshLog()

    assertThat(search("search", gitTabFilter(COMMIT_BY_HASH))).isEmpty()
  }

  @Test
  fun `stops when the collector returns false`(): Unit = with(context) {
    repo.branch("feature-search-1")
    repo.branch("feature-search-2")
    refreshLog()

    val found = search("search", gitTabFilter(LOCAL_BRANCH), maxCount = 1)

    assertThat(found).hasSize(1)
  }

  @Test
  fun `stops the message search when the collector returns false`(): Unit = with(context) {
    // More matches than one chunk of the details.
    repeat(50) { repo.git("commit --allow-empty -m 'search commit $it'") }
    refreshLog(waitIndexFinishing = true)

    val found = search("search", gitTabFilter(COMMIT_BY_MESSAGE), maxCount = 1)

    assertThat(found).hasSize(1)
  }

  @Test
  fun `saves the types that the Git tab shows`(): Unit = with(context) {
    repo.branch("feature-search")
    refreshLog()

    search("search", gitTabFilter(LOCAL_BRANCH))

    assertThat(savedVisibleTypes()).containsExactly(LOCAL_BRANCH)
    val states = timeoutRunBlocking { provider(isAllTab = false).getTypeVisibilityStates(SeTypeFilterKeys.DEFAULT) }
    assertThat(states.filter { it.isEnabled }.map { it.name }).containsExactly(LOCAL_BRANCH.displayName)
  }

  @Test
  fun `a tab without the type filter shows every type and keeps the saved types`(): Unit = with(context) {
    repo.branch("feature-search")
    refreshLog()
    search("search", gitTabFilter(COMMIT_BY_HASH))

    val found = search("search", tabFilterWithoutTypeFilter())

    assertThat(found.map { (it.rawObject as VcsRef).name }).containsExactly("feature-search")
    assertThat(savedVisibleTypes()).containsExactly(COMMIT_BY_HASH)
  }

  @Test
  fun `the All tab shows every type and keeps the saved types`(): Unit = with(context) {
    repo.branch("feature-search")
    refreshLog()
    search("search", gitTabFilter(COMMIT_BY_HASH))

    val found = search("search", allTabFilter(), isAllTab = true)

    assertThat(found.map { (it.rawObject as VcsRef).name }).containsExactly("feature-search")
    assertThat(savedVisibleTypes()).containsExactly(COMMIT_BY_HASH)
  }

  private fun GitSingleRepoContext.refreshLog(waitIndexFinishing: Boolean = false) {
    repo.update()
    VcsProjectLog.getInstance(project).dataManager!!.refreshAndWait(repo, waitIndexFinishing)
  }

  private fun GitSingleRepoContext.savedVisibleTypes(): List<GitSearchEverywhereItemType> {
    val configuration = project.service<GitSearchEverywhereFilterConfiguration>()
    return GitSearchEverywhereItemType.entries.filter { configuration.isVisible(it) }
  }

  /** The filter state that the Git tab sends when only [visibleTypes] are on. */
  private fun gitTabFilter(vararg visibleTypes: GitSearchEverywhereItemType): SeFilterState {
    val hiddenTypes = GitSearchEverywhereItemType.entries.filter { it !in visibleTypes }.map { it.displayName }
    return SeTargetsFilter(null, false, mapOf(SeTypeFilterKeys.DEFAULT to hiddenTypes)).toState()
  }

  /** The filter state that the Git tab sends when `SeTabsCustomizer` turns off its type filter. */
  private fun tabFilterWithoutTypeFilter(): SeFilterState = SeTargetsFilter(null, false, emptyMap()).toState()

  private fun allTabFilter(): SeFilterState =
    SeEverywhereFilterImpl(isAllTab = true, isEverywhere = false, disabledProviderIds = emptyList()).toState()

  private suspend fun GitSingleRepoContext.provider(isAllTab: Boolean): SeGitItemsProvider =
    SeGitProviderFactory().getItemsProvider(project, DataContext.EMPTY_CONTEXT, isAllTab) as SeGitItemsProvider

  private fun GitSingleRepoContext.search(
    pattern: String,
    filter: SeFilterState,
    maxCount: Int = Int.MAX_VALUE,
    isAllTab: Boolean = false,
  ): List<SeGitItem> = timeoutRunBlocking {
    val found = ArrayList<SeGitItem>()
    provider(isAllTab).collectItems(SeParams(pattern, filter)) { item ->
      found.add(item as SeGitItem)
      found.size < maxCount
    }
    found
  }
}
