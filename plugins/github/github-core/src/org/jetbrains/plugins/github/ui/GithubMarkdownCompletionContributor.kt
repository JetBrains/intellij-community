// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.github.ui

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionInitializationContext.DUMMY_IDENTIFIER_TRIMMED
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.PrioritizedLookupElement
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.collaboration.api.graphql.GraphQLFileNotFoundException
import com.intellij.collaboration.ui.codereview.avatar.Avatar
import com.intellij.collaboration.util.IncrementallyComputedValue
import com.intellij.collaboration.util.consumeIncrementally
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.runBlockingCancellable
import com.intellij.openapi.project.DumbAware
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.plugins.github.api.data.GHUser
import org.jetbrains.plugins.github.exceptions.GithubJsonException
import org.jetbrains.plugins.github.pullrequest.ui.comment.GHViewModelWithTextCompletion
import org.jetbrains.plugins.github.ui.icons.GHAvatarIconsProvider
import java.io.IOException

private val LOG: Logger = logger<GithubMarkdownCompletionContributor>()

internal class GithubMarkdownCompletionContributor : CompletionContributor(), DumbAware {

  override fun fillCompletionVariants(
    parameters: CompletionParameters,
    result: CompletionResultSet,
  ) {
    val vmWithTextCompletion = parameters.editor.getUserData(GHViewModelWithTextCompletion.MENTIONS_COMPLETION_KEY) ?: return

    vmWithTextCompletion.withMentionCompletionModel { vm ->
      val text = parameters.position.text.substringBefore(DUMMY_IDENTIFIER_TRIMMED).takeLastWhile { !it.isWhitespace() }

      if (!text.startsWith("@")) return@withMentionCompletionModel

      val customResult = result.withPrefixMatcher(text).caseInsensitive()

      runBlockingCancellable {
        processUsers(vm.pullRequestParticipants, vm.avatarIconsProvider, customResult, 10.0)
        processUsers(vm.mentionableUsers, vm.avatarIconsProvider, customResult, 1.0)
      }
    }
  }

  private suspend fun processUsers(
    users: StateFlow<IncrementallyComputedValue<List<GHUser>>>,
    avatarIconsProvider: GHAvatarIconsProvider,
    customResult: CompletionResultSet,
    priority: Double,
  ) {
    users.consumeIncrementally(
      batchConsumer = { users ->
        customResult.addAllElements(users.map { createLookupElement(avatarIconsProvider, it, priority) })
      },
      onError = ::reportError,
    )
  }

  /**
   * An API error is no defect of the IDE, so it doesn't get an error report.
   */
  private fun reportError(error: Throwable) {
    val message = "Error fetching GitHub users for completion"
    when (error) {
      is GraphQLFileNotFoundException, is GithubJsonException -> LOG.error(message, error)
      is IOException -> LOG.warn(message, error)
      else -> LOG.error(message, error)
    }
  }

  private fun createLookupElement(
    avatarIconsProvider: GHAvatarIconsProvider,
    user: GHUser,
    priority: Double,
  ): LookupElement {
    val icon = avatarIconsProvider.getIcon(user.avatarUrl, Avatar.Sizes.SMALL)
    val elementBuilder =
      LookupElementBuilder.create(user, "@${user.login}")
        .withIcon(icon)
        .withTailText(user.name)
        .withPresentableText("@${user.login} ")
        .withInsertHandler { context, _ ->
          val offset = context.selectionEndOffset
          if (context.selectionEndOffset == context.document.charsSequence.length || context.document.charsSequence[offset] != ' ') {
            context.document.insertString(offset, " ")
            context.editor.caretModel.moveToOffset(offset + 1)
          }
        }

    val element = user.name?.takeIf { it.isNotBlank() }?.let { elementBuilder.withLookupString("@$it") } ?: elementBuilder
    return PrioritizedLookupElement.withPriority(element, priority)
  }
}