// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui.details

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.ui.CommitMessage
import com.intellij.ui.EditorTextField
import org.jetbrains.annotations.Nls
import javax.swing.JComponent

/**
 * Creates a [CommitMessage] for the merge dialog. The editor runs the commit message inspections.
 */
internal class BackendGitLabCommitMessageFieldFactory : GitLabCommitMessageFieldFactory {
  override fun create(project: Project, placeholder: @Nls String, parentDisposable: Disposable): GitLabCommitMessageField {
    val commitMessage = CommitMessage(project, false, false, true, placeholder)
    Disposer.register(parentDisposable, commitMessage)
    return CommitMessageField(commitMessage)
  }
}

private class CommitMessageField(private val commitMessage: CommitMessage) : GitLabCommitMessageField {
  override val component: JComponent
    get() = commitMessage

  override val editorField: EditorTextField
    get() = commitMessage.editorField

  override var message: String
    get() = commitMessage.text
    set(value) {
      commitMessage.setCommitMessage(value)
    }
}
