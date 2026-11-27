// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.authentication

import com.intellij.collaboration.auth.ui.login.LoginException
import com.intellij.collaboration.messages.CollaborationToolsBundle
import com.intellij.collaboration.ui.ExceptionUtil
import com.intellij.collaboration.ui.codereview.list.error.ErrorStatusPresenter
import com.intellij.collaboration.ui.util.swingAction
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.text.HtmlBuilder
import com.intellij.openapi.util.text.HtmlChunk
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.gitlab.util.GitLabBundle
import java.net.ConnectException
import javax.swing.Action

@ApiStatus.Internal
class GitLabLoginErrorStatusPresenter(
  private val model: GitLabGitAuthorizationSignal,
  private val canLogInWithGit: Boolean,
) : ErrorStatusPresenter.HTML<Throwable> {
  override fun getErrorTitle(error: Throwable): String = ""

  override fun getHTMLBody(error: Throwable): @NlsSafe String {
    val builder = HtmlBuilder()
    when (error) {
      is LoginException.UnsupportedServerVersion -> builder.customizeUnsupportedVersionError(error)
      is LoginException.InvalidTokenOrUnsupportedServerVersion -> builder.customizeInvalidTokenOrUnsupportedServerVersionError(error)
      else -> builder.append(GitLabLoginErrorUtil.getLoginErrorMessage(error))
    }

    return builder.wrapWithHtmlBody().toString()
  }

  override fun getErrorAction(error: Throwable): Action? {
    if (!canLogInWithGit) return null
    if (error !is LoginException.UnsupportedServerVersion &&
        error !is LoginException.InvalidTokenOrUnsupportedServerVersion) return null
    return swingAction(CollaborationToolsBundle.message("login.using.git.action")) {
      model.tryGitAuthorization()
    }
  }

  private fun HtmlBuilder.customizeUnsupportedVersionError(
    error: LoginException.UnsupportedServerVersion,
  ): HtmlBuilder {
    val builder = this
    val text = GitLabBundle.message("server.version.unsupported", error.earliestSupportedVersion)
    if (!canLogInWithGit) return builder.append(text)
    val link = HtmlChunk.link(ErrorStatusPresenter.ERROR_ACTION_HREF,
                              CollaborationToolsBundle.message("login.using.git.action"))
    return builder
      .append(text).nbsp()
      .append(link)
  }

  private fun HtmlBuilder.customizeInvalidTokenOrUnsupportedServerVersionError(
    error: LoginException.InvalidTokenOrUnsupportedServerVersion,
  ): HtmlBuilder {
    val builder = this
    val text = GitLabBundle.message("invalid.token.or.server.version.unsupported")
    if (!canLogInWithGit) return builder.append(text)
    val linkAdditionalText =
      GitLabBundle.message("invalid.token.or.server.version.unsupported.additional.text", error.earliestSupportedVersion)
    val linkAction = HtmlChunk.link(ErrorStatusPresenter.ERROR_ACTION_HREF, CollaborationToolsBundle.message("login.using.git"))
    val linkBuilder = HtmlBuilder()
      .append(linkAdditionalText).nbsp()
      .append(linkAction)

    return builder
      .append(text)
      .append(HtmlChunk.p().attr("align", "left").child(linkBuilder.toFragment()))
  }
}

@ApiStatus.Internal
object GitLabLoginErrorUtil {
  fun getLoginErrorMessage(error: Throwable): @NlsContexts.DialogMessage String =
    when (error) {
      is ConnectException -> CollaborationToolsBundle.message("clone.dialog.login.error.server")
      is LoginException.AccountAlreadyExists -> CollaborationToolsBundle.message("login.dialog.error.account.already.exists", error.username)
      is LoginException.AccountUsernameMismatch ->
        CollaborationToolsBundle.message("login.dialog.error.account.username.mismatch", error.requiredUsername, error.username)
      is LoginException.UnsupportedServerVersion -> GitLabBundle.message("server.version.unsupported", error.earliestSupportedVersion)
      is LoginException.InvalidTokenOrUnsupportedServerVersion -> GitLabBundle.message("invalid.token.or.server.version.unsupported")
      else -> ExceptionUtil.getPresentableMessage(error)
    }
}
