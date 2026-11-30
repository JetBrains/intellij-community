// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.authentication

import org.jetbrains.plugins.gitlab.api.GitLabServerPath

/**
 * The OAuth authorization of the backend, which [GitLabOAuthService] runs.
 */
internal class BackendGitLabOAuthAuthorizer : GitLabOAuthAuthorizer {
  override suspend fun authorize(server: GitLabServerPath, clientId: String, rootNamespaceId: Int?): GitLabCredentials.OAuth =
    GitLabOAuthService.instance.authorize(server, clientId, rootNamespaceId)

  override suspend fun authorizeToGitLabDotCom(rootNamespaceId: Int?): GitLabCredentials.OAuth =
    GitLabOAuthService.instance.authorizeToGitLabDotCom(rootNamespaceId)
}
