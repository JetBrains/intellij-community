// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source.tree.injected

import com.intellij.codeInsight.intention.impl.QuickEditAction
import com.intellij.ide.highlighter.JavaFileType
import com.intellij.injected.editor.DocumentWindow
import com.intellij.injected.editor.EditorWindow
import com.intellij.lang.Language
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.lang.injection.MultiHostInjector
import com.intellij.lang.injection.MultiHostRegistrar
import com.intellij.lang.injection.MultiHostRegistrarPlaceholderHelper
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModCommand
import com.intellij.modcommand.ModCommandExecutor
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.ElementManipulators
import com.intellij.psi.FileThreadingContracts
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.PsiVariable
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.psi.impl.ResolveScopeManager
import com.intellij.psi.injection.Injectable
import com.intellij.psi.util.parentOfType
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.LeakHunter
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.assertNothingLogged
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor
import com.intellij.testFramework.fixtures.InjectionTestFixture
import com.intellij.testFramework.javaSharedModuleProjectFixture
import com.intellij.testFramework.javaSourceRootCodeInsightFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.SmartList
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.intellij.plugins.intelliLang.StoringFixPresenter
import org.intellij.plugins.intelliLang.inject.InjectLanguageAction
import org.intellij.plugins.intelliLang.inject.UnInjectLanguageAction
import org.jetbrains.uast.expressions.UStringConcatenationsFacade
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@TestApplication
class JavaInjectedFileChangesHandlerTest {
  companion object {
    private val projectFixture = javaSharedModuleProjectFixture { module ->
      ModuleRootModificationUtil.updateModel(module, DefaultLightProjectDescriptor::addJetBrainsAnnotations)
    }
  }

  private val myFixture by javaSourceRootCodeInsightFixture(projectFixture, PathManager.getHomePath())

  private val project get() = myFixture.project

