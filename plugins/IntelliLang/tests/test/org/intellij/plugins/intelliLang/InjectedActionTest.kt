// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.intelliLang

import com.intellij.ide.highlighter.JavaFileType
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Editor
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.javaSharedModuleProjectFixture
import com.intellij.testFramework.javaSourceRootCodeInsightFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.InjectionUtils
import org.intellij.plugins.intelliLang.inject.InjectLanguageAction
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class InjectedActionTest {
  companion object {
    private val projectFixture = javaSharedModuleProjectFixture()
  }

  private val myFixture by javaSourceRootCodeInsightFixture(projectFixture, PathManager.getHomePath())

  @Test
  fun testCallCopyReference() {
    // language="JAVA"
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class AB {
        @org.intellij.lang.annotations.Language("Java") String ac = ""${'"'}
        class A {
          void ab(){
             if(1==2.<caret>){}
          }<caret>
        }""${'"'};
      }
      """.trimIndent())
    runInEdtAndWait {
      myFixture.performEditorAction(IdeActions.ACTION_COPY_REFERENCE)
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_PASTE)
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
    }
    myFixture.checkResult("""
      class AB {
        @org.intellij.lang.annotations.Language("Java") String ac = ""${'"'}
        class A {
          void ab(){
             if(1==2.aaa.java:4){}
          }aaa.java:4
        }""${'"'};
      }
      """.trimIndent())
  }

  @Test
  fun hostWithDisabledInjectActionIsNotAvailable(): Unit = timeoutRunBlocking {
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
        String s = "ab<caret>c";
      }
      """.trimIndent())
    val file = myFixture.file
    val editor = myFixture.editor
    val host = readAction {
      PsiTreeUtil.getParentOfType(file.findElementAt(editor.caretModel.offset), PsiLanguageInjectionHost::class.java, false)
    }
    requireNotNull(host) { "No injection host at the caret" }
    assertTrue(isInjectActionAvailable(file, editor), "The action is not available before the host disables it.")

    InjectionUtils.enableInjectLanguageAction(host, false)

    assertFalse(isInjectActionAvailable(file, editor), "The action is still available for a host that disabled it.")
  }

  @Test
  fun fileWithDisabledInjectActionHidesHost(): Unit = timeoutRunBlocking {
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
        String s = "ab<caret>c";
      }
      """.trimIndent())
    val file = myFixture.file
    val editor = myFixture.editor
    assertTrue(isInjectActionAvailable(file, editor), "The action is not available before the file disables it.")

    InjectionUtils.enableInjectLanguageAction(file, false)

    assertFalse(isInjectActionAvailable(file, editor), "The action is still available for a file that disabled it.")
  }

  private suspend fun isInjectActionAvailable(file: PsiFile, editor: Editor): Boolean {
    return readAction { InjectLanguageAction.isAvailableImpl(file.project, editor, file) }
  }
}
