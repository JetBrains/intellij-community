// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea

import com.intellij.openapi.util.registry.Registry
import com.intellij.util.containers.HashingStrategy
import com.intellij.util.containers.Interner
import com.intellij.util.containers.WeakInterner
import git4idea.GitReference.Companion.BRANCH_NAME_HASHING_STRATEGY
import git4idea.repo.GitRemote
import org.jetbrains.annotations.ApiStatus

/**
 * Reuses structurally equal git ref objects across repositories and models.
 *
 * The projects over the working trees of one repository hold equal ref sets.
 * The frontend repository model holds a copy of the backend ref sets.
 * The interner keeps one instance of each ref for all of them.
 *
 * [GitRemote.equals] compares only the name.
 * So the interner compares the full remote content instead.
 * A remote with an edited url gets its own instance, and the stale one is collected.
 */
@ApiStatus.Internal
object GitRefsInterner {
  private val remotes = WeakInterner(object : HashingStrategy<GitRemote> {
    override fun hashCode(o: GitRemote?): Int = o?.name?.hashCode() ?: 0
    override fun equals(a: GitRemote?, b: GitRemote?): Boolean = a === b || (a != null && b != null && remoteContentEquals(a, b))
  })

  private val remoteBranches = WeakInterner(object : HashingStrategy<GitStandardRemoteBranch> {
    override fun hashCode(o: GitStandardRemoteBranch?): Int = if (o == null) 0 else BRANCH_NAME_HASHING_STRATEGY.hashCode(o.name)
    override fun equals(a: GitStandardRemoteBranch?, b: GitStandardRemoteBranch?): Boolean =
      a === b ||
      (a != null && b != null &&
       BRANCH_NAME_HASHING_STRATEGY.equals(a.nameForRemoteOperations, b.nameForRemoteOperations) &&
       remoteContentEquals(a.remote, b.remote))
  })

  // GitLocalBranch and GitStandardLocalBranch with one name are equal, so the strategy also compares the classes
  private val localBranches = WeakInterner(object : HashingStrategy<GitStandardLocalBranch> {
    override fun hashCode(o: GitStandardLocalBranch?): Int = if (o == null) 0 else BRANCH_NAME_HASHING_STRATEGY.hashCode(o.name)
    override fun equals(a: GitStandardLocalBranch?, b: GitStandardLocalBranch?): Boolean =
      a === b || (a != null && b != null && a.javaClass == b.javaClass && BRANCH_NAME_HASHING_STRATEGY.equals(a.name, b.name))
  })

  private val tags: Interner<GitTag> = Interner.createWeakInterner()

  @JvmStatic
  fun intern(remote: GitRemote): GitRemote = if (isEnabled) remotes.intern(remote) else remote

  /**
   * The remote of the given branch must be interned first: the first seen branch becomes the canonical instance.
   */
  @JvmStatic
  fun intern(branch: GitStandardRemoteBranch): GitStandardRemoteBranch = if (isEnabled) remoteBranches.intern(branch) else branch

  @JvmStatic
  fun <T : GitStandardLocalBranch> intern(branch: T): T {
    if (!isEnabled) return branch
    @Suppress("UNCHECKED_CAST")
    return localBranches.intern(branch) as T
  }

  @JvmStatic
  fun intern(tag: GitTag): GitTag = if (isEnabled) tags.intern(tag) else tag

  private val isEnabled: Boolean
    get() = Registry.`is`("git.intern.refs", true)

  private fun remoteContentEquals(a: GitRemote, b: GitRemote): Boolean =
    a.name == b.name &&
    a.urls == b.urls &&
    a.pushUrls == b.pushUrls &&
    a.fetchRefSpecs == b.fetchRefSpecs &&
    a.pushRefSpecs == b.pushRefSpecs
}