  @Test
  fun `test edit multiline in fragment-editor`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {

      configureByText("classA.java", """
          class A {
            void foo() {
              String a = "{\"bca\":<caret> \n" +
                      "1}";
            }
          }
      """.trimIndent())

      val fragmentFile = injectAndOpenInFragmentEditor("JSON")
      assertEquals("{\"bca\": \n1}", fragmentFile.text)

      fragmentFile.edit { insertString(text.indexOf(":"), "\n") }
      checkResult("""
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
              @Language("JSON") String a = "{\"bca\"\n" +
                      ": \n" +
                      "1}";
            }
          }
      """.trimIndent())
    }

  }

  @Test
  fun `test ModCommand edit within one line keeps the spaces around the host`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {

      configureByText("classA.java", """
          class A {
            void foo() {
              String a="{\"bca\":<caret> 1}";
            }
          }
      """.trimIndent())

      InjectLanguageAction.invokeImpl(project,
                                      myFixture.editor,
                                      myFixture.file,
                                      Injectable.fromLanguage(Language.findLanguageByID("JSON")))
      val number = InjectedLanguageManager.getInstance(project).findInjectedElementAt(file, file.text.indexOf("1"))!!.parent
      val command = ModCommand.psiUpdate(number) { copy ->
        val json = PsiFileFactory.getInstance(project).createFileFromText("a.json", Language.findLanguageByID("JSON")!!, "2")
        copy.replace(json.firstChild)
      }
      CommandProcessor.getInstance().executeCommand(project, {
        ModCommandExecutor.getInstance().executeInteractively(ActionContext.from(editor, file), command, editor)
      }, null, null)
      checkResult("""
          class A {
            void foo() {
              String a="{\"bca\": 2}";
            }
          }
      """.trimIndent())
      UnInjectLanguageAction.invokeImpl(project, injectionTestFixture.topLevelEditor, injectionTestFixture.topLevelFile)
    }
  }

  @Test
  fun `test temp injection survive on host death and no edit in uninjected`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {

      configureByText("classA.java", """
          class A {
            void foo() {
              String a = "{\"bca\":<caret> \n1}";
            }
          }
      """.trimIndent())

      InjectLanguageAction.invokeImpl(project,
                                      myFixture.editor,
                                      myFixture.file,
                                      Injectable.fromLanguage(Language.findLanguageByID("JSON")))

      val quickEditHandler = QuickEditAction().invokeImpl(project, editor, file)
      val fragmentFile = quickEditHandler.newFile

      assertEquals("{\"bca\": \n1}", fragmentFile.text)
      injectionTestFixture.assertInjectedLangAtCaret("JSON")

      fragmentFile.edit { insertString(text.indexOf(":"), "\n") }
      checkResult("""
          class A {
            void foo() {
              String a = "{\"bca\"\n" +
                      ": \n" +
                      "1}";
            }
          }
      """.trimIndent())
      injectionTestFixture.assertInjectedLangAtCaret("JSON")
      UnInjectLanguageAction.invokeImpl(project, injectionTestFixture.topLevelEditor, injectionTestFixture.topLevelFile)
      injectionTestFixture.assertInjectedLangAtCaret(null)

      assertFalse(quickEditHandler.isValid)
      fragmentFile.edit { insertString(text.indexOf(":"), "       ") }
      checkResult("""
          class A {
            void foo() {
              String a = "{\"bca\"\n" +
                      ": \n" +
                      "1}";
            }
          }
      """.trimIndent())
    }
  }

  @Test
  fun `test delete in multiple hosts`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {

      configureByText("classA.java", """
          class A {
            void foo() {
              String a = "<html>line\n" +
                      "anotherline<caret>\n" +
                      "finalLine</html>";
            }
          }
      """.trimIndent())

      val fragmentFile = injectAndOpenInFragmentEditor("HTML")
      assertEquals("<html>line\nanotherline\nfinalLine</html>", fragmentFile.text)

      fragmentFile.edit {
        findAndDelete("ne\nanot")
      }
      checkResult("""
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
              @Language("HTML") String a = "<html>li" +
                      "herline\n" +
                      "finalLine</html>";
            }
          }
      """.trimIndent())
    }

  }

  @Test
  fun `test edit multipart in 4 steps`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {

      configureByText("classA.java", """
          class A {
            void foo() {
              String a = "{\"a\"<caret>: 1}";
            }
          }
      """.trimIndent())

      val fragmentFile = injectAndOpenInFragmentEditor("JSON")
      assertEquals("{\"a\": 1}", fragmentFile.text)

      fragmentFile.edit { insertString(text.indexOf("a"), "bc") }
      checkResult("""
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
              @Language("JSON") String a = "{\"bca\": 1}";
            }
          }
      """.trimIndent())
      injectionTestFixture.assertInjectedLangAtCaret("JSON")
      fragmentFile.edit { insertString(text.indexOf("1"), "\n") }
      checkResult("""
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
              @Language("JSON") String a = "{\"bca\": \n" +
                      "1}";
            }
          }
      """.trimIndent(), true)
      injectionTestFixture.assertInjectedLangAtCaret("JSON")
      fragmentFile.edit { insertString(text.indexOf(":"), "\n") }
      checkResult("""
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
              @Language("JSON") String a = "{\"bca\"\n" +
                      ": \n" +
                      "1}";
            }
          }
      """.trimIndent(), true)
      injectionTestFixture.assertInjectedLangAtCaret("JSON")
      assertEquals("{\"bca\"\n: \n1}", fragmentFile.text)
      fragmentFile.edit { deleteString(0, textLength) }
      checkResult("""
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
              @Language("JSON") String a = "";
            }
          }
      """.trimIndent(), true)
      injectionTestFixture.assertInjectedLangAtCaret("JSON")
    }

  }

  @Test
  fun `test delete-insert-delete`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {

      configureByText("classA.java", """
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
              @Language("JSON") String a = "{\"bca\"<caret>\n" +
                      ": \n" +
                      "1}";
            }
          }
      """.trimIndent())

      val quickEditHandler = QuickEditAction().invokeImpl(project, injectionTestFixture.topLevelEditor, injectionTestFixture.topLevelFile)
      val fragmentFile = quickEditHandler.newFile
      assertEquals("{\"bca\"\n: \n1}", fragmentFile.text)
      fragmentFile.edit { deleteString(0, textLength) }
      checkResult("""
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
              @Language("JSON") String a = "";
            }
          }
      """.trimIndent(), true)
      assertEquals("", fragmentFile.text)
      fragmentFile.edit { insertString(0, "{\"bca\"\n: \n1}") }
      checkResult("""
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
              @Language("JSON") String a = "{\"bca\"\n" +
                      ": \n" +
                      "1}";
            }
          }
      """.trimIndent(), true)
      assertEquals("{\"bca\"\n: \n1}", fragmentFile.text)
      fragmentFile.edit { deleteString(0, textLength) }
      checkResult("""
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
              @Language("JSON") String a = "";
            }
          }
      """.trimIndent(), true)
      assertEquals("", fragmentFile.text)
      fragmentFile.edit { insertString(0, "{\"bca\"\n: \n1}") }
      checkResult("""
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
              @Language("JSON") String a = "{\"bca\"\n" +
                      ": \n" +
                      "1}";
            }
          }
      """.trimIndent(), true)
      assertEquals("{\"bca\"\n: \n1}", fragmentFile.text)
      fragmentFile.edit { deleteString(0, textLength) }
      checkResult("""
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
              @Language("JSON") String a = "";
            }
          }
      """.trimIndent(), true)
    }

  }

  @Test
  fun `test complex insert-commit-broken-reformat`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {

      configureByText("classA.java", """
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
              @Language("JSON")
              String a = "{\n" +
                  "  \"field1\": 1,\n" +
                  "  \"innerMap1" +
                  "\": {\n" +
                  "    " +
                  "\"field2\": 1,\n" +
                  "  " +
                  "  \"field3\": 3<caret>\n" +
                  "  " +
                  "}\n" +
                  "}";
            }
          }
      """.trimIndent())

      val quickEditHandler = QuickEditAction().invokeImpl(project, injectionTestFixture.topLevelEditor, injectionTestFixture.topLevelFile)
      val fragmentFile = quickEditHandler.newFile
      assertEquals("{\n" +
                            "  \"field1\": 1,\n" +
                            "  \"innerMap1\": {\n" +
                            "    \"field2\": 1,\n" +
                            "    \"field3\": 3\n" +
                            "  }\n" +
                            "}",
                            fragmentFile.text)
      fragmentFile.edit("insert json") {
        val pos = text.indexAfter("\"field3\": 3")
        replaceString(pos - 1, pos, "\"brokenInnerMap\": {\n" +
                                    "    \"broken1\": 1,\n" +
                                    "    \"broken2\": 2,\n" +
                                    "    \"broken3\": 3\n" +
                                    "  }")
      }

      PsiDocumentManager.getInstance(project).commitAllDocuments()

      fragmentFile.edit("reformat") {
        CodeStyleManager.getInstance(psiManager).reformatRange(
          fragmentFile, 0, fragmentFile.textLength, false)
      }

      checkResult("""
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
              @Language("JSON")
              String a = "{\n" +
                  "  \"field1\": 1,\n" +
                  "  \"innerMap1" +
                  "\": {\n" +
                  "    " +
                  "\"field2\": 1,\n" +
                  "  " +
                      "  \"field3\": \"brokenInnerMap\"\n" +
                      "    :\n" +
                      "    {\n" +
                      "      \"broken1\": 1,\n" +
                      "      \"broken2\": 2,\n" +
                      "      \"broken3\": 3\n" +
                      "    }\n" +
                  "  " +
                  "}\n" +
                  "}";
            }
          }
      """.trimIndent(), true)

      assertEquals("""
          {
            "field1": 1,
            "innerMap1": {
              "field2": 1,
              "field3": "brokenInnerMap"
              :
              {
                "broken1": 1,
                "broken2": 2,
                "broken3": 3
              }
            }
          }
      """.trimIndent(), fragmentFile.text)

    }

  }

  @Test
  fun `test indented update`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    myFixture.configureByText("Test.java", """
      import org.intellij.lang.annotations.*;

      class Hello {
        void test() {
          createClass(""${'"'}
                      class Foo {
                        static void foo(int a) {}<caret>
                        static void foo(int a, int b) {}
                      }""${'"'});
       }
        
          private static void createClass(@Language("JAVA") String text){};
    }""".trimIndent())
    val originalEditor = injectionTestFixture.topLevelEditor

    val quickEditHandler = QuickEditAction().invokeImpl(project, injectionTestFixture.topLevelEditor, injectionTestFixture.topLevelFile)
    val fragmentFile = quickEditHandler.newFile
    assertEquals("""
      class Foo {
        static void foo(int a) {}
        static void foo(int a, int b) {}
      }
      """.trimIndent(), fragmentFile.text)

    myFixture.openFileInEditor(fragmentFile.virtualFile)

    myFixture.editor.caretModel.moveToOffset(fragmentFile.text.indexAfter("foo(int a) {}"))
    myFixture.type("\n\n\n")

    assertEquals("""
      class Foo {
        static void foo(int a) {}



        static void foo(int a, int b) {}
      }
      """.trimIndent(), myFixture.editor.document.text.replace(Regex("[ \t]+\n"), "\n"))

    assertEquals("""
          import org.intellij.lang.annotations.*;
        
          class Hello {
            void test() {
              createClass(""${'"'}
                          
                      class Foo {
                            static void foo(int a) {}
                          
                          
                          
                            static void foo(int a, int b) {}
                          }""${'"'});
           }
            
              private static void createClass(@Language("JAVA") String text){};
        }""".trimIndent(), originalEditor.document.text)
  }

  @Test
  fun `test suffix-prefix-edit-reformat`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {

      configureByText("classA.java", """
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
                @Language(value = "JSON", prefix = "{\n", suffix = "\n}\n}")
                String a =
                    "  \"field1\": 1,\n<caret>" +
                        "  \"container\": {\n" +
                        "    \"innerField\": 2";
            }
          }
      """.trimIndent())

      val quickEditHandler = QuickEditAction().invokeImpl(project, injectionTestFixture.topLevelEditor, injectionTestFixture.topLevelFile)
      val fragmentFile = quickEditHandler.newFile
      assertEquals("""
        {
          "field1": 1,
          "container": {
            "innerField": 2
        }
        }
      """.trimIndent(), fragmentFile.text)

      openFileInEditor(fragmentFile.virtualFile)

      editor.caretModel.moveToOffset(fragmentFile.text.indexAfter("\"innerField\": 2"))
      type("\n\"anotherInnerField\": 3")
      PsiDocumentManager.getInstance(project).commitAllDocuments()

      assertEquals("""
        {
          "field1": 1,
          "container": {
            "innerField": 2,
            "anotherInnerField": 3
        }
        }
      """.trimIndent(), fragmentFile.text)

      fragmentFile.edit("reformat") {
        CodeStyleManager.getInstance(psiManager).reformatRange(
          fragmentFile, 0, fragmentFile.textLength, false)
      }

      checkResult("classA.java", """
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
                @Language(value = "JSON", prefix = "{\n", suffix = "\n}\n}")
                String a =
                    "  \"field1\": 1,\n" +
                        "  \"container\": {\n" +
                            "    \"innerField\": 2,\n" +
                            "    \"anotherInnerField\": 3";
            }
          }
      """.trimIndent(), true)
      assertEquals("""
        {
          "field1": 1,
          "container": {
            "innerField": 2,
            "anotherInnerField": 3
          }
        }
      """.trimIndent(), fragmentFile.text)

    }

  }

  @Test
  fun `test text block trim indent`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      configureByText("classA.java", """
        import org.intellij.lang.annotations.Language;
        
        class A {
          @Language("HTML")
          String s = ""${'"'}
          <html>
            <body>
              <h1>title</h1>
              <p>
                this is a test.<caret>
              </p>
            </body>
          </html>""${'"'};
        }
      """.trimIndent())

      val quickEditHandler = QuickEditAction().invokeImpl(project, injectionTestFixture.topLevelEditor, injectionTestFixture.topLevelFile)
      val fragmentFile = quickEditHandler.newFile
      assertEquals(
        """|<html>
           |  <body>
           |    <h1>title</h1>
           |    <p>
           |      this is a test.
           |    </p>
           |  </body>
           |</html>""".trimMargin(), fragmentFile.text)
    }
  }

  @Test
  fun `test text block tab in fragment editor`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      configureByText("classA.java", """
        import org.intellij.lang.annotations.Language;
        
        class A {
          @Language("HTML")
          String s = ""${'"'}
                  <html>
                  <caret><p></p>
                  </html>
                  ""${'"'};
        }
      """.trimIndent())

      val fe = injectionTestFixture.openInFragmentEditor()
      fe.performEditorAction(IdeActions.ACTION_EDITOR_SELECT_WORD_AT_CARET)
      fe.performEditorAction(IdeActions.ACTION_EDITOR_INDENT_SELECTION)
      PsiDocumentManager.getInstance(project).commitAllDocuments()
      assertEquals("""
           |<html>
           |    <p></p>
           |</html>
           |""".trimMargin(), fe.file.text)
      myFixture.checkResult("""
        |import org.intellij.lang.annotations.Language;
        |
        |class A {
        |  @Language("HTML")
        |  String s = ""${'"'}
        |          <html>
        |              <p></p>
        |          </html>
        |          ""${'"'};
        |}
      """.trimMargin())
    }
  }

  @Test
  fun `test resolve scope of fragment-editor file copy`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      configureByText("classA.java", """
          import org.intellij.lang.annotations.Language;

          class A {
            @Language("JSON")
            String a = "{\"field\"<caret>: 1}";
          }
      """.trimIndent())

      val quickEditHandler = QuickEditAction().invokeImpl(project, injectionTestFixture.topLevelEditor, injectionTestFixture.topLevelFile)
      // completion works on a copy of the fragment file, which has no context and whose virtual and PSI originals diverge
      val fragmentFileCopy = quickEditHandler.newFile.copy() as PsiFile
      val leaf = fragmentFileCopy.findElementAt(fragmentFileCopy.text.indexOf("field"))!!

      assertNothingLogged {
        val scope = ResolveScopeManager.getElementResolveScope(leaf)
        assertTrue(scope.contains(fragmentFileCopy.viewProvider.virtualFile))
      }
    }
  }

  @Test
  fun `test delete-commit-delete`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {

      configureByText("classA.java", """
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
              @Language("JSON")
              String a = "{\n" +
                  "  \"field1\": 1,\n" +
                  "  \"container\"<caret>: {\n" +
                  "    \"innerField\": 2\n" +
                  "  }\n" +
                  "}";
            }
          }
      """.trimIndent())

      val quickEditHandler = QuickEditAction().invokeImpl(project, injectionTestFixture.topLevelEditor, injectionTestFixture.topLevelFile)
      val fragmentFile = quickEditHandler.newFile
      assertEquals("""
          {
            "field1": 1,
            "container": {
              "innerField": 2
            }
          }
      """.trimIndent(), fragmentFile.text)
      fragmentFile.edit("delete json") {
        findAndDelete("  \"container\": {\n    \"innerField\": 2\n  }")
      }

      PsiDocumentManager.getInstance(project).commitAllDocuments()

      fragmentFile.edit("delete again") {
        val pos = text.indexAfter("1,\n")
        deleteString(pos - 1, pos)
      }

      checkResult("""
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
              @Language("JSON")
              String a = "{\n" +
                      "  \"field1\": 1,\n" +
                      "}";
            }
          }
      """.trimIndent(), true)
      assertEquals("""
          {
            "field1": 1,
          }
      """.trimIndent(), fragmentFile.text)

    }

  }

  @Test
  fun `test delete empty line`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {

      configureByText("classA.java", """
          class A {
            void foo() {
              String a = "<html>line\n<caret>" +
                      "\n" +
                      "finalLine</html>";
            }
          }
      """.trimIndent())

      val fragmentFile = injectAndOpenInFragmentEditor("HTML")
      assertEquals("<html>line\n\nfinalLine</html>", fragmentFile.text)

      fragmentFile.edit {
        findAndDelete("\n")
      }
      checkResult("""
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
              @Language("HTML") String a = "<html>line\n" +
                      "finalLine</html>";
            }
          }
      """.trimIndent())
      fragmentFile.edit {
        findAndDelete("\n")
      }
      checkResult("""
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
              @Language("HTML") String a = "<html>line" +
                      "finalLine</html>";
            }
          }
      """.trimIndent())
    }

  }

  @Test
  fun `test type new lines in fe then delete`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {

      val hostFile = configureByText("classA.java", """
          class A {
            void foo() {
              String a = "<html></html><caret>";
            }
          }
      """.trimIndent())

      val fragmentFile = injectAndOpenInFragmentEditor("HTML")
      assertEquals("<html></html>", fragmentFile.text)

      openFileInEditor(fragmentFile.virtualFile)
      assertHostIsReachable(hostFile, file)

      moveCaret(fragmentFile.text.length)
      type("\n")
      type("\n")

      checkResult("classA.java", """
        import org.intellij.lang.annotations.Language;
        
        class A {
          void foo() {
            @Language("HTML") String a = "<html></html>\n" +
                    "\n";
          }
        }
      """.trimIndent(), true)
      assertHostIsReachable(hostFile, file)

      type("\b")
      type("\b")

      checkResult("classA.java", """
        import org.intellij.lang.annotations.Language;
        
        class A {
          void foo() {
            @Language("HTML") String a = "<html></html>";
          }
        }
      """.trimIndent(), true)
      assertHostIsReachable(hostFile, file)
    }

  }

  private fun assertHostIsReachable(hostFile: PsiFile, injectedFile: PsiFile) {
    assertEquals(hostFile.virtualFile,
                 injectedFile.context?.containingFile?.virtualFile,
                 "host file should be reachable from the context")
  }

  @Test
  fun `test edit with guarded blocks`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {

      myFixture.configureByText("classA.java", """
          class A {
            void foo(String bodyText) {
              String headText = "someText1";
              String concatenation = "<html><head>" + headText + "</head><caret><body>" + bodyText + "</body></html>";
            }
          }
      """.trimIndent())

      val fragmentFile = injectAndOpenInFragmentEditor("HTML")
      assertEquals("<html><head>someText1</head><body>missingValue</body></html>", fragmentFile.text)

      fragmentFile.edit { insertString(text.indexOf("<body>"), "someInner") }
      checkResult("""
          import org.intellij.lang.annotations.Language;

          class A {
            void foo(String bodyText) {
              String headText = "someText1";
              @Language("HTML") String concatenation = "<html><head>" + headText + "</head>someInner<body>" + bodyText + "</body></html>";
            }
          }
      """.trimIndent(), true)

      fragmentFile.edit { insertString(text.indexOf("<body>") + "<body>".length, "\n") }
      checkResult("""
          import org.intellij.lang.annotations.Language;

          class A {
            void foo(String bodyText) {
              String headText = "someText1";
              @Language("HTML") String concatenation = "<html><head>" + headText + "</head>someInner<body>\n" + bodyText + "</body></html>";
            }
          }
      """.trimIndent())

    }

  }

  @Test
  fun `test edit guarded blocks ending`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {

      myFixture.configureByText("classA.java", """
          class A {
            void foo(String bodyText) {
              String bodyText = "someTextInBody";
              String concatenation = "<html><head></head><caret><body>" + end + "</body></html>";
            }
          }
      """.trimIndent())

      val fragmentFile = injectAndOpenInFragmentEditor("HTML")
      assertEquals("<html><head></head><body>missingValue</body></html>", fragmentFile.text)

      fragmentFile.edit { findAndDelete("</body></html>") }
      checkResult("""
        import org.intellij.lang.annotations.Language;

        class A {
          void foo(String bodyText) {
            String bodyText = "someTextInBody";
            @Language("HTML") String concatenation = "<html><head></head><body>" + end;
          }
        }
      """.trimIndent(), true)

      fragmentFile.edit { insertString(text.indexOf("<body>") + "<body>".length, "\n") }
      checkResult("""
          import org.intellij.lang.annotations.Language;

          class A {
            void foo(String bodyText) {
              String bodyText = "someTextInBody";
              @Language("HTML") String concatenation = "<html><head></head><body>\n" + end;
            }
          }
      """.trimIndent())

    }

  }

  @Test
  fun `test sequential add in fragment editor undo-repeat`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {

      val fileName = "classA.java"

      val initialText = """
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
               @Language("JSON")  String a = "{\n" +
                    "  \"begin\": true,\n" +
                    "  \"fieldstart\": -1,\n" +
                    "  \"end\": false\n" +
                    "}";
            }
          }
      """.trimIndent()

      val fiveFieldsFilled = """
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
               @Language("JSON")  String a = "{\n" +
                    "  \"begin\": true,\n" +
                       "  \"fieldstart\": -1,\n" +
                       "  \"field0\": 0,\n" +
                       "  \"field1\": 1,\n" +
                       "  \"field2\": 2,\n" +
                       "  \"field3\": 3,\n" +
                       "  \"field4\": 4,\n" +
                       "  \"end\": false\n" +
                    "}";
            }
          }
      """.trimIndent()

      configureByText(fileName, initialText)

      myFixture.editor.caretModel.moveToOffset(file.text.indexAfter("-1"))

      val quickEditHandler = QuickEditAction().invokeImpl(project, injectionTestFixture.topLevelEditor, injectionTestFixture.topLevelFile)
      val fragmentFile = quickEditHandler.newFile
      injectionTestFixture.assertInjectedLangAtCaret("JSON")

      openFileInEditor(fragmentFile.virtualFile)

      fun fillFields(num: Int) {
        var shift = fragmentFile.text.indexAfter("-1,\n")
        repeat(num) {
          quickEditHandler.newFile.edit("add field$it") {
            val s = "  \"field$it\": $it,\n"
            insertString(shift, s)
            shift += s.length
          }
        }
      }

      fillFields(5)
      PsiDocumentManager.getInstance(project).commitAllDocuments()
      checkResult(fileName, fiveFieldsFilled, true)

      repeat(5) {
        undo(editor)
      }
      checkResult(fileName, initialText, true)

      fillFields(5)
      PsiDocumentManager.getInstance(project).commitAllDocuments()
      checkResult(fileName, fiveFieldsFilled, true)

    }

  }

  @Test
  fun `test edit inner within multiple injections`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {

      InjectedLanguageManager.getInstance(project).registerMultiHostInjector(JsonMultiInjector(), testRootDisposable)

      configureByText("classA.java", """
          class A {
            void foo() {
               String injectjson = "{\n" +
                        "  \"html\": \"<html><caret></html>\"\n" +
                        "}";
            }
          }
      """.trimIndent())

      injectionTestFixture.getAllInjections().map { it.second }.distinct().let { allInjections ->
        assertThat(allInjections.map { it.text }).contains(
          "{\\n  \\\"html\\\": \\\"HTML\\\"\\n}",
          "<html></html>")
      }


      val quickEditHandler = QuickEditAction().invokeImpl(project, injectionTestFixture.topLevelEditor, injectionTestFixture.topLevelFile)
      val fragmentFile = quickEditHandler.newFile

      assertEquals("<html></html>", fragmentFile.text)

      fragmentFile.edit { insertString(text.indexOf("</html>"), " ") }
      checkResult("""
          class A {
            void foo() {
               String injectjson = "{\n" +
                       "  \"html\": \"<html> </html>\"\n" +
                        "}";
            }
          }
      """.trimIndent())
      fragmentFile.edit {
        val htmlBodyEnd = text.indexOf("</html>")
        deleteString(htmlBodyEnd - 1, htmlBodyEnd)
      }
      checkResult("""
          class A {
            void foo() {
               String injectjson = "{\n" +
                       "  \"html\": \"<html></html>\"\n" +
                        "}";
            }
          }
      """.trimIndent())
    }

  }

  @Test
  fun `test copy of physical single-root injection is nonphysical`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      configureByText("classA.java", """
          import org.intellij.lang.annotations.Language;

          class A {
            void foo() {
              @Language("JSON") String a = "{\"answer\": <caret>42}";
            }
          }
      """.trimIndent())

      val injectedFile = injectionTestFixture.getAllInjections().single().second
      val injectedViewProvider = injectedFile.viewProvider
      assertEquals("SingleRootInjectedFileViewProvider", injectedViewProvider.javaClass.simpleName)
      assertTrue(injectedViewProvider.correspondsToRealFile())

      val copy = injectedFile.copy() as PsiFile
      val copyViewProvider = copy.viewProvider

      assertEquals("SingleRootInjectedFileViewProvider", copyViewProvider.javaClass.simpleName)
      assertEquals(injectedFile.text, copy.text)
      assertFalse(copyViewProvider.correspondsToRealFile())
    }
  }

  @Test
  fun `test prefix change releases old injected editor`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    checkInjectionReplacedOnAffixChange { injector -> injector.prefix = "/* header */\n" }
  }

  @Test
  fun `test suffix change releases old injected editor`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    checkInjectionReplacedOnAffixChange { injector -> injector.suffix = "\n/* footer */" }
  }

  @Test
  fun `test unchanged prefix keeps injected file`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      val injector = AffixJsonInjector()
      injector.prefix = "/* header */\n"
      val hostFile = configureAffixHost(injector)
      val oldInjectedFile = findInjectedFileAtCaret(hostFile)

      type("2")
      PsiDocumentManager.getInstance(project).commitAllDocuments()

      assertSame(oldInjectedFile, findInjectedFileAtCaret(hostFile))
      assertTrue(oldInjectedFile.isValid)
    }
  }

  @Test
  fun `test replaced injected file stays valid until the next commit`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      val injector = AffixJsonInjector()
      val hostFile = configureAffixHost(injector)
      val oldInjectedFile = findInjectedFileAtCaret(hostFile)

      injector.prefix = "/* header */\n"
      type("2")
      PsiDocumentManager.getInstance(project).commitAllDocuments()

      runReadActionBlocking {
        assertTrue(oldInjectedFile.isValid)
        val oldDocumentWindow = InjectedLanguageUtil.getDocumentWindow(oldInjectedFile)!!
        // another read action can replace the injection while this reader still uses the old injected file
        assertNotSame(oldInjectedFile, findInjectedFileAtCaret(hostFile))
        assertTrue(oldInjectedFile.isValid)
        assertSame(oldDocumentWindow, PsiDocumentManager.getInstance(project).getDocument(oldInjectedFile))
      }

      type("3")
      PsiDocumentManager.getInstance(project).commitAllDocuments()

      assertFalse(oldInjectedFile.isValid)
    }
  }

  @Test
  fun `test cached injection result does not return replaced injected file`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      val injector = AffixJsonInjector()
      val hostFile = configureAffixHost(injector)
      val oldInjectedFile = findInjectedFileAtCaret(hostFile)

      runReadActionBlocking {
        // another reader replaces the injection, and the cached result of the host still points to the old injected file
        injector.prefix = "/* header */\n"
        val host = hostFile.findElementAt(editor.caretModel.offset)!!.parentOfType<PsiLiteralExpression>()!!
        val injectedManager = InjectedLanguageManager.getInstance(project) as InjectedLanguageManagerImpl
        val newInjectedFile = injectedManager.injectInPlaceForTest(hostFile, host)!!.single()
        assertNotSame(oldInjectedFile, newInjectedFile)
        assertTrue(oldInjectedFile.isValid)

        assertSame(newInjectedFile, findInjectedFileAtCaret(hostFile))
      }
    }
  }

  @Test
  fun `test commit of non-physical host clears replaced injected file`(): Unit = timeoutRunBlocking {
    val injector = AffixJsonInjector()
    InjectedLanguageManager.getInstance(project).registerMultiHostInjector(injector, myFixture.testRootDisposable)
    val originalFile = withContext(Dispatchers.EDT) { myFixture.configureByText("classA.java", AFFIX_HOST_TEXT) }
    // a copy with no PSI events that no editor shows: one thread edits and commits it in a read action
    val hostFile = readAction { originalFile.copy() as PsiFile }
    val injectedManager = InjectedLanguageManager.getInstance(project) as InjectedLanguageManagerImpl
    runReadActionBlocking {
      val document = hostFile.viewProvider.document
      val offset = hostFile.text.indexOf("1")
      val oldInjectedFile = injectedManager.findInjectedElementAt(hostFile, offset)!!.containingFile
      // another lookup replaces the injection
      injector.prefix = "/* header */\n"
      val host = hostFile.findElementAt(offset)!!.parentOfType<PsiLiteralExpression>()!!
      assertNotSame(oldInjectedFile, injectedManager.injectInPlaceForTest(hostFile, host)!!.single())
      assertTrue(oldInjectedFile.isValid)
      assertFalse(hostFile.viewProvider.isEventSystemEnabled)

      document.insertString(offset, "2")
      assertFalse(ApplicationManager.getApplication().isWriteAccessAllowed)
      PsiDocumentManager.getInstance(project).commitDocument(document)
      assertEquals(document.text, hostFile.text)

      assertFalse(oldInjectedFile.isValid)
    }
  }

  @Test
  fun `test commit without write access keeps replaced injected file of non-physical host in editor`() {
    checkCommitWithoutWriteAccessKeepsReplacedInjectedFileOfHostInEditor(threadingAssertionEnabled = true)
  }

  @Test
  fun `test commit without write access keeps replaced injected file of non-physical host in editor without threading assertion`() {
    Registry.get("psi.assert.wl.for.exposed.light.files").setValue(false, myFixture.testRootDisposable)
    checkCommitWithoutWriteAccessKeepsReplacedInjectedFileOfHostInEditor(threadingAssertionEnabled = false)
  }

  private fun checkCommitWithoutWriteAccessKeepsReplacedInjectedFileOfHostInEditor(threadingAssertionEnabled: Boolean): Unit = timeoutRunBlocking {
    val injector = AffixJsonInjector()
    InjectedLanguageManager.getInstance(project).registerMultiHostInjector(injector, myFixture.testRootDisposable)
    val originalFile = withContext(Dispatchers.EDT) { myFixture.configureByText("classA.java", AFFIX_HOST_TEXT) }
    val hostFile = readAction { originalFile.copy() as PsiFile }
    // an editor shows the copy, so other threads can read it
    FileThreadingContracts.markLightFileRequiresApplicationLockOnModification(
      assertInstanceOf(LightVirtualFile::class.java, hostFile.viewProvider.virtualFile))
    val injectedManager = InjectedLanguageManager.getInstance(project) as InjectedLanguageManagerImpl
    val document = hostFile.viewProvider.document
    val offset = hostFile.text.indexOf("1")
    val oldInjectedFile = runReadActionBlocking {
      val oldInjectedFile = injectedManager.findInjectedElementAt(hostFile, offset)!!.containingFile
      // another lookup replaces the injection
      injector.prefix = "/* header */\n"
      val host = hostFile.findElementAt(offset)!!.parentOfType<PsiLiteralExpression>()!!
      assertNotSame(oldInjectedFile, injectedManager.injectInPlaceForTest(hostFile, host)!!.single())
      assertFalse(hostFile.viewProvider.isEventSystemEnabled)
      oldInjectedFile
    }

    val loggedErrors = ArrayList<String>()
    LoggedErrorProcessor.executeWith<RuntimeException>(object : LoggedErrorProcessor() {
      override fun processError(category: String, message: String, details: Array<String?>, t: Throwable?): Set<Action> {
        loggedErrors.add(message)
        return Action.NONE
      }
    }) {
      runReadActionBlocking {
        document.insertString(offset, "2")
        assertFalse(ApplicationManager.getApplication().isWriteAccessAllowed)
        PsiDocumentManager.getInstance(project).commitDocument(document)
      }
    }
    assertEquals(threadingAssertionEnabled, loggedErrors.any { it.contains("Threading assertion") }) { "logged errors: $loggedErrors" }
    // another reader can still use the replaced injected file
    runReadActionBlocking { assertTrue(oldInjectedFile.isValid) }

    withContext(Dispatchers.EDT) {
      ApplicationManager.getApplication().runWriteAction {
        document.insertString(offset, "3")
        PsiDocumentManager.getInstance(project).commitDocument(document)
      }
    }
    runReadActionBlocking { assertFalse(oldInjectedFile.isValid) }
  }

  @Test
  fun `test host file does not keep unused replaced injected file`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      val injector = AffixJsonInjector()
      val hostFile = configureAffixHost(injector)
      val oldViewProvider = findInjectedFileAtCaret(hostFile).viewProvider

      injector.prefix = "/* header */\n"
      type("2")
      PsiDocumentManager.getInstance(project).commitAllDocuments()
      assertNotSame(oldViewProvider, findInjectedFileAtCaret(hostFile).viewProvider)

      LeakHunter.checkLeak(hostFile, oldViewProvider.javaClass) { it === oldViewProvider }
    }
  }

  @Test
  fun `test dropped injection cache keeps no stale injected file`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      val injector = AffixJsonInjector()
      val hostFile = configureAffixHost(injector)
      val hostEditor = editor
      val oldInjectedFile = findInjectedFileAtCaret(hostFile)
      val oldDocumentWindow = InjectedLanguageUtil.getDocumentWindow(oldInjectedFile)!!
      val oldEditorWindow = InjectedLanguageUtil.getInjectedEditorForInjectedFile(hostEditor, oldInjectedFile) as EditorWindow
      // the listener is registered on the host editor, so it keeps the editor window reachable until the editor window is disposed
      oldEditorWindow.caretModel.addCaretListener(object : CaretListener {})

      // Inspect Code and a change of the highlighting level drop the injection cache of an open file
      InjectedLanguageManager.getInstance(project).dropFileCaches(hostFile)
      type("2")
      PsiDocumentManager.getInstance(project).commitAllDocuments()

      if (oldInjectedFile.isValid) {
        assertEquals(oldDocumentWindow.text, oldInjectedFile.text, "a valid injected file must match its window after the commit")
      }

      val currentInjectedFile = findInjectedFileAtCaret(hostFile)
      type("3")
      PsiDocumentManager.getInstance(project).commitAllDocuments()

      assertTrue(currentInjectedFile === oldInjectedFile || !oldInjectedFile.isValid, "the old injected file must not stay valid next to the new one")
      assertTrue(currentInjectedFile === oldInjectedFile || !oldEditorWindow.isValid, "the editor window of the old window must be disposed")
    }
  }

  @Test
  fun `test injection of other language at same range clears old injected file`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      val injector = AffixJsonInjector()
      val hostFile = configureAffixHost(injector)
      val hostEditor = editor
      val oldInjectedFile = findInjectedFileAtCaret(hostFile)
      val oldViewProvider = oldInjectedFile.viewProvider
      val oldEditorWindow = InjectedLanguageUtil.getInjectedEditorForInjectedFile(hostEditor, oldInjectedFile) as EditorWindow
      // the listener is registered on the host editor, so it keeps the editor window reachable until the editor window is disposed
      oldEditorWindow.caretModel.addCaretListener(object : CaretListener {})

      runReadActionBlocking {
        // the injected language changes, and the host ranges stay the same
        injector.languageId = "TEXT"
        val host = hostFile.findElementAt(hostEditor.caretModel.offset)!!.parentOfType<PsiLiteralExpression>()!!
        val injectedManager = InjectedLanguageManager.getInstance(project) as InjectedLanguageManagerImpl
        val newInjectedFile = injectedManager.injectInPlaceForTest(hostFile, host)!!.single()
        assertNotSame(oldInjectedFile, newInjectedFile)
        assertEquals("TEXT", newInjectedFile.language.id)
        // another reader can still use the old injected file
        assertTrue(oldInjectedFile.isValid)
      }

      type("2")
      PsiDocumentManager.getInstance(project).commitAllDocuments()

      assertFalse(oldInjectedFile.isValid)
      assertFalse(oldEditorWindow.isValid)
      LeakHunter.checkLeak(hostEditor, oldViewProvider.javaClass) { it === oldViewProvider }
    }
  }

  @Test
  fun `test cleanup clears replaced injected file of unchanged host`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      val injector = AffixJsonInjector()
      val hostFile = configureAffixHost(injector)
      val hostEditor = editor
      val oldInjectedFile = findInjectedFileAtCaret(hostFile)
      val oldViewProvider = oldInjectedFile.viewProvider
      val oldEditorWindow = InjectedLanguageUtil.getInjectedEditorForInjectedFile(hostEditor, oldInjectedFile) as EditorWindow
      // the listener is registered on the host editor, so it keeps the editor window reachable until the editor window is disposed
      oldEditorWindow.caretModel.addCaretListener(object : CaretListener {})

      runReadActionBlocking {
        // a change of outside state, such as an IntelliLang setting, replaces the injection, and the host gets no commit
        injector.prefix = "/* header */\n"
        val host = hostFile.findElementAt(hostEditor.caretModel.offset)!!.parentOfType<PsiLiteralExpression>()!!
        val injectedManager = InjectedLanguageManager.getInstance(project) as InjectedLanguageManagerImpl
        assertNotSame(oldInjectedFile, injectedManager.injectInPlaceForTest(hostFile, host)!!.single())
        assertTrue(oldInjectedFile.isValid)
      }

      project.service<ReplacedInjectedWindowCleanup>().wakeUp()
      withTimeout(10.seconds) {
        while (oldInjectedFile.isValid) delay(10.milliseconds)
      }

      assertFalse(oldEditorWindow.isValid)
      LeakHunter.checkLeak(hostEditor, oldViewProvider.javaClass) { it === oldViewProvider }
    }
  }

  @Test
  fun `test invalid injected file with valid window gets host editor`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      val hostFile = configureAffixHost(AffixJsonInjector())
      val hostEditor = editor
      val oldInjectedFile = findInjectedFileAtCaret(hostFile)
      val virtualFile = oldInjectedFile.viewProvider.virtualFile as VirtualFileWindowImpl
      val documentWindow = virtualFile.documentWindow

      ApplicationManager.getApplication().runWriteAction {
        // a new view provider of the same window makes the old injected file invalid, and the window stays valid
        val psiManager = PsiManagerEx.getInstanceEx(project)
        @Suppress("DEPRECATION")
        val newViewProvider = InjectedFileViewProvider.create(psiManager, virtualFile, documentWindow, oldInjectedFile.language)
        psiManager.fileManager.setViewProvider(virtualFile, newViewProvider)
      }

      runReadActionBlocking {
        assertFalse(oldInjectedFile.isValid)
        assertTrue(documentWindow.isValid)
        assertSame(hostEditor, InjectedLanguageUtil.getInjectedEditorForInjectedFile(hostEditor, oldInjectedFile))
      }
    }
  }

  @Test
  fun `edit that ends a host literal earlier keeps no stale injected file`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      val hostFile = configureAffixHost(AffixJsonInjector())
      findInjectedFileAtCaret(hostFile)

      // the delete turns `\"a\"` into `\""`, so the literal ends after `{\"`, and the window range reaches past it
      val start = hostFile.text.indexOf("a\\")
      WriteCommandAction.runWriteCommandAction(project) { editor.document.deleteString(start, start + 2) }
      PsiDocumentManager.getInstance(project).commitAllDocuments()

      runReadActionBlocking {
        val documentManager = PsiDocumentManager.getInstance(project)
        for (window in InjectedLanguageManager.getInstance(project).getCachedInjectedDocumentsInRange(hostFile, hostFile.textRange)) {
          val injectedFile = documentManager.getCachedPsiFile(window) ?: continue
          if (injectedFile.isValid) {
            assertEquals(window.text, injectedFile.node.text, "a cached window must not keep an injected file with a stale tree")
          }
        }
      }
    }
  }

  @Test
  fun `injector that returns nothing on the EDT keeps its window and the injected editor gets a typed bracket`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) { checkEdtLookupKeepsWindow(silentOnEdt = true) }

  @Test
  fun `injector that answers on each thread keeps its window and the injected editor gets a typed bracket`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) { checkEdtLookupKeepsWindow(silentOnEdt = false) }

  private suspend fun checkEdtLookupKeepsWindow(silentOnEdt: Boolean) {
    with(myFixture) {
      val injector = AffixJsonInjector()
      injector.silentOnEdt = silentOnEdt
      // the text has no caret marker, so no lookup on the EDT caches an empty result at the literal before the background lookup
      val hostFile = configureAffixHost(injector, "class A {\n  String s = \"[1]\";\n}")
      editor.caretModel.moveToOffset(hostFile.text.indexOf("]"))

      // the highlighting creates the window on a background thread
      val documentWindow = withContext(Dispatchers.Default) {
        readAction { InjectedLanguageUtil.getDocumentWindow(findInjectedFileAtCaret(hostFile))!! }
      }

      // the user types a bracket before the highlighting runs again
      type("2")
      PsiDocumentManager.getInstance(project).commitAllDocuments()
      type("[")
      assertEquals("class A {\n  String s = \"[12[]]\";\n}", editor.document.text, "only the injected editor inserts the closing bracket")

      PsiDocumentManager.getInstance(project).commitAllDocuments()
      val injectedManager = InjectedLanguageManager.getInstance(project)
      assertEquals(silentOnEdt, injectedManager.findInjectedElementAt(hostFile, editor.caretModel.offset) == null,
                   "only the silent injector gives an empty lookup on the EDT")
      val cachedWindows = injectedManager.getCachedInjectedDocumentsInRange(hostFile, hostFile.textRange)
      assertTrue(cachedWindows.any { it === documentWindow }, "the lookup on the EDT must keep the cached window")
      assertTrue(documentWindow.isValid)
    }
  }

  @Test
  fun `commit replaces the window of an injection that the injector no longer makes`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      val injector = AffixJsonInjector()
      val hostFile = configureAffixHost(injector)
      val documentWindow = InjectedLanguageUtil.getDocumentWindow(findInjectedFileAtCaret(hostFile))!!

      injector.enabled = false
      typeAndAwaitCheck("2")
      assertFalse(isCachedWindow(hostFile, documentWindow), "the check must remove the window that no injector makes")

      type("3")
      PsiDocumentManager.getInstance(project).commitAllDocuments()
      assertFalse(documentWindow.isValid)
    }
  }

  @Test
  fun `commit replaces the ended window of a host that keeps another injection`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      InjectedLanguageManager.getInstance(project).registerMultiHostInjector(BracesJsonInjector(), testRootDisposable)
      val hostFile = configureByText("classA.java", "class A {\n  String s = \"{1} {2}\";\n}")
      val windows = listOf("1", "2").map {
        editor.caretModel.moveToOffset(hostFile.text.indexOf(it))
        InjectedLanguageUtil.getDocumentWindow(findInjectedFileAtCaret(hostFile))!!
      }

      typeAndAwaitCheck("x")
      assertTrue(isCachedWindow(hostFile, windows[0]), "the injector still makes the first window")
      assertFalse(isCachedWindow(hostFile, windows[1]), "the injector no longer makes the second window")
    }
  }

  @Test
  fun `check runs again after an injector throws a cancellation`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      val injector = AffixJsonInjector()
      val hostFile = configureAffixHost(injector)
      val documentWindow = InjectedLanguageUtil.getDocumentWindow(findInjectedFileAtCaret(hostFile))!!

      injector.canceled = true
      var errors = 0
      val errorProcessor = object : LoggedErrorProcessor() {
        override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
          errors++
          return Action.NONE
        }
      }
      LoggedErrorProcessor.executeWith(errorProcessor).use { typeAndAwaitCheck("2") }
      assertEquals(1, errors)
      assertTrue(isCachedWindow(hostFile, documentWindow))

      injector.canceled = false
      injector.enabled = false
      typeAndAwaitCheck("3")
      assertFalse(isCachedWindow(hostFile, documentWindow))
    }
  }

  @Test
  fun `commit keeps the window that an injector of another host makes`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      InjectedLanguageManager.getInstance(project).registerMultiHostInjector(TwoFieldsJsonInjector(), testRootDisposable)
      val hostFile = configureByText("classA.java", """
        class A {
          String first = "[1,";
          String second = "2]";
        }
      """.trimIndent())
      editor.caretModel.moveToOffset(hostFile.text.indexOf("2"))
      val documentWindow = InjectedLanguageUtil.getDocumentWindow(findInjectedFileAtCaret(hostFile))!!
      assertEquals("[1,2]", documentWindow.text)
      editor.caretModel.moveToOffset(hostFile.text.indexOf("1"))

      // no injector runs for the first literal or its parents
      typeAndAwaitCheck("3")
      assertEquals("[31,2]", documentWindow.text)
      assertTrue(isCachedWindow(hostFile, documentWindow), "the check must ask the injector of the last host")
    }
  }

  @Test
  fun `commit keeps the window that an injector of a parent makes`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      InjectedLanguageManager.getInstance(project).registerMultiHostInjector(FieldJsonInjector(), testRootDisposable)
      val hostFile = configureByText("classA.java", AFFIX_HOST_TEXT)
      editor.caretModel.moveToOffset(hostFile.text.indexOf("1"))
      val documentWindow = InjectedLanguageUtil.getDocumentWindow(findInjectedFileAtCaret(hostFile))!!

      typeAndAwaitCheck("2")
      assertTrue(isCachedWindow(hostFile, documentWindow), "the check must ask the injectors of the parents")
    }
  }

  @Test
  fun `commit keeps the window after a lookup on the EDT with no result`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      val injector = AffixJsonInjector()
      val hostFile = configureAffixHost(injector)
      val documentWindow = InjectedLanguageUtil.getDocumentWindow(findInjectedFileAtCaret(hostFile))!!
      injector.silentOnEdt = true

      // the write action stops the check, so the lookup caches its empty result first
      WriteCommandAction.runWriteCommandAction(project) {
        editor.document.insertString(editor.caretModel.offset, "2")
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        assertNull(InjectedLanguageManager.getInstance(project).findInjectedElementAt(hostFile, editor.caretModel.offset))
      }
      project.service<EndedInjectionCheck>().awaitChecks()
      assertTrue(isCachedWindow(hostFile, documentWindow), "the check must not use the empty result of the EDT")
    }
  }

  @Test
  fun `check uses the result of a lookup right after the commit`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      val injector = AffixJsonInjector()
      val hostFile = configureAffixHost(injector)
      findInjectedFileAtCaret(hostFile)
      WriteCommandAction.runWriteCommandAction(project) { editor.document.insertString(editor.caretModel.offset, "2") }

      injector.calls.set(0)
      PsiDocumentManager.getInstance(project).commitAllDocuments()
      // gives a check that does not wait for the end of this EDT event the time to run
      Thread.sleep(300)
      assertEquals(0, injector.calls.get(), "the check must wait for the end of the EDT event of the commit")

      findInjectedFileAtCaret(hostFile)
      project.service<EndedInjectionCheck>().awaitChecks()
      assertEquals(1, injector.calls.get(), "the check must use the cached result of the lookup")
    }
  }

  @Test
  fun `commit in dumb mode keeps the window of an injector that is not dumb-aware`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    with(myFixture) {
      val hostFile = configureAffixHost(AffixJsonInjector())
      val documentWindow = InjectedLanguageUtil.getDocumentWindow(findInjectedFileAtCaret(hostFile))!!

      val dumbTask = DumbModeTestUtils.startEternalDumbModeTask(project)
      try {
        type("2")
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        // gives a check that does not wait for smart mode the time to run
        delay(300.milliseconds)
        assertTrue(isCachedWindow(hostFile, documentWindow), "the check must wait for smart mode")
      }
      finally {
        DumbModeTestUtils.endEternalDumbModeTaskAndWaitForSmartMode(project, dumbTask)
      }
      project.service<EndedInjectionCheck>().awaitChecks()
      assertTrue(isCachedWindow(hostFile, documentWindow), "the check in smart mode must keep the window")
    }
  }

  private suspend fun typeAndAwaitCheck(text: String) {
    myFixture.type(text)
    PsiDocumentManager.getInstance(myFixture.project).commitAllDocuments()
    myFixture.project.service<EndedInjectionCheck>().awaitChecks()
  }

  private fun isCachedWindow(hostFile: PsiFile, documentWindow: DocumentWindow): Boolean =
    InjectedLanguageManagerImpl.getCachedInjectedDocumentsForTest(hostFile).any { it === documentWindow }

  private fun checkInjectionReplacedOnAffixChange(changeAffix: (AffixJsonInjector) -> Unit) {
    with(myFixture) {
      val injector = AffixJsonInjector()
      val hostFile = configureAffixHost(injector)
      val hostEditor = editor

      val oldInjectedFile = findInjectedFileAtCaret(hostFile)
      val oldViewProvider = oldInjectedFile.viewProvider
      val oldDocumentWindow = InjectedLanguageUtil.getDocumentWindow(oldInjectedFile)!!
      val oldEditorWindow = InjectedLanguageUtil.getInjectedEditorForInjectedFile(hostEditor, oldInjectedFile) as EditorWindow
      // the listener is registered on the host editor, so it keeps the editor window reachable until the editor window is disposed
      oldEditorWindow.caretModel.addCaretListener(object : CaretListener {})

      changeAffix(injector)
      type("2")
      PsiDocumentManager.getInstance(project).commitAllDocuments()

      val newInjectedFile = findInjectedFileAtCaret(hostFile)
      assertNotSame(oldDocumentWindow, InjectedLanguageUtil.getDocumentWindow(newInjectedFile))

      // the next commit invalidates the replaced window and disposes its editor window
      type("3")
      PsiDocumentManager.getInstance(project).commitAllDocuments()

      assertFalse(oldDocumentWindow.isValid)
      assertFalse(oldInjectedFile.isValid)
      assertFalse(oldEditorWindow.isValid)
      LeakHunter.checkLeak(hostEditor, oldViewProvider.javaClass) { it === oldViewProvider }
    }
  }

  private fun findInjectedFileAtCaret(hostFile: PsiFile): PsiFile =
    InjectedLanguageManager.getInstance(project).findInjectedElementAt(hostFile, myFixture.editor.caretModel.offset)!!.containingFile

  /**
   * Registers [injector], opens [text] in the editor, and puts the caret on `1` inside the injected JSON.
   */
  private fun configureAffixHost(injector: AffixJsonInjector, text: String = AFFIX_HOST_TEXT): PsiFile {
    InjectedLanguageManager.getInstance(project).registerMultiHostInjector(injector, myFixture.testRootDisposable)
    val hostFile = myFixture.configureByText("classA.java", text)
    myFixture.editor.caretModel.moveToOffset(hostFile.text.indexOf("1"))
    return hostFile
  }

  private fun injectAndOpenInFragmentEditor(language: String): PsiFile {
    with(myFixture) {
      StoringFixPresenter().apply {
        InjectLanguageAction.invokeImpl(project,
                                        myFixture.editor,
                                        myFixture.file,
                                        Injectable.fromLanguage(Language.findLanguageByID(language)),
                                        this
        )
      }.process()
      val quickEditHandler = QuickEditAction().invokeImpl(project, editor, file)
      return quickEditHandler.newFile
    }
  }

  private fun undo(editor: Editor) = runWithUndoManager(editor, UndoManager::undo)

  private fun redo(editor: Editor) = runWithUndoManager(editor, UndoManager::redo)

  private fun runWithUndoManager(editor: Editor, action: (UndoManager, TextEditor) -> Unit) {
    UIUtil.invokeAndWaitIfNeeded(Runnable {
      val oldTestDialog = TestDialogManager.setTestDialog(TestDialog.OK)
      try {
        val undoManager = UndoManager.getInstance(project)
        val textEditor = TextEditorProvider.getInstance().getTextEditor(editor)
        action(undoManager, textEditor)
      }
      finally {
        TestDialogManager.setTestDialog(oldTestDialog)
      }
    })
  }

  private fun PsiFile.edit(actionName: String = "change doc", groupId: Any = actionName, docFunction: Document.() -> Unit) {
    CommandProcessor.getInstance().executeCommand(project, {
      ApplicationManager.getApplication().runWriteAction {
        val manager = PsiDocumentManager.getInstance(project)
        val document = manager.getDocument(this) ?: throw AssertionError("document is null")
        document.docFunction()
      }
    }, actionName, groupId)
  }

  private fun commit() = PsiDocumentManager.getInstance(project).commitDocument(myFixture.editor.document)

  private fun moveCaret(shift: Int, columnShift: Int = 0) =
    myFixture.editor.caretModel.moveCaretRelatively(shift, columnShift, false, false, false)

  private fun Document.findAndDelete(substring: String) {
    val start = this.text.indexOf(substring)
    deleteString(start, start + substring.length)
  }

  private val injectionTestFixture: InjectionTestFixture get() = InjectionTestFixture(myFixture)

}

