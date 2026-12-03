// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.github.api.data

import com.fasterxml.jackson.annotation.JsonProperty
import com.intellij.collaboration.api.dto.GraphQLFragment
import com.intellij.collaboration.api.dto.GraphQLNodesDTO
import com.intellij.openapi.util.NlsSafe
import java.util.Date

@GraphQLFragment("/graphql/fragment/commit.graphql")
class GHCommit(id: String,
               oid: String,
               abbreviatedOid: String,
               url: String,
               @NlsSafe message: String,
               author: GHGitActor?,
               val committer: GHGitActor?,
               val committedDate: Date,
               @JsonProperty("parents") parents: GraphQLNodesDTO<GHCommitHash>)
  : GHCommitShort(id, oid, abbreviatedOid, url, message, author) {

  val parents = parents.nodes
}