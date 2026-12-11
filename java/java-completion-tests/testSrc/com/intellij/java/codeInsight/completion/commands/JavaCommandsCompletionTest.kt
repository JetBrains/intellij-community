// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInsight.completion.commands

import com.intellij.codeInsight.CodeInsightBundle
import com.intellij.codeInsight.completion.command.CommandCompletionLookupElement
import com.intellij.codeInsight.completion.command.LookupElementCustomPreviewHolderDocumentationProvider
import com.intellij.codeInsight.completion.command.configuration.CommandCompletionSettingsService
import com.intellij.codeInsight.completion.lightCompletionFixture
import com.intellij.codeInsight.completion.lightCompletionProjectFixture
import com.intellij.codeInsight.daemon.impl.ProblemDescriptorWithReporterName
import com.intellij.codeInsight.highlighting.HighlightManager
import com.intellij.codeInsight.highlighting.HighlightManagerImpl
import com.intellij.codeInsight.hint.HintManager
import com.intellij.codeInsight.hint.HintManagerImpl
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo
import com.intellij.codeInsight.lookup.LookupElementCustomPreviewHolder
import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.codeInsight.template.impl.LiveTemplateCompletionContributor
import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.codeInsight.template.postfix.settings.PostfixTemplatesSettings
import com.intellij.codeInspection.IntentionAndQuickFixAction
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemDescriptorBase
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.codeInspection.deadCode.UnusedDeclarationInspection
import com.intellij.codeInspection.ex.DynamicGroupTool
import com.intellij.codeInspection.ex.LocalInspectionToolWrapper
import com.intellij.codeInspection.nullable.NullableStuffInspection
import com.intellij.codeInspection.numeric.RemoveLiteralUnderscoresInspection
import com.intellij.codeInspection.streamMigration.StreamApiMigrationInspection
import com.intellij.ide.highlighter.JavaFileType
import com.intellij.java.codeInsight.JSpecifyTestUtil
import com.intellij.modcommand.ActionContext
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.backend.documentation.AsyncDocumentation
import com.intellij.platform.backend.documentation.DocumentationData
import com.intellij.platform.testFramework.junit5.codeInsight.indexing.IndexingModeTemplate
import com.intellij.psi.CommonClassNames.JAVA_LANG_CLASS
import com.intellij.psi.JavaElementVisitor
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLocalVariable
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.NeedsIndex
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors.JAVA_21
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.replaceService
import com.siyeh.ig.style.SizeReplaceableByIsEmptyInspection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import javax.swing.JComponent

@NeedsIndex.SmartMode(reason = "it requires highlighting")
@TestApplication
@IndexingModeTemplate
class JavaCommandsCompletionTest {
  companion object {
    private val projectFixture = lightCompletionProjectFixture(JAVA_21)
  }

  private val completion by lightCompletionFixture(projectFixture)
  private val myFixture get() = completion.fixture

  @BeforeEach
  fun setUp() {
    Registry.get("ide.completion.command.enabled").setValue(false, myFixture.testRootDisposable)
  }