private fun String.indexAfter(string: String): Int {
  val r = indexOf(string)
  return if (r == -1) -1 else r + string.length
}

private val AFFIX_HOST_TEXT = """
  class A {
    String s = "{\"a\": 1}";
  }
""".trimIndent()

private class AffixJsonInjector : MultiHostInjector {
  var prefix: String = ""
  var suffix: String = ""
  var languageId: String = "JSON"
  var enabled: Boolean = true
  val calls: AtomicInteger = AtomicInteger()

  /** When true, the injector throws a cancellation on each thread other than the EDT. No write action causes it. */
  var canceled: Boolean = false

  /** When true, the injector returns no injection on the EDT and the JSON injection on each other thread. */
  var silentOnEdt: Boolean = false

  override fun getLanguagesToInject(registrar: MultiHostRegistrar, context: PsiElement) {
    calls.incrementAndGet()
    if (silentOnEdt && ApplicationManager.getApplication().isDispatchThread) return
    if (canceled && !ApplicationManager.getApplication().isDispatchThread) throw ProcessCanceledException()
    if (!enabled || context !is PsiLiteralExpression || context.value !is String) return
    registrar.startInjecting(Language.findLanguageByID(languageId)!!)
      .addPlace(prefix, suffix, context as PsiLanguageInjectionHost, ElementManipulators.getValueTextRange(context))
      .doneInjecting()
  }

