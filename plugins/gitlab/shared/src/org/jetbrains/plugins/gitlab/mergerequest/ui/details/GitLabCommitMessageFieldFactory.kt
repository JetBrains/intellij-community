// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui.details

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.fileTypes.FileTypes
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.EditorTextField
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import javax.swing.JComponent

/**
 * Creates the editor of a commit message in the merge dialog of a merge request.
 *
 * The backend registers this application service, and its editor runs the commit message inspections. Without the
 * backend, [getInstance] gives a factory of a plain text editor.
 */
@ApiStatus.Internal
interface GitLabCommitMessageFieldFactory {
  /**
   * Creates an editor that shows [placeholder] when it is empty. [parentDisposable] disposes the editor.
   */
  fun create(project: Project, placeholder: @Nls String, parentDisposable: Disposable): GitLabCommitMessageField

  companion object {
    fun getInstance(): GitLabCommitMessageFieldFactory =
      serviceOrNull<GitLabCommitMessageFieldFactory>() ?: PlainTextCommitMessageFieldFactory
  }
}

/**
 * The editor of a commit message that [GitLabCommitMessageFieldFactory] creates.
 */
@ApiStatus.Internal
interface GitLabCommitMessageField {
  /**
   * The component to show in the dialog.
   */
  val component: JComponent

  /**
   * The editor field in [component].
   */
  val editorField: EditorTextField

  /**
   * The message in the editor, without the trailing whitespace.
   */
  var message: String
}

private object PlainTextCommitMessageFieldFactory : GitLabCommitMessageFieldFactory {
  override fun create(project: Project, placeholder: @Nls String, parentDisposable: Disposable): GitLabCommitMessageField {
    val editorField = EditorTextField("", project, FileTypes.PLAIN_TEXT).apply {
      setOneLineMode(false)
      setPlaceholder(placeholder)
      setShowPlaceholderWhenFocused(true)
      addSettingsProvider {
        it.settings.isUseSoftWraps = true
        it.setVerticalScrollbarVisible(true)
      }
    }
    return PlainTextCommitMessageField(editorField)
  }
}

private class PlainTextCommitMessageField(override val editorField: EditorTextField) : GitLabCommitMessageField {
  override val component: JComponent
    get() = editorField

  override var message: String
    get() = StringUtil.trimTrailing(editorField.text)
    set(value) {
      editorField.text = StringUtil.convertLineSeparators(value)
    }
}