  @Test
  fun testSkipThreeDots(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A { 
        void foo() {
          int y = 10;
          int x =                           y...<caret>;
        } 
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    assertNull(elements.firstOrNull { element -> element.lookupString.contains("Reformat code", ignoreCase = true) })
  }

  @Test
  fun testFormatNotCall(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(false, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A { 
        void foo() {
          int y = 10;
          int x =                           y.<caret>;
        } 
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    assertNull(elements.firstOrNull { element -> element.lookupString.contains("format", ignoreCase = true) })
  }

  @Test
  fun testFormat(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A { 
        void foo() {
          int y = 10;
          int x =                           y.<caret>;
        } 
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("format", ignoreCase = true) })
    myFixture.checkResult("""
      class A { 
        void foo() {
          int y = 10;
            int x = y;
        } 
      }
    """.trimIndent())
  }

  @Test
  fun testHighlighting(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A { 
          private String..getter<caret> aaaaaaaaaaaaaaaaa;
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    val activeLookup = LookupManager.getInstance(myFixture.project).activeLookup ?: error("Lookup not found")
    activeLookup.currentItem = elements.firstOrNull { it.lookupString == "getter" }
    val highlightManagerImpl = HighlightManager.getInstance(myFixture.project) as HighlightManagerImpl
    val highlighters = highlightManagerImpl.getHighlighters(myFixture.editor)
    val expectedRange = TextRange(15, 29)
    assertTrue(highlighters.any { it.textRange == expectedRange })
  }

  @Test
  fun testFormatPreview(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A { 
        void foo() {
          int y = 10;
          int x =                           y.<caret>;
        } 
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    val item = elements.first { element -> element.lookupString.contains("format", ignoreCase = true) }
      .`as`(CommandCompletionLookupElement::class.java)
    if (item == null) {
      fail(null as String?)
      return@timeoutRunBlocking
    }
    val preview = item.command.getPreview()
    if (preview !is IntentionPreviewInfo.CustomDiff) {
      fail(null as String?)
      return@timeoutRunBlocking
    }
    val expected = """
      class A { 
        void foo() {
          int y = 10;
            int x = y;
        } 
      }
    """.trimIndent()
    assertEquals(expected, preview.modifiedText())
  }

  @Test
  fun testPostfixPreview(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    LiveTemplateCompletionContributor.setShowTemplatesInTests(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A { 
        void foo() {
          "string".soutv<caret>
        } 
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    val item = elements.first { element -> element.lookupString.contains("sout", ignoreCase = true) }
      .`as`(LookupElementCustomPreviewHolder::class.java)
    if (item == null) {
      fail(null as String?)
      return@timeoutRunBlocking
    }
    val preview = item.preview(ActionContext.from(myFixture.editor, myFixture.file))
    if (preview !is IntentionPreviewInfo.CustomDiff) {
      fail(null as String?)
      return@timeoutRunBlocking
    }
    val expected = """
      class A { 
        void foo() {
            System.out.println("\"string\" = " + "string");
        } 
      }""".trimIndent()
    assertEquals(expected, preview.modifiedText())
  }

  @Test
  fun testPostfixPreviewAfterDoubleDot(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    LiveTemplateCompletionContributor.setShowTemplatesInTests(true, myFixture.testRootDisposable)
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    Registry.get("ide.completion.group.mode.enabled").setValue(true, myFixture.testRootDisposable)
    val settings = PostfixTemplatesSettings.getInstance()
    val oldValue = settings.isShowAsSeparateGroup
    settings.isShowAsSeparateGroup = true
    try {
      myFixture.configureByText(JavaFileType.INSTANCE, """
        class A {
          void foo() {
            "string"..soutv<caret>
          }
        }
        """.trimIndent())
      val elements = myFixture.completeBasic()
      val item = elements.first { element -> element.lookupString.contains("sout", ignoreCase = true) }
        .`as`(LookupElementCustomPreviewHolder::class.java)
      if (item == null) {
        fail(null as String?)
        return@timeoutRunBlocking
      }
      val preview = item.preview(ActionContext.from(myFixture.editor, myFixture.file))
      if (preview !is IntentionPreviewInfo.CustomDiff) {
        fail(null as String?)
        return@timeoutRunBlocking
      }
      val expected = """
        class A {
          void foo() {
              System.out.println("\"string\" = " + "string");
          }
        }""".trimIndent()
      assertEquals(expected, preview.modifiedText())
    }
    finally {
      settings.isShowAsSeparateGroup = oldValue
    }
  }

  @Test
  fun testFormatNothing(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A { 
        void foo() {
            int y = 10.<caret>;
            int x = y;
        } 
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    val item = elements.first { element -> element.lookupString.contains("format", ignoreCase = true) }
      .`as`(CommandCompletionLookupElement::class.java)
    if (item == null) {
      fail(null as String?)
      return@timeoutRunBlocking
    }
    val preview = item.command.getPreview()
    if (preview !is IntentionPreviewInfo.Html) {
      fail(null as String?)
      return@timeoutRunBlocking
    }
    assertEquals(CodeInsightBundle.message("command.completion.reformat.nothing"), preview.content().toString())
  }

  @Test
  fun testFormatWholeMethod(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A { 
        void foo                     (                             ) {
          int y = 10;
          int x =                           y;
        }.<caret> 
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("format", ignoreCase = true) })
    myFixture.checkResult("""
      class A {
          void foo() {
              int y = 10;
              int x = y;
          } 
      }
    """.trimIndent())
  }

  @Test
  fun testEmptyMatchers(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A { 
        m<caret> 
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    assertFalse(elements.any { element -> element.lookupString.contains("Generate", ignoreCase = true) })
  }

  @Test
  fun testUndo(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A { 
        void foo() {
          int y = 10;
          int x =                           y.format<caret>;
        } 
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("format", ignoreCase = true) })
    myFixture.checkResult("""
      class A { 
        void foo() {
          int y = 10;
            int x = y;
        } 
      }
    """.trimIndent())
    val editors = FileEditorManager.getInstance(myFixture.project).getEditors(myFixture.file.virtualFile)
    UndoManager.getInstance(myFixture.project).undo(editors[0])
    myFixture.checkResult("""
      class A { 
        void foo() {
          int y = 10;
          int x =                           y.format;
        } 
      }
    """.trimIndent())
  }

  @Test
  fun testFormatOutside(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A { 
        void foo() {
          int y = 10;
          int x =                           y;
        } 
      }
      .<caret>
      """.trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Reformat", ignoreCase = true) })
    myFixture.checkResult("""
      class A {
          void foo() {
              int y = 10;
              int x = y;
          }
      }

    """.trimIndent())
  }

  @Test
  fun testCopyFqn(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A { 
        void foo.<caret>() {
          int y = 10;
        } 
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    val item = elements.first { element -> element.lookupString.contains("copy ref", ignoreCase = true) }
    val preview = (item.`as`(CommandCompletionLookupElement::class.java))?.preview(ActionContext.from(myFixture.editor, myFixture.file))
    assertEquals("Copy reference for 'foo'.", (preview as IntentionPreviewInfo.Html).content().toString())
    completion.selectItem(item)
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_PASTE)
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
    myFixture.checkResult("""
      class A { 
        void foofoo()() {
          int y = 10;
        } 
      }
    """.trimIndent())
  }

  @Test
  fun testGenerateConstructor(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A { 
        .<caret>
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Generate 'Con", ignoreCase = true) })
    myFixture.checkResult("""
      class A {
          public A() {
          }
      }
    """.trimIndent())
  }

  @Test
  fun testGenerateConstructorWithoutSpecialChars(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A { 
        .generate con<caret>
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    assertNotNull(elements.firstOrNull { element -> element.lookupString.contains("Generate 'Constructor'", ignoreCase = true) })
  }

  @Test
  fun testGenerateConstructorInline(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A { 
        generate 'con<caret>
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Generate 'Con", ignoreCase = true) })
    myFixture.checkResult("""
      class A {
          public A() {
          }
      }
    """.trimIndent())
  }

  @Test
  fun testOptimizeImport(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      import java.util.List;
      .<caret>
      class A {
          void foo() {
              String y = "1";
          }
      }""".trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Optimize im", ignoreCase = true) })
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
    myFixture.checkResult("""
      class A {
          void foo() {
              String y = "1";
          }
      }""".trimIndent())
  }

  @Test
  fun testOptimizeImport2(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      import java.util.List;.<caret>
      
      class A {
          void foo() {
              String y = "1";
          }
      }""".trimIndent())
    val elements = myFixture.completeBasic()
    assertTrue(elements.any { element -> element.lookupString.contains("Optimize im", ignoreCase = true) })
  }

  @Test
  fun testOptimizeImportWithMatchedSecondWord(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      import java.util.ArrayList;
      import java.util.List;
      import java.util.List;
      import java.util.List;
      
      public class MainClass {
          public static void main(CharSequence args) {
      
              List<String> a = new ArrayList<>();
          }
      
          ..im<caret>
      }""".trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Optimize import", ignoreCase = true) })
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
    myFixture.checkResult("""
      import java.util.ArrayList;
      import java.util.List;
      
      public class MainClass {
          public static void main(CharSequence args) {
      
              List<String> a = new ArrayList<>();
          }
      
          
      }""".trimIndent())
  }

  @Test
  fun testGenerateGetter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          String y.<caret>;
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Getter", ignoreCase = true) })
    myFixture.checkResult("""
      class A {
          String y;

          public String getY() {
              return y;
          }
      }
      """.trimIndent())
  }

  @Test
  fun testDeleteLine(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          String y;

          public String getY() {
              return y;.<caret>
          }
      }""".trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Delete", ignoreCase = true) })
    myFixture.checkResult("""
      class A {
          String y;

          public String getY() {
          }
      }""".trimIndent())

  }

  @Test
  fun testInline(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          public String getY() {
              String y = "y";
              return y.<caret>;
          }
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Inline", ignoreCase = true) })
    myFixture.checkResult("""
      class A {
          public String getY() {
              return "y";
          }
      }
      """.trimIndent())

  }

  @Test
  fun testInlineMethod(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          public String getY() {
              String y = getX();
              return y;
          }
          
          public String getX.<caret>(){return "1";}
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Inline", ignoreCase = true) })
    myFixture.checkResult("""
        class A {
            public String getY() {
                String y = "1";
                return y;
            }
        
        }""".trimIndent())
  }

  @Test
  fun testInlineMethodEnd(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          public String getY() {
              String y = getX();
              return y;
          }
          
          public String getX(){
            return "1";
          }.<caret>
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Inline", ignoreCase = true) })
    myFixture.checkResult("""
        class A {
            public String getY() {
                String y = "1";
                return y;
            }
        
        }""".trimIndent())
  }

  @Test
  fun testInlineFieldWithNoInitializerNoCommand(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
          public class User {
              String name;
              String some;
          
              public String toString(String a) {
                  return "User{" +
                          "name='" + name..<caret> + '\'' +
                          ", some='" + some + '\'' +
                          '}' + a;
              }
          }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    assertFalse(elements.any { element -> element.lookupString.contains("Inline", ignoreCase = true) })
  }

  @Test
  fun testInlineFieldWithInitializer(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
          public class User {
              final String name = "1";
              String some;
          
              public String toString(String a) {
                  return "User{" +
                          "name='" + name..<caret> + '\'' +
                          ", some='" + some + '\'' +
                          '}' + a;
              }
          }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Inline", ignoreCase = true) })
    myFixture.checkResult("""
      public class User {
          String some;
      
          public String toString(String a) {
              return "User{" +
                      "name='" + "1" + '\'' +
                      ", some='" + some + '\'' +
                      '}' + a;
          }
      }
      """.trimIndent())
  }

  @Test
  fun testInlineParametersNoCommand(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
          public class User {
              String name;
              String some;
          
              public String toString(String a) {
                  return "User{" +
                          "name='" + name + '\'' +
                          ", some='" + some + '\'' +
                          '}' + a..<caret>;
              }
          }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    assertFalse(elements.any { element -> element.lookupString.contains("Inline", ignoreCase = true) })
  }

  @Test
  fun testCommentElementByLine(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          public String getY() {
              return "y";
          }
      }.<caret>""".trimIndent())
    val elements = myFixture.completeBasic()
    val item = elements.first { element -> element.lookupString.contains("Comment with line comment", ignoreCase = true) }
    completion.selectItem(item)
    val expectedText = """
      //class A {
      //    public String getY() {
      //        return "y";
      //    }
      //}""".trimIndent()
    myFixture.checkResult(expectedText)
    val lookupElement = item.`as`(CommandCompletionLookupElement::class.java)
    if (lookupElement == null) {
      fail(null as String?)
      return@timeoutRunBlocking
    }
    val preview = lookupElement.command.getPreview()
    if (preview !is IntentionPreviewInfo.CustomDiff) {
      fail(null as String?)
      return@timeoutRunBlocking
    }
    assertEquals(preview.modifiedText(), expectedText)
  }

  @Test
  fun testCommentElementByBlock(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          public String getY() {
              return "y";
          }
      }.<caret>""".trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Comment with block", ignoreCase = true) })
    myFixture.checkResult("""
      /*
      class A {
          public String getY() {
              return "y";
          }
      }*/

      """.trimIndent())
  }

  @Test
  fun testRename(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo() {
              String y.<caret> = "1";
              System.out.println(y);
          }
      }""".trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Rename", ignoreCase = true) })
    myFixture.type('\n')
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
    myFixture.checkResult("""
      class A {
          void foo() {
              String n
              umber = "1";
              System.out.println(number);
          }
      }""".trimIndent())
  }

  @Test
  fun testRenameMethod1(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo().<caret> {
              String y = "1";
              System.out.println(y);
          }
      }""".trimIndent())
    val elements = myFixture.completeBasic()
    val lookupElement = elements
      .firstOrNull { element -> element.lookupString.contains("rename", ignoreCase = true) }
      ?.`as`(CommandCompletionLookupElement::class.java)
    assertNotNull(lookupElement)
    assertEquals(TextRange(19, 22), (lookupElement as CommandCompletionLookupElement).highlighting?.range)
  }

  @Test
  fun testRenameRecord(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
        record Records1(int a, int b) .<caret>{
        }""".trimIndent())
    val elements = myFixture.completeBasic()
    val lookupElement = elements
      .firstOrNull { element -> element.lookupString.contains("rename", ignoreCase = true) }
      ?.`as`(CommandCompletionLookupElement::class.java)
    assertNotNull(lookupElement)
    assertEquals(TextRange(7, 15), (lookupElement as CommandCompletionLookupElement).highlighting?.range)
  }

