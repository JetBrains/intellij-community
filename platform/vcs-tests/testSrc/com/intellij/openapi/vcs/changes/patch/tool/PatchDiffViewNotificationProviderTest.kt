// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.patch.tool

import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
class PatchDiffViewNotificationProviderTest {
  private val project by projectFixture()

  @Test
  fun textEditorOfPatchShowsNotification() {
    val panel = notificationIn(LightVirtualFile("a.patch", "--- a/A.java\n+++ b/A.java\n@@ -1 +1 @@\n-a\n+b\n"))
    assertThat(panel).isInstanceOf(EditorNotificationPanel::class.java)
    assertThat((panel as EditorNotificationPanel).text).isEqualTo(VcsBundle.message("patch.diff.view.notification.text"))
  }

  @Test
  fun textEditorOfOtherFileShowsNoNotification() {
    assertThat(provider().collectNotificationData(project, LightVirtualFile("a.txt", "text"))).isNull()
  }

  /** Finds the registered provider, so that the test also checks the registration. */
  private fun provider(): EditorNotificationProvider =
    EditorNotificationProvider.EP_NAME.getExtensions(project).single { it.javaClass.simpleName == "PatchDiffViewNotificationProvider" }

  private fun notificationIn(file: LightVirtualFile): Any? = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val function = provider().collectNotificationData(project, file)
      assertThat(function).isNotNull()
      val editor = TextEditorProvider.getInstance().createEditor(project, file)
      try {
        function!!.apply(editor)
      }
      finally {
        Disposer.dispose(editor)
      }
    }
  }
}