  override fun elementsToInjectIn() = listOf(PsiLiteralExpression::class.java)
}

/** Injects JSON into the literals of all fields, but only when it runs for the literal of the last field. */
private class TwoFieldsJsonInjector : MultiHostInjector {
  override fun getLanguagesToInject(registrar: MultiHostRegistrar, context: PsiElement) {
    val literals = context.parentOfType<PsiClass>()?.fields?.map { it.initializer as PsiLiteralExpression } ?: return
    if (context !== literals.last()) return
    registrar.startInjecting(Language.findLanguageByID("JSON")!!)
    for (literal in literals) {
      registrar.addPlace(null, null, literal as PsiLanguageInjectionHost, ElementManipulators.getValueTextRange(literal))
    }
    registrar.doneInjecting()
  }

  override fun elementsToInjectIn() = listOf(PsiLiteralExpression::class.java)
}

/** Injects JSON into each number in braces of a literal. */
private class BracesJsonInjector : MultiHostInjector {
  override fun getLanguagesToInject(registrar: MultiHostRegistrar, context: PsiElement) {
    for (match in Regex("\\{(\\d+)}").findAll(context.text)) {
      val range = match.groups[1]!!.range
      registrar.startInjecting(Language.findLanguageByID("JSON")!!)
        .addPlace(null, null, context as PsiLanguageInjectionHost, TextRange(range.first, range.last + 1))
        .doneInjecting()
    }
  }