  @Test
  fun testRenameMethod2(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo() {
              String y = "1";
              System.out.println(y);
          }.<caret>
      }""".trimIndent())
    val elements = myFixture.completeBasic()
    val lookupElement = elements
      .firstOrNull { element -> element.lookupString.contains("rename", ignoreCase = true) }
      ?.`as`(CommandCompletionLookupElement::class.java)
    assertNotNull(lookupElement)
    assertEquals(TextRange(19, 22), (lookupElement as CommandCompletionLookupElement).highlighting?.range)
  }

  @Test
  fun testRenameMethod3(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo.<caret>() {
              String y = "1";
              System.out.println(y);
          }
      }""".trimIndent())
    val elements = myFixture.completeBasic()
    val lookupElement = elements
      .firstOrNull { element -> element.lookupString.contains("rename", ignoreCase = true) }
      ?.`as`(CommandCompletionLookupElement::class.java)
    assertNotNull(lookupElement)
    assertEquals(TextRange(19, 22), (lookupElement as CommandCompletionLookupElement).highlighting?.range)
  }

  @Test
  fun testParameterRename(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo(String a.<caret>) {
              String y = "1";
              System.out.println(y);
          }
      }""".trimIndent())
    val elements = myFixture.completeBasic()
    val element = elements
      .firstOrNull { element -> element.lookupString.contains("Rename", ignoreCase = true) }
      ?.`as`(CommandCompletionLookupElement::class.java)
    assertNotNull(element)
    assertEquals(TextRange(30, 31), element?.highlighting?.range)
  }

  @Test
  fun testRenameClass(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo() {
              String y = "1";
              System.out.println(y);
          }
      }.<caret>""".trimIndent())
    val elements = myFixture.completeBasic()
    assertTrue(elements.any { element -> element.lookupString.contains("Rename", ignoreCase = true) })
  }

  @Test
  fun testRenameParameter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo(String a.<caret>) {
          }
      }""".trimIndent())
    val elements = myFixture.completeBasic()
    assertTrue(elements.any { element -> element.lookupString.contains("Rename", ignoreCase = true) })
  }

  @Test
  fun testCommandsOnlyGoToImplementationNotFound(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      interface A{
          public void a.<caret>();
      }      
      """.trimIndent())
    val elements = myFixture.completeBasic()
    assertFalse(elements.any { element -> element.lookupString.contains("Go to impl", ignoreCase = true) })
  }

  @Test
  fun testRenameFile(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
        package com.example;
        
        public class CrudRepo.<caret> <T, ID> {
        }""".trimIndent())
    withContext(Dispatchers.Default) { myFixture.doHighlighting() }
    val elements = myFixture.completeBasic()
    val lookupElement = elements.firstOrNull { element -> element.lookupString.contains("Rename File", ignoreCase = true) }
    assertNotNull(lookupElement)
    val element = lookupElement?.`as`(CommandCompletionLookupElement::class.java)
    assertNotNull(element)
    assertNotNull(element?.preview(ActionContext.from(myFixture.editor, myFixture.file)))
  }

  @Test
  fun testRedCode(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    val psiFile = myFixture.configureByText(JavaFileType.INSTANCE, """
    class A { 
      void foo() {
        int y = 10L<caret>;
      } 
    }
    """.trimIndent())
    withContext(Dispatchers.Default) { myFixture.doHighlighting() }
    myFixture.type(".")
    val elements = myFixture.completeBasic()
    val item = elements.first { element -> element.lookupString.contains("Convert literal to", ignoreCase = true) }
    val documentationProvider = LookupElementCustomPreviewHolderDocumentationProvider()
    val documentationTarget = documentationProvider.documentationTarget(psiFile, item, myFixture.editor.caretModel.offset)
    val documentation = documentationTarget?.computeDocumentation() as? AsyncDocumentation
    assertNotNull(documentation)
    val resultDocumentation = runBlockingMaybeCancellable { documentation?.supplier?.invoke() } as? DocumentationData
    assertNotNull(resultDocumentation)
    val expected = """<ideaFloatingCodePreview background-color="#ffffff" font-size="13">
      <div style="#ffffff; line-height:1.3200000524520874;"><div style="background-color:#ffffff;color:#000000"><pre style="font-family:'JetBrains Mono',monospace;"><span style="font-size: 90%; color:#999999;">  3  </span><span style="color:#000080;font-weight:bold;">int&#32;</span>y&#32;=&#32;<span style="color:#0000ff;background-color:#cad9fa;">10</span>;</pre></div>
      </div></ideaFloatingCodePreview>"""
    assertEquals(expected, resultDocumentation?.html ?: "")
    completion.selectItem(item)
    myFixture.checkResult("""
    class A { 
      void foo() {
        int y = 10;
      } 
    }
  """.trimIndent())
  }

  @Test
  fun testRedCodeImport(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
    class A {
      void foo() {
        List<String> y = new ArrayList<caret><String>;
      }
    }
    """.trimIndent())
    withContext(Dispatchers.Default) { myFixture.doHighlighting() }
    myFixture.type(".")
    val elements = myFixture.completeBasic()
    assertTrue(elements.any { element -> element.lookupString.contains("Import", ignoreCase = true) })
  }

  @Test
  fun testRedCodeImportWithTags(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      private record Person(String name, int age) {
          private Person(String name) {
              this.name = name;
          }

          public static void main(String[] args) {
              var person = new Person()<caret>;
          }
      }""".trimIndent())
    withContext(Dispatchers.Default) { myFixture.doHighlighting() }
    myFixture.type(".")
    val elements = myFixture.completeBasic()
    assertTrue(elements.any { element -> element.lookupString.contains("Change signature of Person(String)", ignoreCase = true) })
  }

  @Test
  fun testInspectionFromAnotherLine(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.enableInspections(StreamApiMigrationInspection())
    myFixture.configureByText(JavaFileType.INSTANCE, """
        import java.io.BufferedReader;
        import java.io.FileReader;
        import java.io.IOException;

        public class Test {
          void main() throws IOException {
              var reader = new BufferedReader(new FileReader("input.txt"));
              String line;
              while ((line = reader.readLine()) != null) {
                  System.out.println(line);
              }<caret>
          }
        }""".trimIndent())
    withContext(Dispatchers.Default) { myFixture.doHighlighting() }
    myFixture.type(".")
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Collapse loop with stream 'forEach()'", ignoreCase = true) })
    myFixture.checkResult("""
      import java.io.BufferedReader;
      import java.io.FileReader;
      import java.io.IOException;
      
      public class Test {
        void main() throws IOException {
            var reader = new BufferedReader(new FileReader("input.txt"));
            reader.lines().forEach(System.out::println);
        }
      }""".trimIndent())
  }

  @Test
  fun testChangeSignature(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    var text = """
      abstract class A { 
        void foo() <caret>{
        }<caret>
        abstract void bar<caret>()<caret>;
      }
      """.trimIndent()
    val indexes = mutableListOf<Int>()
    var index = -1
    while (true) {
      index = text.indexOf("<caret>", index + 1)
      if (index == -1) {
        break
      }
      text = text.replaceFirst("<caret>", "")
      indexes.add(index)
    }
    myFixture.configureByText(JavaFileType.INSTANCE, text.replace("<caret>", ""))
    for (index in indexes) {
      myFixture.editor.caretModel.moveToOffset(index)
      withContext(Dispatchers.Default) { myFixture.doHighlighting() }
      myFixture.type(".")
      val elements = myFixture.completeBasic()
      assertNotNull(elements.firstOrNull { element -> element.lookupString.contains("Change Sign", ignoreCase = true) })
      myFixture.performEditorAction("EditorBackSpace")
    }
  }

  @Test
  fun testChangeParameters(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    val text = """
      abstract class A { 
        void foo().changep<caret>{
        }
        abstract void bar();
      }
      """.trimIndent()
    myFixture.configureByText(JavaFileType.INSTANCE, text)
    val elements = myFixture.completeBasic()
    val lookupElement = elements.firstOrNull { element -> element.lookupString.contains("Change Sign", ignoreCase = true) }
    assertNotNull(lookupElement)
    val presentation = LookupElementPresentation()
    lookupElement!!.renderElement(presentation)
    assertTrue(presentation.itemText!!.contains("Tag"))
  }

  @Test
  fun testFlipIntention(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A { 
        void foo() {
          if(1==2<caret>){}
        } 
      }
      """.trimIndent())
    withContext(Dispatchers.Default) { myFixture.doHighlighting() }
    myFixture.type(".")
    val elements = myFixture.completeBasic()
    val item = elements.first { element -> element.lookupString.contains("flip '=='", ignoreCase = true) }
    assertEquals(TextRange(33, 37), (item.`as`(CommandCompletionLookupElement::class.java))?.highlighting?.range)
    completion.selectItem(item)
    myFixture.checkResult("""
      class A { 
        void foo() {
          if(2 == 1){}
        } 
      }
    """.trimIndent())
  }

  @Test
  fun testUncommentBlockComment(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
        class A {
            /*// Static initialization block
            static {
                System.out.println("Class A is being initialized");
            }*/<caret>
        }
      """.trimIndent())
    withContext(Dispatchers.Default) { myFixture.doHighlighting() }
    myFixture.type(".")
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("uncomment", ignoreCase = true) })
    myFixture.checkResult("""
        class A {
            // Static initialization block
            static {
                System.out.println("Class A is being initialized");
            }
        }
    """.trimIndent())
  }

  @Test
  fun testCreateFromUsages(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class Test {

          public static void main(String[] args){
              Test t = new Test()
              t<caret>
          }
      }
      """.trimIndent())
    myFixture.type(".test")
    val elements = myFixture.completeBasic()
    TemplateManagerImpl.setTemplateTesting(myFixture.testRootDisposable)
    completion.selectItem(elements.first { element -> element.lookupString.contains("Create method from", ignoreCase = true) })
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
    myFixture.checkResult("""
      class Test {
      
          public static void main(String[] args){
              Test t = new Test()
              t.test();
          }
      
          private void test() {
      ${"        "}
          }
      }
    """.trimIndent())
  }

  @Test
  fun testCreateFromUsagesSkipConstructors(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class Test {

          public static void main(String[] args){
              new Test<caret>()
          }
      }
      """.trimIndent())
    myFixture.type(".")
    val elements = myFixture.completeBasic()
    assertFalse(elements.any { element -> element.lookupString.contains("Create method from", ignoreCase = true) })
  }

  @Test
  fun testCreateFromUsagesSkipConstructorsDoubleDots(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class Test {

          public static void main(String[] args){
              new Test<caret>()
          }
      }
      """.trimIndent())
    myFixture.type("..")
    val elements = myFixture.completeBasic()
    assertFalse(elements.any { element -> element.lookupString.contains("Create method from", ignoreCase = true) })
  }

  @Test
  fun testInspection(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.enableInspections(SizeReplaceableByIsEmptyInspection())
    myFixture.configureByText(JavaFileType.INSTANCE, """
      import java.util.List;
      class A { 
        void foo(List<String> a) {
          if(a.size()==0)<caret>{}
        } 
      }
      """.trimIndent())
    withContext(Dispatchers.Default) { myFixture.doHighlighting() }
    myFixture.type(".")
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("isEmpty", ignoreCase = true) })
    myFixture.checkResult("""
      import java.util.List;
      class A { 
        void foo(List<String> a) {
          if(a.isEmpty()){}
        } 
      }
      """.trimIndent())
  }

  @Test
  fun testBinaryNotAllowed(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(false, myFixture.testRootDisposable)
    val psiClass = JavaPsiFacade.getInstance(myFixture.project).findClass(JAVA_LANG_CLASS, GlobalSearchScope.allScope(myFixture.project))
    val file = psiClass?.containingFile?.virtualFile
    assertNotNull(file)
    myFixture.openFileInEditor(file!!)
    val text = myFixture.file.text
    val pattern = " Serializable"
    val index = text.indexOf(pattern)
    assertTrue(index >= 0)
    myFixture.editor.caretModel.moveToOffset(index + pattern.length)
    val hintManager = createTestHintManager()
    completion.type(".")
    assertTrue(hintManager.called)
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
    assertNull(completion.getLookup())
  }

  @Test
  fun testBinaryNotAllowedCalledCompletion(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    CommandCompletionSettingsService.getInstance().readOnlyEnabled(true)
    val psiClass = JavaPsiFacade.getInstance(myFixture.project).findClass(JAVA_LANG_CLASS, GlobalSearchScope.allScope(myFixture.project))
    val file = psiClass?.containingFile?.virtualFile
    assertNotNull(file)
    myFixture.openFileInEditor(file!!)
    val text = myFixture.file.text
    val pattern = " Serializable"
    val index = text.indexOf(pattern)
    assertTrue(index >= 0)
    myFixture.editor.caretModel.moveToOffset(index + pattern.length)
    val hintManager = createTestHintManager()
    completion.type(".")
    assertTrue(!hintManager.called)
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
    assertNotNull(completion.getLookup()!!.items.first { element -> element.lookupString.contains("Copy Refer", ignoreCase = true) })
  }

  private fun createTestHintManager(): TestHintManager {
    val manager = TestHintManager()
    ApplicationManager.getApplication().replaceService(HintManager::class.java, manager, myFixture.testRootDisposable)
    return manager
  }

  @Test
  fun testExtractField(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo() {
              String y.<caret> = "1";
          }
      }""".trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Introduce field", ignoreCase = true) })
    myFixture.type('\n')
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
    myFixture.checkResult("""
    class A {

        private String y;
    
        void foo() {
            y = "1";
       
        }
    }""".trimIndent())
  }

  @Test
  fun testExtractParameter(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo() {
              String y.<caret> = "1";
          }
      }""".trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Introduce parameter", ignoreCase = true) })
    myFixture.type('\n')
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
    myFixture.checkResult("""
    class A {
        void foo(String y) {
        }
    }

    """.trimIndent())
  }

  @Test
  fun testExtractConstant(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo() {
              String y = "1".<caret>;
          }
      }""".trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Introduce constant", ignoreCase = true) })
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
    myFixture.checkResult("""
    class A {

        public static final String NUMBER = "1";

        void foo() {
            String y = NUMBER;
        }
    }
    """.trimIndent())
  }

  @Test
  fun testExtractConstantFromLiteral(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo() {
              "1".<caret>;
          }
      }""".trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Introduce constant", ignoreCase = true) })
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
    myFixture.checkResult("""
    class A {

        public static final String NUMBER = "1";

        void foo() {
        }
    }
    """.trimIndent())
  }

  @Test
  fun testExtractVariableInsideNewGenericType(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      package org.example;

      import java.util.ArrayList;
      
      public class A {
          void foo() {
              new ArrayList<String.<caret>>()
          }
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Introduce variable", ignoreCase = true) })
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()

    myFixture.checkResult("""
    package org.example;

    import java.util.ArrayList;
    
    public class A {
        void foo() {
            ArrayList<String> strings = new ArrayList<>();
        }
    }
    """.trimIndent())
  }

  @Test
  fun testExtractVariableGenericTypeInsideGenericType(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      package org.example;

      import java.util.ArrayList;
      
      public class A {
          void foo() {
              new ArrayList<String>(new ArrayList<String.<caret>>());
          }
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Introduce variable", ignoreCase = true) })
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()

    myFixture.checkResult("""
    package org.example;

    import java.util.ArrayList;
    
    public class A {
        void foo() {
            ArrayList<String> strings = new ArrayList<>();
            new ArrayList<String>(strings);
        }
    }
    """.trimIndent())
  }

  @Test
  fun testExtractVariableAfterNewGenericTypeWithError(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      package org.example;

      import java.util.ArrayList;
      
      public class A {
          void foo() {
              new ArrayList<String>().<caret>
          }
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    assertNull(elements.firstOrNull { element -> element.lookupString.contains("Introduce variable", ignoreCase = true) })
    // from error quick fix
    completion.selectItem(elements.first { element -> element.lookupString.contains("Introduce local variable", ignoreCase = true) })
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()

    myFixture.checkResult("""
    package org.example;

    import java.util.ArrayList;
    
    public class A {
        void foo() {
            ArrayList<String> strings = new ArrayList<>();
        }
    }
    """.trimIndent())
  }

  @Test
  fun testExtractVariableAfterNewGenericType(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      package org.example;

      import java.util.ArrayList;
      
      public class A {
          void foo() {
              new ArrayList<String>().<caret>;
          }
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()

    completion.selectItem(elements.first { element -> element.lookupString.contains("Introduce variable", ignoreCase = true) })
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()

    myFixture.checkResult("""
    package org.example;

    import java.util.ArrayList;
    
    public class A {
        void foo() {
            ArrayList<String> strings = new ArrayList<>();
        }
    }
    """.trimIndent())
  }

  @Test
  fun testExtractLocalVariableLiteral(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo() {
              String y = "1".<caret>;
          }
      }""".trimIndent())

    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Introduce variable", ignoreCase = true) })
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()

    myFixture.checkResult("""
    class A {
        void foo() {
            String number = "1";
            String y = number;
        }
    }""".trimIndent())
  }

  @Test
  fun testExtractLocalVariableManyLiterals(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo() {
              String y = "1" + "2".<caret>;
          }
      }""".trimIndent())

    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Introduce variable", ignoreCase = true) })
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()

    myFixture.checkResult("""
    class A {
        void foo() {
            String s = "1" + "2";
            String y = s;
        }
    }""".trimIndent())
  }

  @Test
  fun testExtractLocalVariableManyLiteralsOnPrefix(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo() {
              String y = "1".<caret> + "2";
          }
      }""".trimIndent())

    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Introduce variable", ignoreCase = true) })
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()

    myFixture.checkResult("""
    class A {
        void foo() {
            String number = "1";
            String y = number + "2";
        }
    }""".trimIndent())
  }

  @Test
  fun testExtractLocalVariableInChainCall(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          static class B {
              String get() {
                  return null
              }
          }
          
          void foo() {
              new B().get().<caret>;
          }
      }""".trimIndent())

    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Introduce variable", ignoreCase = true) })
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()

    myFixture.checkResult("""
    class A {
        static class B {
            String get() {
                return null
            }
        }
        
        void foo() {
            String s = new B().get();
        }
    }""".trimIndent())
  }

  @Test
  fun testExtractLocalVariableInChainCallPrefix(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          static class B {
              String get() {
                  return null
              }
          }
          
          void foo() {
              new B().<caret>.get();
          }
      }""".trimIndent())

    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Introduce variable", ignoreCase = true) })
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()

    myFixture.checkResult("""
    class A {
        static class B {
            String get() {
                return null
            }
        }
        
        void foo() {
            B b = new B();
            b.get();
        }
    }""".trimIndent())
  }

  @Test
  fun testExtractMethodInCallChain(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          static class B {
              String get() {
                  return null
              }
          }
          
          void foo() {
              new B().get().<caret>;
          }
      }""".trimIndent())

    val elements = myFixture.completeBasic()
    assertTrue(elements.any { element -> element.lookupString.contains("Extract method", ignoreCase = true) })
  }

  @Test
  fun testExtractMethodInCallChainWithPrefix(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          static class B {
              String get() {
                  return null
              }
          }
          
          void foo() {
              new B().<caret>.get();
          }
      }""".trimIndent())

    val elements = myFixture.completeBasic()
    assertTrue(elements.any { element -> element.lookupString.contains("Extract method", ignoreCase = true) })
  }

  @Test
  fun testExtractMethodControlFlowForStatementLBrace(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo() {
              for(;;) {.<caret>
              
              }
          }
      }""".trimIndent())

    val elements = myFixture.completeBasic()
    assertTrue(elements.any { element -> element.lookupString.contains("Extract method", ignoreCase = true) })
  }

  @Test
  fun testExtractMethodControlFlowForStatementRBrace(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo() {
              for(;;) {
              
              }.<caret>
          }
      }""".trimIndent())

    val elements = myFixture.completeBasic()
    assertTrue(elements.any { element -> element.lookupString.contains("Extract method", ignoreCase = true) })
  }

  @Test
  fun testExtractMethodControlFlowIfStatement(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo() {
              if(true) {.<caret>
              
              }
          }
    """)

    val elements = myFixture.completeBasic()
    assertTrue(elements.any { element -> element.lookupString.contains("Extract method", ignoreCase = true) })
  }

  @Test
  fun testExtractMethodControlFlowIfElseStatement(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo() {
              if(true) {
              
              } else {.<caret>
              
              }
          }
    """)

    val elements = myFixture.completeBasic()
    assertTrue(elements.any { element -> element.lookupString.contains("Extract method", ignoreCase = true) })
  }

  @Test
  fun testCorrectTextOfInspection(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo() {
              int a = 1_000_000.<caret>;
          }
      }""")

    myFixture.enableInspections(RemoveLiteralUnderscoresInspection())
    withContext(Dispatchers.Default) { myFixture.doHighlighting() }
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first { element -> element.lookupString.contains("Replace '1_000_000' with '1000000'", ignoreCase = true) })
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()

    myFixture.checkResult("""
      class A {
          void foo() {
              int a = 1000000;
          }
      }""")
  }

  @Test
  fun testExtractMethodInTheEndOfStatement(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo() {
              System.out.println(1).<caret>;
          }
    """)

    val elements = myFixture.completeBasic()
    assertTrue(elements.any { element -> element.lookupString.contains("Extract method", ignoreCase = true) })
  }

  @Test
  fun testExtractMethodControlFlowIfElseIfStatement(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo() {
              if(true) {
              
              } else if(true) {
              
              } else if (true) {
              } else {.<caret>
              }
          }
    """)
  }

  @Test
  fun testMoveMethod(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      public class Main {

          public static String a(String a2) {
              System.out.println(a2);
              return "1";
          }.<caret>

      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    assertTrue(elements.any { element -> element.lookupString.equals("Move", ignoreCase = true) })
  }

  @Test
  fun testCopyClass(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      public class Main.<caret> {

          public static String a(String a2) {
              System.out.println(a2);
              return "1";
          }

      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    assertTrue(elements.any { element -> element.lookupString.equals("Copy", ignoreCase = true) })
  }

  @Test
  fun testInlineReferenceOnlyVariables(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
        public class B {
            void foo(){
            }
        }

        class C extends B {
            @Override..<caret>
            void foo() {
                super.foo();
            }
        }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    assertTrue(elements.none { element -> element.lookupString.contains("Inline", ignoreCase = true) })
  }

  @Test
  fun testShowOnlyStrictWarning(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
        public class B {
          public void someMethod(String s, String string..<caret>) {
          }
        }
      """.trimIndent())
    myFixture.enableInspections(UnusedDeclarationInspection())
    withContext(Dispatchers.Default) { myFixture.doHighlighting() }
    val elements = myFixture.completeBasic()
    assertTrue(elements.none { element -> element.lookupString.contains("Rename 's'", ignoreCase = true) })
  }

  @Test
  fun testDoNotCloseAfterPreview(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class Test {
          void f(Iterable<String> it) {
            it.<caret>;
          }
        }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    val lookupElement = elements.first { element -> element.lookupString.contains("Iterate over", ignoreCase = true) }
    assertNotNull(lookupElement)
    val element = lookupElement.`as`(CommandCompletionLookupElement::class.java)
    assertNotNull(element)
    assertNotNull(element?.preview(ActionContext.from(myFixture.editor, myFixture.file)))
    assertNotNull(completion.getLookup())
  }

  @Test
  fun testNoUsualCompletionAfterDoubleDot(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
        class A {
            void method() {
                var l = new String("1"..to<caret>);
            }
        }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    assertTrue(elements.none { element -> element.lookupString.contains("toString", ignoreCase = true) })
  }

  @Test
  fun testNoJavaCompletionAfterSingleDotInParameterList(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
        class A {
            void method(String.<caret> text) {
            }
        }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    assertTrue(elements == null || elements.isEmpty())
  }

  @Test
  fun testVarargsDotCommandIsFirstAfterDoubleDotInParameterList(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
        class A {
            void method(String..<caret> text) {
            }
        }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    assertEquals(".", elements.first().lookupString)
    assertNotNull(elements.first().`as`(CommandCompletionLookupElement::class.java))
  }

  @Test
  fun testVarargsDotCommandInsert(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
        class A {
            void method(String..<caret> text) {
            }
        }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    completion.selectItem(elements.first())
    myFixture.checkResult("""
        class A {
            void method(String... text) {
            }
        }
      """.trimIndent())
  }

  @Test
  fun testNoCreateFromUsagesAfterDoubleDot(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
        enum Color {
          RED, GREEN, BLUE, YELLOW, BROWN
        }

        class A {
          Color color = Color.BROWN..<caret>;
        }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    assertNull(elements.firstOrNull { element -> element.lookupString.contains("Create method from", ignoreCase = true) })
  }

  @Test
  fun testCreateFromUsagesBeforeSemiComa(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
        enum Color {
          RED, GREEN, BLUE, YELLOW, BROWN
        }

        class A {
          Color color = Color.BROWN.<caret>;
        }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    assertTrue(elements.any { element -> element.lookupString.contains("Create method from", ignoreCase = true) })
  }

  @Test
  fun testViewStructure(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
        enum Color {
          RED, GREEN, BLUE, YELLOW, BROWN
        }

        class A {
          Color color = Color.BROWN.<caret>;
        }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    assertTrue(elements.any { element -> element.lookupString.contains("Go to members", ignoreCase = true) })
  }

  @Test
  fun testForceCallException(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A { 
        void foo() {
        } 
      }
      a<caret>""".trimIndent())
    myFixture.completeBasic()
  }

  @Test
  fun testNotNullInspection(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.enableInspections(NullableStuffInspection())
    JSpecifyTestUtil.addJSpecifyNullMarked(myFixture)
    JSpecifyTestUtil.addJSpecifyNonNull(myFixture)
    myFixture.configureByText("package-info.java", """
          @NullMarked
          package org.example;
          
          import org.jspecify.annotations.NullMarked;
      """.trimIndent())
    myFixture.configureByText(JavaFileType.INSTANCE, """
      package org.example;
      import org.jspecify.annotations.NonNull;
      class Main2 {
          public static @NonNull..<caret> Integer useValue() {
              return 1;
          }
      }""".trimIndent())
    val elements = myFixture.completeBasic()
    assertTrue(elements.any { element -> element.lookupString.contains("Remove annotation", ignoreCase = true) })
  }

  @Test
  fun testCompletionInsideLiteral(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      public class B<T> {
        static void main() {
            call("class A{}.<caret>");
        }
    
        private static void call(String number) {}
    }""".trimIndent())
    val basic = myFixture.completeBasic()
    assertTrue(basic.none { element -> element.`as`(CommandCompletionLookupElement::class.java) != null })
  }

  @Test
  fun testHighlightingFormat(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      import java.util.List;
      .<caret>
      class A {
          void foo() {
              String y = "1";
          }
      }""".trimIndent())
    val elements = myFixture.completeBasic()
    val lookupElement = elements.first { element ->
      element.`as`(CommandCompletionLookupElement::class.java) != null &&
      element.lookupString.contains("Reformat", ignoreCase = true)
    }
    val completionLookupElement = lookupElement.`as`(CommandCompletionLookupElement::class.java)
    if (completionLookupElement == null) {
      fail(null as String?)
      return@timeoutRunBlocking
    }
    assertEquals(TextRange(0, 82), completionLookupElement.highlighting?.range)
  }

  @Test
  fun testParameterInfo(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      public class B<T> {
        static void main() {
            call("A".<caret>);
        }
    
        private static void call(String number) {}
    }""".trimIndent())
    val elements = myFixture.completeBasic()
    assertTrue(elements.any { element ->
      element.lookupString.contains("Parameter info", ignoreCase = true)
    })
  }

  @Test
  fun testShowLiveTemplate(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo() {
              .<caret>
          }
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    assertNotNull(elements.firstOrNull { element -> element.lookupString.contains("Live template", ignoreCase = true) })
  }

  @Test
  fun testInsertLiveTemplate(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A {
          void foo() {
              .insert<caret>
          }
      }
      """.trimIndent())
    val elements = myFixture.completeBasic()
    assertNotNull(elements.firstOrNull { element -> element.lookupString.contains("Live template", ignoreCase = true) })
  }

  @Test
  fun testDynamicGroupToolInspection(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.enableInspections(MockDynamicGroupInspection(), MockDynamicGroupChildInspection())
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A { 
        void foo() {
          int badToken<caret> = 1;
        } 
      }
      """.trimIndent())
    withContext(Dispatchers.Default) { myFixture.doHighlighting() }
    myFixture.type(".")
    val elements = myFixture.completeBasic()
    val command = elements.first { element ->
      element.lookupString.contains("Replace bad token", ignoreCase = true) &&
      element.`as`(CommandCompletionLookupElement::class.java) != null
    }
    completion.selectItem(command)
    myFixture.checkResult("""
      class A { 
        void foo() {
          int goodToken = 1;
        } 
      }
    """.trimIndent())
  }

  @Test
  fun testFixRenamesItselfDuringIsAvailable(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
    myFixture.enableInspections(MockRenamingFixInspection())
    myFixture.configureByText(JavaFileType.INSTANCE, """
      class A { 
        void foo() {
          int badToken<caret> = 1;
        } 
      }
      """.trimIndent())
    withContext(Dispatchers.Default) { myFixture.doHighlighting() }
    myFixture.type(".")
    val elements = myFixture.completeBasic()
    val command = elements.first { element ->
      element.lookupString.contains("Replace bad token", ignoreCase = true) &&
      element.`as`(CommandCompletionLookupElement::class.java) != null
    }
    completion.selectItem(command)
    myFixture.checkResult("""
      class A { 
        void foo() {
          int goodToken = 1;
        } 
      }
    """.trimIndent())
  }

  private class TestHintManager : HintManagerImpl() {
    var called: Boolean = false
    override fun showInformationHint(editor: Editor, component: JComponent, position: Short, onHintHidden: Runnable?) {
      super.showInformationHint(editor, component, position, onHintHidden)
      called = true
    }
  }

  private class MockDynamicGroupInspection : LocalInspectionTool(), DynamicGroupTool {
    override fun getShortName(): String = "MockDynamicGroupParent"
    override fun getDisplayName(): String = "Mock dynamic group parent"
    override fun getGroupDisplayName(): String = "Mock"

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
      return object : JavaElementVisitor() {
        override fun visitLocalVariable(variable: PsiLocalVariable) {
          val nameIdentifier = variable.nameIdentifier ?: return
          if (nameIdentifier.text != "badToken") return
          val fix = object : LocalQuickFix {
            override fun getFamilyName(): String = "Replace bad token"
            override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
              val identifier = descriptor.psiElement ?: return
              val factory = JavaPsiFacade.getElementFactory(project)
              identifier.replace(factory.createIdentifier("goodToken"))
            }
          }
          val rawDescriptor = holder.manager.createProblemDescriptor(
            nameIdentifier, "Bad token", fix, ProblemHighlightType.GENERIC_ERROR_OR_WARNING, isOnTheFly
          ) as ProblemDescriptorBase
          holder.registerProblem(ProblemDescriptorWithReporterName(rawDescriptor, "MockDynamicGroupChild"))
        }
      }
    }

    override fun getChildren(): List<LocalInspectionToolWrapper> =
      listOf(LocalInspectionToolWrapper(MockDynamicGroupChildInspection()))
  }

  private class MockDynamicGroupChildInspection : LocalInspectionTool() {
    override fun getShortName(): String = "MockDynamicGroupChild"
    override fun getDisplayName(): String = "Mock dynamic group child"
    override fun getGroupDisplayName(): String = "Mock"
  }

  private class MockRenamingFixInspection : LocalInspectionTool() {
    override fun getShortName(): String = "MockRenamingFix"
    override fun getDisplayName(): String = "Mock renaming fix"
    override fun getGroupDisplayName(): String = "Mock"

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
      return object : JavaElementVisitor() {
        override fun visitLocalVariable(variable: PsiLocalVariable) {
          val nameIdentifier = variable.nameIdentifier ?: return
          if (nameIdentifier.text != "badToken") return
          holder.registerProblem(nameIdentifier, "Bad token", ProblemHighlightType.GENERIC_ERROR_OR_WARNING, RenamingFix())
        }
      }
    }
  }

  private class RenamingFix : IntentionAndQuickFixAction() {
    private var renamed = false

    override fun getFamilyName(): String = "Renaming family"
    override fun applyFix(
      project: Project,
      psiFile: PsiFile?,
      editor: Editor?,
    ) {
      val identifier = psiFile?.findElementAt((editor?.caretModel?.offset ?: 1) - 1) ?: return
      val factory = JavaPsiFacade.getElementFactory(project)
      identifier.replace(factory.createIdentifier("goodToken"))
    }

    override fun getName(): String = if (renamed) "Replace bad token" else "Initial name"

    override fun getText(): String = name

    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean {
      renamed = true
      return true
    }

    override fun startInWriteAction(): Boolean = true
  }
}
