// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.authentication

import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.gitlab.api.GitLabServerPath

/**
 * Runs the OAuth authorization of the IDE in a GitLab server and gives the tokens.
 *
 * The backend registers this application service.
 */
@ApiStatus.Internal
interface GitLabOAuthAuthorizer {
  /**
   * Opens the authorization page of [server] in the browser and waits until the user authorizes the IDE.
   * Then it exchanges the authorization code for the tokens.
   *
   * @param clientId the id of the OAuth application on [server]
   * @param rootNamespaceId the id of the top-level group that the authorization page suggests, or `null`
   * @throws GitLabOAuthFlowException when the authorization or the token exchange fails
   */
  suspend fun authorize(server: GitLabServerPath, clientId: String, rootNamespaceId: Int?): GitLabCredentials.OAuth

  /**
   * Runs [authorize] for gitlab.com with the OAuth application of the IDE.
   *
   * @throws GitLabOAuthFlowException when the authorization or the token exchange fails
   */
  suspend fun authorizeToGitLabDotCom(rootNamespaceId: Int?): GitLabCredentials.OAuth
}
