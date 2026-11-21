// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.smartPointers

import com.intellij.lang.Language
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.tree.IFileElementType
import com.intellij.testFramework.common.ElementTypeRegistryTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Checks that [Identikit.ByType] keeps an element type index above the `short` range.
 */
@Suppress("SuspiciousPackagePrivateAccess")
@TestApplication
internal class IdentikitTypeIndexTest {
  @Test
  fun identikitHoldsHighIndex() {
    ElementTypeRegistryTestUtil.inRegistryWindow {
      val type = ElementTypeRegistryTestUtil.registerUpTo(40_000)
      val identikit = Identikit.fromTypes(PsiElement::class.java, type, Language.ANY)
      val fileType = IFileElementType(Language.ANY)
      assertThat(fileType.registryIndex).isEqualTo(40_001)
      val fileIdentikit = Identikit.fromTypes(PsiFile::class.java, fileType, Language.ANY)

      assertThat(identikit.isForPsiFile).isFalse()
      assertThat(fileIdentikit.isForPsiFile).isTrue()
      assertThat(identikit.toString()).contains(type.debugName)
      assertThat(Identikit.fromTypes(PsiElement::class.java, type, Language.ANY)).isSameAs(identikit)
    }
  }
}
