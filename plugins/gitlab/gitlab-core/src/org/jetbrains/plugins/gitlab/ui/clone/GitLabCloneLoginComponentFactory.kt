// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.ui.clone

import com.intellij.collaboration.async.mapState
import com.intellij.collaboration.async.nestedDisposable
import com.intellij.collaboration.auth.ui.AccountsPanelFactory.Companion.addWarningForEnabledCredentialHelper
import com.intellij.collaboration.auth.ui.AccountsPanelFactory.Companion.addWarningForPersistentCredentials
import com.intellij.collaboration.auth.ui.login.LoginModel
import com.intellij.collaboration.auth.ui.login.TokenLoginInputPanelFactory
import com.intellij.collaboration.messages.CollaborationToolsBundle
import com.intellij.collaboration.ui.CollaborationToolsUIUtil
import com.intellij.collaboration.ui.HorizontalListPanel
import com.intellij.collaboration.ui.util.bindDisabledIn
import com.intellij.collaboration.ui.util.bindVisibilityIn
import com.intellij.ide.IdeBundle
import com.intellij.openapi.components.service
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBOptionButton
import com.intellij.ui.components.labels.LinkLabel
import com.intellij.util.ui.JBUI
import git4idea.config.GitVcsApplicationSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.plugins.gitlab.api.GitLabServerPath
import org.jetbrains.plugins.gitlab.authentication.GitLabLoginErrorStatusPresenter
import org.jetbrains.plugins.gitlab.authentication.GitLabSecurityUtil
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccountManager
import org.jetbrains.plugins.gitlab.authentication.ui.GitLabOAuthLoginInputPanelFactory
import org.jetbrains.plugins.gitlab.authentication.ui.addWarningForHttpProtocol
import org.jetbrains.plugins.gitlab.ui.clone.model.GitLabCloneLoginEntryViewModel
import org.jetbrains.plugins.gitlab.ui.clone.model.GitLabCloneLoginViewModel
import org.jetbrains.plugins.gitlab.ui.clone.model.GitLabCloneOAuthCustomServerLoginViewModel
import org.jetbrains.plugins.gitlab.ui.clone.model.GitLabCloneTokenLoginViewModel
import org.jetbrains.plugins.gitlab.ui.clone.model.GitLabCloneViewModel
import org.jetbrains.plugins.gitlab.util.GitLabBundle
import java.awt.event.ActionEvent
import javax.swing.AbstractAction
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.SwingConstants

internal object GitLabCloneLoginComponentFactory {
  fun create(cs: CoroutineScope, loginVm: GitLabCloneLoginViewModel, cloneVm: GitLabCloneViewModel) = when (loginVm) {
    is GitLabCloneLoginEntryViewModel -> createLoginPanelComponent(cs, loginVm, cloneVm)
    is GitLabCloneOAuthCustomServerLoginViewModel -> createOAuthLoginPanelComponent(cs, loginVm, cloneVm)
    is GitLabCloneTokenLoginViewModel -> createTokenLoginComponent(cs, loginVm, cloneVm)
  }

  private fun createLoginPanelComponent(
    cs: CoroutineScope,
    loginVm: GitLabCloneLoginEntryViewModel,
    cloneVm: GitLabCloneViewModel,
  ): JComponent = HorizontalListPanel().apply {
    val account = loginVm.selectedAccount
    val loginToGitLabDotComAction = object : AbstractAction(GitLabBundle.message("account.add.popup.text")) {
      override fun actionPerformed(e: ActionEvent?) {
        loginVm.loginWithOAuth()
      }
    }
    val loginToCustomServerAction = object : AbstractAction(GitLabBundle.message("account.add.custom.server.popup.text")) {
      override fun actionPerformed(e: ActionEvent?) {
        cloneVm.switchToOAuthLoginPanel(account)
      }
    }
    val loginViaGLButton = when {
      account == null -> JBOptionButton(loginToGitLabDotComAction, arrayOf(loginToCustomServerAction))
      account.server == GitLabServerPath.DEFAULT_SERVER -> JButton(loginToGitLabDotComAction)
      else -> JButton(loginToCustomServerAction)
    }.apply {
      bindDisabledIn(cs, loginVm.busyState)
    }
    val useTokenLink = ActionLink(CollaborationToolsBundle.message("login.label.use.token")) { cloneVm.switchToTokenLoginPanel(account) }

    add(loginViaGLButton)
    add(JBLabel(CollaborationToolsBundle.message("login.option.separator.label")).apply {
      border = JBUI.Borders.empty(0, 6, 0, 4)
    })
    add(useTokenLink)
  }

