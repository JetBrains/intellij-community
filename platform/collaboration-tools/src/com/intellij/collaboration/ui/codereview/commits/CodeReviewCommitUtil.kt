// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.ui.codereview.commits

import com.intellij.vcs.log.VcsCommitMetadata

/**
 * Gives the [CodeReviewCommit] of this commit for the commit list of a code review.
 */
fun VcsCommitMetadata.toCodeReviewCommit(): CodeReviewCommit =
  CodeReviewCommit.create(id, subject, fullMessage, author, commitTime)
