// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.ui.codereview.commits

import com.intellij.openapi.util.NlsSafe
import com.intellij.vcs.log.Hash
import com.intellij.vcs.log.VcsUser
import org.jetbrains.annotations.ApiStatus

/**
 * A commit of a code review. The commit list and the creation of a review read it.
 *
 * The list shows the [subject], the [author] and the [commitTime]. The creation of a review can read the
 * [fullMessage]. Two commits with the same [hash] are equal, so the list keeps its selection when it gets the commits
 * again. Create an instance with [create].
 */
@ApiStatus.NonExtendable
interface CodeReviewCommit {
  val hash: Hash
  val subject: @NlsSafe String

  /**
   * The whole message of the commit: the [subject] and the body.
   */
  val fullMessage: @NlsSafe String
  val author: VcsUser

  /**
   * The time of the commit, in milliseconds since the epoch.
   */
  val commitTime: Long

  companion object {
    fun create(
      hash: Hash,
      subject: @NlsSafe String,
      fullMessage: @NlsSafe String,
      author: VcsUser,
      commitTime: Long,
    ): CodeReviewCommit = CodeReviewCommitImpl(hash, subject, fullMessage, author, commitTime)
  }
}

private class CodeReviewCommitImpl(
  override val hash: Hash,
  override val subject: @NlsSafe String,
  override val fullMessage: @NlsSafe String,
  override val author: VcsUser,
  override val commitTime: Long,
) : CodeReviewCommit {
  override fun equals(other: Any?): Boolean = this === other || other is CodeReviewCommitImpl && hash == other.hash

  override fun hashCode(): Int = hash.hashCode()

  override fun toString(): String = "CodeReviewCommit(${hash.toShortString()})"
}