  private fun createOAuthLoginPanelComponent(
    cs: CoroutineScope,
    loginVm: GitLabCloneOAuthCustomServerLoginViewModel,
    cloneVm: GitLabCloneViewModel,
  ): JComponent {
    val loginModel = loginVm.loginPanelVM
    val isLoginInProgressFlow = loginModel.loginState.mapState { it is LoginModel.LoginState.Connecting }
    val loginButton = JButton(CollaborationToolsBundle.message("clone.dialog.button.login.mnemonic")).apply {
      bindVisibilityIn(cs, isLoginInProgressFlow.mapState { !it })
    }
    val loadingLabel = JLabel(CollaborationToolsBundle.message("login.progress"), AnimatedIcon.Default(), SwingConstants.LEFT).apply {
      bindVisibilityIn(cs, isLoginInProgressFlow)
    }
    val backLink = LinkLabel<Unit>(IdeBundle.message("button.back"), null) { _, _ ->
      cloneVm.switchBackFromLogin(loginVm.selectedAccount)
    }.apply {
      bindVisibilityIn(cs, loginVm.busyState.mapState { !it })
    }
    val cancelLink = LinkLabel<Unit>(IdeBundle.message("button.cancel"), null) { _, _ -> loginVm.loginPanelVM.cancelLogin() }.apply {
      bindVisibilityIn(cs, loginVm.busyState)
    }
    val loginInputPanel = GitLabOAuthLoginInputPanelFactory.createIn(
      cs,
      loginModel, serverFieldDisabled = loginVm.selectedAccount != null,
      canLogInWithGit = false,
      footer = {
        row("") {
          cell(loginButton)
          cell(loadingLabel)
          cell(backLink)
          cell(cancelLink)
        }
        row("") {
          addWarningForHttpProtocol(cs, loginModel.isHttpUri)
        }
        row("") {
          addWarningForPersistentCredentials(
            cs,
            service<GitLabAccountManager>().canPersistCredentials,
            ::panel
          )
        }
        row("") {
          addWarningForEnabledCredentialHelper(GitVcsApplicationSettings.getInstance().isUseCredentialHelper, ::panel)
        }
      }).withPreferredWidth(350).apply {
      border = JBUI.Borders.empty(8, 0, 0, 35)
      registerValidators(cs.nestedDisposable())
    }

    loginButton.addActionListener {
      cs.launch {
        CollaborationToolsUIUtil.validateAndApplyAction(loginInputPanel) {
          loginModel.requestLogin()
        }
      }
    }

    return loginInputPanel
  }

  private fun createTokenLoginComponent(
    cs: CoroutineScope,
    loginVm: GitLabCloneTokenLoginViewModel,
    cloneVm: GitLabCloneViewModel,
  ): JComponent {
    val loginModel = loginVm.tokenLoginModel
    val loginButton = JButton(CollaborationToolsBundle.message("clone.dialog.button.login.mnemonic")).apply {
      bindDisabledIn(cs, loginModel.loginState.mapState { it is LoginModel.LoginState.Connecting })
    }
    val backLink = LinkLabel<Unit>(IdeBundle.message("button.back"), null) { _, _ ->
      cloneVm.switchBackFromLogin(loginVm.selectedAccount)
    }
    val loginInputPanel = TokenLoginInputPanelFactory(loginModel).createIn(
      cs, serverFieldDisabled = loginVm.selectedAccount != null,
      tokenNote = CollaborationToolsBundle.message("clone.dialog.insufficient.scopes", GitLabSecurityUtil.MASTER_SCOPES),
      errorPresenter = GitLabLoginErrorStatusPresenter(loginModel, canLogInWithGit = false),
      footer = {
        row("") {
          cell(loginButton)
          cell(backLink)
        }
        row("") {
          addWarningForPersistentCredentials(
            cs,
            service<GitLabAccountManager>().canPersistCredentials,
            ::panel
          )
        }
        row("") {
          addWarningForEnabledCredentialHelper(GitVcsApplicationSettings.getInstance().isUseCredentialHelper, ::panel)
        }
      }
    ).apply {
      border = JBUI.Borders.empty(8, 0, 0, 35)
      registerValidators(cs.nestedDisposable())
    }

    loginButton.addActionListener {
      cs.launch {
        CollaborationToolsUIUtil.validateAndApplyAction(loginInputPanel) {
          loginModel.login()
        }
      }
    }

    return loginInputPanel
  }
}