  override fun elementsToInjectIn() = listOf(PsiLiteralExpression::class.java)
}

/** Injects JSON into the literal of a field when it runs for the field. */
private class FieldJsonInjector : MultiHostInjector {
  override fun getLanguagesToInject(registrar: MultiHostRegistrar, context: PsiElement) {
    val literal = (context as? PsiField)?.initializer as? PsiLiteralExpression ?: return
    registrar.startInjecting(Language.findLanguageByID("JSON")!!)
      .addPlace(null, null, literal as PsiLanguageInjectionHost, ElementManipulators.getValueTextRange(literal))
      .doneInjecting()
  }

  override fun elementsToInjectIn() = listOf(PsiField::class.java)
}

private class JsonMultiInjector : MultiHostInjector {
  private val VAR_NAME = "injectjson"

  override fun getLanguagesToInject(registrar: MultiHostRegistrar, context: PsiElement) {
    val concatenationsFacade = UStringConcatenationsFacade.create(context)?.takeIf { it.uastOperands.any() } ?: return
    context.parentOfType<PsiVariable>()?.takeIf { it.name == VAR_NAME } ?: return

    val cssReg = """"html"\s*:\s*"(.*)"""".toRegex()
    val mhRegistrar = MultiHostRegistrarPlaceholderHelper(registrar)

    mhRegistrar.startInjecting(Language.findLanguageByID("JSON")!!)
    val cssInjections = SmartList<Pair<PsiLanguageInjectionHost, TextRange>>()
    for (host in concatenationsFacade.psiLanguageInjectionHosts) {
      val manipulator = ElementManipulators.getManipulator(host)
      val fullRange = manipulator.getRangeInElement(host)
      val escaper = host.createLiteralTextEscaper()

      val decoded: CharSequence = StringBuilder().apply { escaper.decode(fullRange, this) }
      val cssRanges = cssReg.find(decoded)?.groups?.get(1)?.range
        ?.let { TextRange.create(it.first, it.last + 1) }
        ?.let { cssRangeInDecoded ->
          listOf(TextRange.create(
            escaper.getOffsetInHost(cssRangeInDecoded.startOffset, fullRange),
            escaper.getOffsetInHost(cssRangeInDecoded.endOffset, fullRange)
          ))
        }.orEmpty()

      mhRegistrar.addHostPlaces(host, cssRanges.map { it to "HTML" })
      cssInjections.addAll(cssRanges.map { host to it })
    }

    mhRegistrar.doneInjecting()

    for ((host, cssRange) in cssInjections) {
      registrar.startInjecting(Language.findLanguageByID("HTML")!!)
      registrar.addPlace(null, null, host, cssRange)
      registrar.doneInjecting()
    }

  }

  override fun elementsToInjectIn() = listOf(PsiElement::class.java)

}
