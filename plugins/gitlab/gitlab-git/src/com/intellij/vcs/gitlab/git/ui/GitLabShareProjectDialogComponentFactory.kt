// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.vcs.gitlab.git.ui

import com.intellij.collaboration.async.launchNow
import com.intellij.collaboration.async.mapState
import com.intellij.collaboration.ui.CollaborationToolsUIUtil.asObservableIn
import com.intellij.collaboration.ui.util.DialogWrapperAsync
import com.intellij.collaboration.ui.util.bindIn
import com.intellij.collaboration.ui.util.bindSelectedIn
import com.intellij.collaboration.ui.util.bindTextIn
import com.intellij.collaboration.ui.util.bindValidationOnApplyIn
import com.intellij.collaboration.ui.util.iconAction
import com.intellij.collaboration.ui.util.selectedItem
import com.intellij.icons.AllIcons
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.ClientProperty
import com.intellij.ui.ComboboxSpeedSearch
import com.intellij.ui.MutableCollectionComboBoxModel
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.LabelPosition
import com.intellij.ui.dsl.builder.actionButton
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.selected
import com.intellij.util.asSafely
import git4idea.DialogManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.gitlab.api.dto.GitLabGroupDTO
import org.jetbrains.plugins.gitlab.api.dto.GitLabNamespaceDTO
import org.jetbrains.plugins.gitlab.api.dto.WithGitLabNamespace
import org.jetbrains.plugins.gitlab.authentication.GitLabLoginSource
import org.jetbrains.plugins.gitlab.authentication.GitLabLoginUtil
import org.jetbrains.plugins.gitlab.authentication.LoginResult
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccount
import org.jetbrains.plugins.gitlab.util.GitLabBundle
import javax.swing.JComponent
import javax.swing.JLabel

/**
 * Creates the modal dialog that will be shown when performing a "Share Project on GitLab" action.
 */
