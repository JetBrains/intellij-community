// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.github.pullrequest.data

import org.jetbrains.plugins.github.api.GHGQLRequests
import org.jetbrains.plugins.github.api.GHRepositoryCoordinates
import org.jetbrains.plugins.github.api.GithubApiRequestExecutor
import org.jetbrains.plugins.github.api.data.GHReaction
import org.jetbrains.plugins.github.api.data.GHReactionContent
import org.jetbrains.plugins.github.api.data.request.GithubRequestPagination

internal interface GHReactionsService {
  /**
   * Loads the reactions of the subjects, mapped by the subject ID.
   */
  suspend fun loadReactions(subjectIds: Collection<String>): Map<String, List<GHReaction>>

  suspend fun addReaction(subjectId: String, reaction: GHReactionContent): GHReaction
  suspend fun removeReaction(subjectId: String, reaction: GHReactionContent): GHReaction
}

internal class GHReactionsServiceImpl(
  private val requestExecutor: GithubApiRequestExecutor,
  private val repository: GHRepositoryCoordinates
) : GHReactionsService {
  override suspend fun loadReactions(subjectIds: Collection<String>): Map<String, List<GHReaction>> =
    subjectIds.chunked(GithubRequestPagination.DEFAULT_PAGE_SIZE).flatMap { ids ->
      requestExecutor.execute(GHGQLRequests.Comment.findReactions(repository.serverPath, ids)).nodes
    }.associate { it.id to it.reactions.nodes }

  override suspend fun addReaction(subjectId: String, reaction: GHReactionContent): GHReaction {
    val request = GHGQLRequests.Comment.addReaction(repository.serverPath, subjectId, reaction)
    return requestExecutor.execute(request)
  }

  override suspend fun removeReaction(subjectId: String, reaction: GHReactionContent): GHReaction {
    val request = GHGQLRequests.Comment.removeReaction(repository.serverPath, subjectId, reaction)
    return requestExecutor.execute(request)
  }
}