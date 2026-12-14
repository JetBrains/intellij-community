// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi

import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.changes.patch.PatchFileType
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.impl.DebugUtil
import org.junit.jupiter.api.Assertions.assertEquals

/** Parses [text] as a patch file and compares its PSI tree with [expected]. */
internal suspend fun assertPatchTree(project: Project, text: String, expected: String) {
  val actual = readAction {
    val file = PsiFileFactory.getInstance(project).createFileFromText("a.patch", PatchFileType.INSTANCE, text)
    DebugUtil.psiToString(file, true)
  }
  assertEquals(expected.trim(), actual.trim())
}
