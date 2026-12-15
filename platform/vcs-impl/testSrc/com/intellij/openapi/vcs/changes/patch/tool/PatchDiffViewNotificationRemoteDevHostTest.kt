// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.patch.tool

import com.intellij.openapi.vcs.changes.patch.PatchFileType
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Tests which side of split mode shows the notification of [PatchDiffViewNotificationProvider].
 * The remote dev host sends its editor notifications to the frontend, so only the frontend may show this one.
 */
@TestApplication
internal class PatchDiffViewNotificationRemoteDevHostTest {
  private val project by projectFixture()

  private val patch = LightVirtualFile("a.patch", PatchFileType.INSTANCE, "--- a/A.java\n+++ b/A.java\n@@ -1 +1 @@\n-a\n+b\n")

  @Test
  fun `the remote dev host shows no notification`() {
    assertThat(PatchDiffViewNotificationProvider().collectNotificationData(project, patch, isRemoteDevHost = true)).isNull()
  }

  @Test
  fun `the frontend and the monolith show the notification`() {
    assertThat(PatchDiffViewNotificationProvider().collectNotificationData(project, patch, isRemoteDevHost = false)).isNotNull()
  }
}
