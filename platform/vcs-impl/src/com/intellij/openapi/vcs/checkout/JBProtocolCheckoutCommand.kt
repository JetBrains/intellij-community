// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.checkout

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.JBProtocolCommand
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.NlsContexts.DialogMessage
import com.intellij.openapi.vcs.CheckoutProvider
import com.intellij.openapi.vcs.CheckoutProviderEx
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.ui.AppIcon
import com.intellij.util.ui.cloneDialog.VcsCloneDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val REMOTE_URL = Regex("""(?:https?|ssh|git|git\+ssh|ssh\+git|svn|svn\+ssh)://[^/\\].*""", RegexOption.IGNORE_CASE)
private val SSH_ADDRESS = Regex("""(?!-)(?:[^@/\\:\s]+@[^@/\\:\s]+|[^@/\\:\s]+\.[^@/\\:\s]+):(?!//|:)[^\\]+""")

internal class JBProtocolCheckoutCommand : JBProtocolCommand("checkout") {
  override suspend fun execute(target: String?, parameters: Map<String, String>, fragment: String?): @DialogMessage String? {
    val repository = parameter(parameters, "checkout.repo").trim()
    if (!isRemoteAddress(repository)) {
      return VcsBundle.message("jb.protocol.checkout.not.remote")
    }

    val providerClass =
      CheckoutProvider.EXTENSION_POINT_NAME.findFirstSafe { it is CheckoutProviderEx && it.vcsId == target }?.javaClass
      ?: return VcsBundle.message("jb.protocol.no.provider", target)

    val project = serviceAsync<ProjectManager>().defaultProject
    withContext(Dispatchers.EDT) {
      val listener = ProjectLevelVcsManager.getInstance(project).compositeCheckoutListener
      AppIcon.getInstance().requestAttention(null, true)
      val dialog = VcsCloneDialog.Builder(project).forVcs(providerClass, repository)
      if (dialog.showAndGet()) {
        dialog.doClone(listener)
      }
    }
    return null
  }
}

/**
 * Checks that [repository] is a URL with a known network scheme, or an SSH address in the form `user@host:path` or `host.domain:path`.
 * A link from a web page must not name a local path.
 *
 * An SSH address needs a user or a dot in the host. This tells it apart from `C:path` and from a scheme such as `file:path`.
 */
private fun isRemoteAddress(repository: String): Boolean {
  return REMOTE_URL.matches(repository) || SSH_ADDRESS.matches(repository)
}
