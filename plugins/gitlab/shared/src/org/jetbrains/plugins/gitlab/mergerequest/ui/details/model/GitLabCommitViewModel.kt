// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui.details.model

import java.util.Date
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.gitlab.mergerequest.data.GitLabCommit
import org.jetbrains.plugins.gitlab.ui.GitLabMarkdownToHtmlConverter


@ApiStatus.Internal
class GitLabCommitViewModel(
  model: GitLabCommit,
  private val htmlConverter: GitLabMarkdownToHtmlConverter
) {
  val sha: String = model.sha
  val shortId: String = model.shortId

  val author: String = model.author?.name ?: model.authorName
  val authoredDate: Date = model.authoredDate

  val titleHtml: String? = model.fullTitle?.let {
    htmlConverter.convertToHtml(it)
  }
  val descriptionHtml: String? = model.description?.removePrefix(model.fullTitle.orEmpty())?.let {
    htmlConverter.convertToHtml(it)
  }
}