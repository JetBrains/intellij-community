// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.merge

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import git4idea.GitRevisionNumber
import git4idea.repo.GitRepositoryManager

/**
 * Keeps the [GitMergeRevisions] of each root, so that the loads of the files of a root read them once. The revisions of a root stay while
 * the repository has the same HEAD.
 */
internal class GitMergeRevisionsCache(private val project: Project, private val repositoryManager: GitRepositoryManager) {
  private val revisionsByRoot = HashMap<VirtualFile, RootRevisions>()

  @Synchronized
  fun get(root: VirtualFile): GitMergeRevisions {
    val head = repositoryManager.getRepositoryForRoot(root)?.currentRevision
    revisionsByRoot[root]?.takeIf { it.head == head }?.let { return it.revisions }
    return GitMergeUtil.loadMergeRevisions(project, root).also { revisionsByRoot[root] = RootRevisions(head, it) }
  }
}

/**
 * The revisions of the merge in a root. The conflicted files of the root share them.
 *
 * @property yours the HEAD revision, or null when it does not resolve.
 * @property theirs the revision that the merge, the cherry-pick or the rebase applies, or null when it is unknown.
 * @property original the merge base of [yours] and [theirs], or null when it is unknown.
 */
internal class GitMergeRevisions(val yours: GitRevisionNumber?, val theirs: GitRevisionNumber?, val original: GitRevisionNumber?)

/** The [revisions] of the merge in a root, read while the repository had the [head]. */
private class RootRevisions(val head: String?, val revisions: GitMergeRevisions)
