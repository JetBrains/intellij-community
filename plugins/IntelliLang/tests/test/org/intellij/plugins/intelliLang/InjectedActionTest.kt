// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.intelliLang

import com.intellij.ide.highlighter.JavaFileType
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.testFramework.javaSharedModuleProjectFixture
import com.intellij.testFramework.javaSourceRootCodeInsightFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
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
}
