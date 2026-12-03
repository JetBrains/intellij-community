// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.github.api.data

import com.intellij.collaboration.api.dto.GraphQLFragment
import com.intellij.collaboration.ui.codereview.commits.splitCommitMessage
import com.intellij.openapi.util.NlsSafe

/**
 * The `messageHeadline` and `messageBody` fields of the API cut a long first line, so the class splits the [message] itself.
 */
@GraphQLFragment("/graphql/fragment/commitShort.graphql")
open class GHCommitShort(id: String,
                         oid: String,
                         abbreviatedOid: String,
                         val url: String,
                         /** The full commit message. */
                         val message: @NlsSafe String,
                         val author: GHGitActor?)
  : GHCommitHash(id, oid, abbreviatedOid) {

  private val splitMessage = splitCommitMessage(message)

  /** The first line of the commit message. */
  val messageHeadline: @NlsSafe String get() = splitMessage.first

  /** The commit message after the first line, without the empty lines around it. */
  val messageBody: @NlsSafe String get() = splitMessage.second
}