internal object GitLabShareProjectDialogComponentFactory {
  fun showIn(
    project: Project,
    projectName: String,
  ): GitLabShareProjectDialogResult? {
    var result: GitLabShareProjectDialogResult? = null

    suspend fun CoroutineScope.createCenterPanelImpl(): DialogPanel = withContext(Dispatchers.EDT) {
      panel {
        val cs = this@createCenterPanelImpl

        val vm = GitLabShareProjectDialogViewModel(project, cs, projectName)
        onApply { result = vm.state }

        row {
          val accountsModel = MutableCollectionComboBoxModel<GitLabAccount>()
          accountsModel.bindIn(cs, vm.accountSelection, vm::selectAccount)
          comboBox(accountsModel, renderer = { _, value, _, _, _ ->
            if (value == null) return@comboBox JLabel(GitLabBundle.message("share.dialog.account.none"))
            else JLabel("${value.server.toURI().host} - ${value.name}")
          })
            .label(GitLabBundle.message("share.dialog.account.label"), LabelPosition.TOP)
            .bindValidationOnApplyIn(cs, vm.accountValidation)
            .align(AlignX.FILL).resizableColumn()

          link(GitLabBundle.message("share.dialog.account.addButton")) { event ->
            GitLabLoginUtil.loginWithOAuthOrToken(
              project,
              event.source as? JComponent,
              loginSource = GitLabLoginSource.SHARE,
              uniqueAccountPredicate = { server, username ->
                vm.accountSelection.value.items.none { it.server == server && it.name == username }
              }
            ).asSafely<LoginResult.Success>()?.also { (account, credentials) ->
              vm.updateAccount(account, credentials)
            }
          }.align(AlignX.RIGHT)
        }

        row {
          icon(AllIcons.General.Warning)

          link(GitLabBundle.message("share.dialog.tokenExpired.label")) { event ->
            val account = vm.accountSelection.value.selectedItem ?: return@link
            GitLabLoginUtil.reLogIn(
              project,
              event.source as? JComponent,
              account,
              null,
              GitLabLoginSource.SHARE,
              uniqueAccountPredicate = { server, username ->
                vm.accountSelection.value.items.none { it.server == server && it.name == username }
              }
            ).asSafely<LoginResult.Success>()?.also { (account, credentials) ->
              vm.updateAccount(account, credentials)
            }
          }
        }.visibleIf(vm.reloginRequired.asObservableIn(cs))

        panel {
          row {
            val namespacesModel = MutableCollectionComboBoxModel<WithGitLabNamespace>()
            namespacesModel.bindIn(cs, vm.namespaceSelection, vm::selectNamespace)
            comboBox(namespacesModel, renderer = { _, value, _, _, _ ->
              when (value) {
                // User namespace
                is GitLabNamespaceDTO -> JLabel(GitLabBundle.message("share.dialog.namespace.personal", value.fullName))
                is GitLabGroupDTO -> JLabel(value.fullName)
                else -> JLabel(GitLabBundle.message("share.dialog.namespace.none"))
              }
            }).label(GitLabBundle.message("share.dialog.namespace.label"), LabelPosition.TOP)
              .bindValidationOnApplyIn(cs, vm.namespaceValidation)
              .align(AlignX.FILL).resizableColumn()
              .applyToComponent {
                ComboboxSpeedSearch.installSpeedSearch(this) { it.fullName }
              }

            actionButton(iconAction(AllIcons.General.Refresh) { vm.reloadNamespaces() })
              .enabledIf(vm.namespaces.mapState { !it.isInProgress }.asObservableIn(cs))
              .contextHelp(GitLabBundle.message("share.dialog.namespace.contextHelp"))
              .applyToComponent {
                ClientProperty.put(this, AnimatedIcon.ANIMATION_IN_RENDERER_ALLOWED, true)
                cs.launchNow {
                  vm.hasValidAccount.collectLatest { hasValidAccount ->
                    presentation.disabledIcon = if (hasValidAccount) AnimatedIcon.Default.INSTANCE else AllIcons.General.Refresh
                  }
                }
              }
          }

          panel {
            row {
              textField()
                .label(GitLabBundle.message("share.dialog.repositoryName.label"), LabelPosition.TOP)
                .applyToComponent {
                  bindTextIn(cs, vm.repositoryName.valueFlow) { vm.repositoryName.value = it }
                }
                .bindValidationOnApplyIn(cs, vm.repositoryName)
                .align(AlignX.FILL)

              checkBox(GitLabBundle.message("share.dialog.private.label"))
                .selected(true)
                .applyToComponent {
                  bindSelectedIn(cs, vm.isPrivate) { vm.isPrivate.value = it }
                }
            }

            row {
              textField()
                .label(GitLabBundle.message("share.dialog.remoteName.label"), LabelPosition.TOP)
                .applyToComponent {
                  bindTextIn(cs, vm.remoteName.valueFlow) { vm.remoteName.value = it }
                }
                .bindValidationOnApplyIn(cs, vm.remoteName)
                .align(AlignX.FILL)
            }

            row {
              expandableTextField()
                .label(GitLabBundle.message("share.dialog.description.label"), LabelPosition.TOP)
                .applyToComponent {
                  bindTextIn(cs, vm.description) { vm.description.value = it }
                }
                .align(AlignX.FILL)
            }
          }
        }.enabledIf(vm.hasValidAccount.asObservableIn(cs))
      }
    }

    val dialog = object : DialogWrapperAsync(project) {
      init {
        title = GitLabBundle.message("action.GitLab.Share.text")
        setOKButtonText(GitLabBundle.message("share.dialog.okButton.text"))

        init()
      }

      override suspend fun CoroutineScope.createCenterPanelAsync(): DialogPanel = createCenterPanelImpl()
    }

    DialogManager.show(dialog)

    return if (dialog.isOK) result else null
  }
}
