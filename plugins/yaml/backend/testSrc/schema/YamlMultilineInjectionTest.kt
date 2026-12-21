// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml.schema

import com.intellij.codeInsight.intention.impl.QuickEditAction
import com.intellij.json.codeinsight.JsonStandardComplianceInspection
import com.intellij.lang.Language
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.impl.TrailingSpacesStripper
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageEditorUtil
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageUtil
import com.intellij.psi.injection.Injectable
import com.intellij.psi.util.parents
import com.intellij.testFramework.PerformanceUnitTest
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.executeSomeCoroutineTasksAndDispatchAllInvocationEvents
import com.intellij.testFramework.fixtures.InjectionTestFixture
import com.intellij.testFramework.fixtures.injectionForHost
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.tools.ide.metrics.benchmark.Benchmark
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.asSafely
import com.jetbrains.jsonSchema.JsonSchemaHighlightingTestFixture.Companion.registerJsonSchema
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import org.intellij.plugins.intelliLang.inject.InjectLanguageAction
import org.intellij.plugins.intelliLang.inject.UnInjectLanguageAction
import org.jetbrains.concurrency.collectResults
import org.jetbrains.concurrency.runAsync
import org.jetbrains.yaml.psi.impl.YAMLScalarImpl
import org.jetbrains.yaml.smart.YamlCoroutineScopeService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.function.Predicate

@TestApplication
@RegistryKey(key = "yaml.injection.async.indent", value = "false")
class YamlSyncMultilineInjectionTest : AbstractYamlMultilineInjectionTest()

@TestApplication
@RegistryKey(key = "yaml.injection.async.indent", value = "true")
class YamlAsyncMultilineInjectionTest : AbstractYamlMultilineInjectionTest()

abstract class AbstractYamlMultilineInjectionTest {
  companion object {
    @JvmStatic
    protected val projectFixture = sharedCodeInsightProjectFixture()
  }

  protected val myFixture by sharedCodeInsightFixture(projectFixture)
  private val project get() = myFixture.project

  private val myInjectionFixture: InjectionTestFixture
    get() = InjectionTestFixture(myFixture)

  @BeforeEach
  fun setUpSchema() {
    registerJsonSchema(myFixture, """
      {
        "properties": {
          "X": {
            "x-intellij-language-injection": "XML"
          },
          "myyaml": {
            "x-intellij-language-injection": "yaml"
          }
        }
      }
    """.trimIndent(), ".json", Predicate { true })

  }

  @Test
  fun testSeparateLinesQuotesXmlInjection(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
        X: "<html><caret>
             <body>boo</body>
           </html>"
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("XML")
      assertInjectedAndLiteralValue("<html>\n<body>boo</body>\n</html>")
    }
  }

  @Test
  fun testBashCommentInjection(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      # language=bash
      commands:
        - sudo rm -rf /
        - df -h
    """.trimIndent())

    readAction {
      myInjectionFixture.assertInjected(
        injectionForHost("sudo rm -rf /").hasLanguage("Shell Script"),
        injectionForHost("df -h").hasLanguage("Shell Script"),
      )
    }
  }


  @Test
  fun testFoldedXmlInjection(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
        X: >
          <html><caret>
               <body>boo</body>
          </html>
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("XML")
      assertInjectedAndLiteralValue("""
        |<html>
        |     <body>boo</body>
        |</html>""".trimMargin())
    }
  }

  @Test
  fun testBlockInjection(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
        X: |
          <html><caret>
               <body>boo</body>
          </html>
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("XML")
      assertInjectedAndLiteralValue("""
        |<html>
        |     <body>boo</body>
        |</html>""".trimMargin())

    }
  }

  @Test
  fun testEmptyLineDeleted(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      long:
        long:
          nest:
            #language=XML
            abc: |
              <html>
              <caret>
              </html>
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("XML")
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)
      PsiDocumentManager.getInstance(project).commitDocument(myFixture.getDocument(myFixture.file))
      myInjectionFixture.assertInjectedContent("<html>\n\n</html>")
      myFixture.checkResult("""
        long:
          long:
            nest:
              #language=XML
              abc: |
                <html>
              
                </html>
      """.trimIndent())
    }
  }


  @Test
  fun testYamlToYamlInjection(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
        myyaml: |
          ro<caret>ot:
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("yaml")
      assertInjectedAndLiteralValue("root:")
      myFixture.openFileInEditor(myInjectionFixture.topLevelFile.virtualFile)
      myFixture.editor.caretModel.run { moveToOffset(offset + 3) }
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      myFixture.checkResult("""
        |myyaml: |
        |  root:
        |    """.trimMargin())
    }
  }

  @Test
  fun testNewLineInInjectedXML(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      long:
        long:
          nest:
            #language=XML
            abc: |
              <xml><caret></xml>
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("XML")
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      waitForYamlCoroutines()
      myFixture.checkResult("""
        long:
          long:
            nest:
              #language=XML
              abc: |
                <xml>
                    <caret>
                </xml>
      """.trimIndent())
    }
  }

  private fun waitForYamlCoroutines() {
    var i = 0
    while (YamlCoroutineScopeService.getCoroutineScope(project).coroutineContext.job.children.any()) {
      executeSomeCoroutineTasksAndDispatchAllInvocationEvents(project)
      if (i++ >= 10_000)
        throw AssertionError("waitForYamlCoroutines took too long")
    }
  }

  @Test
  fun testNewLineInInjectedYamlCaretMoved(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      |myyaml: |
      |  boo:
      |    - 1
      |<caret>
      |    - 2
      |      
      |  """.trimMargin())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("yaml")
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      myFixture.checkResult("""
        |myyaml: |
        |  boo:
        |    - 1
        |
        |<caret>
        |    - 2
        |      
        |  """.trimMargin())
      myInjectionFixture.assertInjectedContent("boo:\n  - 1\n\n\n  - 2\n    \n")
    }
  }

  @Test
  fun testNewLineInInjectedXMLinNested(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      long:
        long:
          nest:
            #language=XML
            abc: |
                <xml1>
                    <xml2>
                        <xml3><caret></xml3>
                    </xml2>
                </xml1>
        
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("XML")
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      waitForYamlCoroutines()
      myFixture.checkResult("""
        long:
          long:
            nest:
              #language=XML
              abc: |
                  <xml1>
                      <xml2>
                          <xml3>
                              <caret>
                          </xml3>
                      </xml2>
                  </xml1>
                  
      """.trimIndent())
    }
  }

  @Test
  fun testTemporaryInjection(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      long:
        long:
          nest:
            abc: |
                <xml1>
                    <xml2>
                        <xml3><caret></xml3>
                    </xml2>
                </xml1>
        
    """.trimIndent())

    assertNotNull(myFixture.getAvailableIntention("Inject language or reference"))
    withContext(Dispatchers.EDT) {
      InjectLanguageAction.invokeImpl(project, myFixture.editor, myFixture.file, Injectable.fromLanguage(Language.findLanguageByID("XML")))
      myInjectionFixture.assertInjectedLangAtCaret("XML")
    }
    assertNotNull(myFixture.getAvailableIntention("Uninject language or reference"))
    withContext(Dispatchers.EDT) {
      UnInjectLanguageAction.invokeImpl(project, myFixture.editor, myFixture.file)
      myInjectionFixture.assertInjectedLangAtCaret(null)
    }
  }

  @Test
  fun testNewLineInPlainTextInjectedXMLinNested(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      long:
        long:
          nest:
            #language=XML
            abc:
              <xml1>
                  <xml2>
                      <xml3><caret></xml3>
                  </xml2>
              </xml1>
        
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("XML")
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      waitForYamlCoroutines()
      myFixture.checkResult("""
        long:
          long:
            nest:
              #language=XML
              abc:
                <xml1>
                    <xml2>
                        <xml3>
                            
                        </xml3>
                    </xml2>
                </xml1>
          
      """.trimIndent())
    }
  }

  @Test
  fun testNewLineInInjectedXMLinNestedAndUndoInMultithreading(): Unit = timeoutRunBlocking {
    // reuse testNewLineInInjectedXMLinNested fixture
    testNewLineInInjectedXMLinNested()

    withContext(Dispatchers.EDT) {
      // then undo and try again to check that all editors are disposed properly
      val hostEditor = InjectedLanguageEditorUtil.getTopLevelEditor(myFixture.editor)
      val hostFile = PsiDocumentManager.getInstance(project).getPsiFile(hostEditor.document) ?: throw AssertionError("no psi file")
      val hostVFile = hostFile.virtualFile
      myFixture.openFileInEditor(hostVFile)
      myInjectionFixture.assertInjectedLangAtCaret("XML")
      val simultaneouslyRequestedEditorsByOtherThreads = (1..10).map {
        runAsync {
          runReadAction {
            val hostCaret = hostEditor.caretModel.offset
            val psiElement = InjectedLanguageManager.getInstance(project).findInjectedElementAt(hostFile, hostCaret)
                             ?: throw AssertionError("can't get injected element in the background at $hostCaret")
            InjectedLanguageUtil.getInjectedEditorForInjectedFile(hostEditor, hostEditor.caretModel.currentCaret,
                                                                  psiElement.containingFile)
          }
        }
      }
      PlatformTestUtil.waitForPromise(simultaneouslyRequestedEditorsByOtherThreads.collectResults(), 5000)
      myFixture.performEditorAction(IdeActions.ACTION_UNDO)
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      waitForYamlCoroutines()
      myFixture.checkResult("""
        long:
          long:
            nest:
              #language=XML
              abc: |
                  <xml1>
                      <xml2>
                          <xml3>
                              <caret>
                          </xml3>
                      </xml2>
                  </xml1>
                  
      """.trimIndent())
    }
  }


  @Test
  fun testInjectedJsonBlock(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
    myyaml:
      #language=JSON
      json: |
        {
          "inner" : {<caret>}
        }

    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("JSON")
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      waitForYamlCoroutines()
      myFixture.checkResult("""
        myyaml:
          #language=JSON
          json: |
            {
              "inner" : {
                
              }
            }
            
      """.trimIndent())
    }
  }

  @Test
  fun testInjectedJsonBlockQuickfix(): Unit = timeoutRunBlocking {
    myFixture.enableInspections(JsonStandardComplianceInspection::class.java)
    myFixture.configureByText("test.yaml", """
      myyaml:
        #language=JSON
        json: |
          ab<caret>c: 1

    """.trimIndent())

    myFixture.doHighlighting()
    withContext(Dispatchers.EDT) { myInjectionFixture.assertInjectedLangAtCaret("JSON") }
    val wrapQuickfix = myFixture.getAvailableIntention("Wrap with double quotes")!!
    withContext(Dispatchers.EDT) {
      myFixture.launchAction(wrapQuickfix)
      myFixture.checkResult("""
      myyaml:
        #language=JSON
        json: |
          "abc": 1
    
      """.trimIndent())
    }
  }

  @Test
  fun testInjectedFlatIndentBlock(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      myyaml:
        #language=Java
        after: |
          class B {
              <caret>
          }

    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("JAVA")
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      waitForYamlCoroutines()
      myFixture.checkResult("""
        myyaml:
          #language=Java
          after: |
            class B {
                
                
            }
              
      """.trimIndent())
    }
  }

  @Test
  fun testInjectedStartIndented(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
    myyaml:
      #language=JSON
      json: |<caret>

    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedContent("")
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      myFixture.checkResult("""
        myyaml:
          #language=JSON
          json: |
            <caret>

      """.trimIndent())
    }
  }


  @Test
  fun testInjectedJsonComma(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      long:
        long:
          nest:
            #language=JSON
            abc: |
              {
                "jkey": 1<caret>
              }
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("JSON")
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      myFixture.checkResult("""
        long:
          long:
            nest:
              #language=JSON
              abc: |
                {
                  "jkey": 1,
                  
                }
      """.trimIndent())
      myInjectionFixture.assertInjectedContent("{\n  \"jkey\": 1,\n  \n}")
    }
  }


  @Test
  fun testYamlToYamlInjection2(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
        myyaml: |
          root:<caret>
          
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("yaml")
      assertEquals("root:\n", literalTextAtTheCaret, "literal text should be")
      myInjectionFixture.assertInjectedContent("root:\n")
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      waitForYamlCoroutines()
      myFixture.checkResult("""
        |myyaml: |
        |  root:
        |    
        |  """.trimMargin())
      myInjectionFixture.assertInjectedContent("root:\n  \n")
      PsiDocumentManager.getInstance(project).commitDocument(myFixture.getDocument(myFixture.file))
      myFixture.type("abc:")
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      waitForYamlCoroutines()
      myFixture.checkResult("""
        |myyaml: |
        |  root:
        |    abc:
        |      
        |  """.trimMargin())
      myInjectionFixture.assertInjectedContent("root:\n  abc:\n    \n")
      myFixture.type("def: 1")
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      waitForYamlCoroutines()
      myFixture.checkResult("""
        |myyaml: |
        |  root:
        |    abc:
        |      def: 1
        |      
        |  """.trimMargin())
      myInjectionFixture.assertInjectedContent("root:\n  abc:\n    def: 1\n    \n")
    }
  }

  @Test
  fun testYamlToYamlEnterInBefore(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      |myyaml: |
      |  root:
      |    abc:<caret>
      |      def: 1
      |      
      |  """.trimMargin())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("yaml")
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      waitForYamlCoroutines()
      myFixture.checkResult("""
        |myyaml: |
        |  root:
        |    abc:
        |      
        |      def: 1
        |      
        |  """.trimMargin())
      myInjectionFixture.assertInjectedContent("root:\n  abc:\n    \n    def: 1\n    \n")
    }
  }

  @Test
  fun testYamlToYamlEnterInBeforeNoInject(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      |myyaml:  
      |  root:
      |    abc:<caret>
      |      def: 1
      |      
      |  """.trimMargin())

    withContext(Dispatchers.EDT) {
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      myFixture.checkResult("""
        |myyaml:  
        |  root:
        |    abc:
        |      
        |      def: 1
        |      
        |  """.trimMargin())
    }
  }

  @Test
  fun testYamlToYamlReformat(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      |myyaml: |
      |  root:
      |    abc:
      |      def: 1<caret>
      |      
      |  """.trimMargin())
    withContext(Dispatchers.EDT) {
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_REFORMAT)
      myFixture.checkResult("""
        |myyaml: |
        |  root:
        |    abc:
        |      def: 1
        |      
        |  """.trimMargin())
    }
  }

  @Test
  fun testMultilanguageReformat(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      myyaml:
        #language=XML
        xml: |
              <xml>
                        <tag>   </tag>
              </xml>
        #language=YAML
        yaml: |
          boo: 
            baz:
              bix: 1
        #language=Java
        after: |
          class B {
              void foo(){}
          } 
        #language=Properties
        prop: |
          prop.a = 1
            prop.b = 4
    """.trimIndent())
    withContext(Dispatchers.EDT) {
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_REFORMAT)
      myFixture.checkResult("""
        |myyaml:
        |  #language=XML
        |  xml: |
        |    <xml>
        |        <tag></tag>
        |    </xml>
        |  #language=YAML
        |  yaml: |
        |    boo:
        |      baz:
        |        bix: 1
        |  #language=Java
        |  after: |
        |    class B {
        |        void foo() {
        |        }
        |    }
        |  #language=Properties
        |  prop: |
        |    prop.a=1
        |    prop.b=4
  """.trimMargin())
    }
  }

  @Test
  fun testXmlEmptyLineReformat(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      myyaml:
        #language=XML
        xml: |
              <xml>
                  <tag>
                  
                  </tag>
              </xml>
    """.trimIndent())
    withContext(Dispatchers.EDT) {
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_REFORMAT)
      TrailingSpacesStripper.strip(PsiDocumentManager.getInstance(project).getDocument(myFixture.file)!!, false, false)
      myFixture.checkResult("""
        myyaml:
          #language=XML
          xml: |
            <xml>
                <tag>
                
                </tag>
            </xml>
      """.trimIndent())
    }
  }

  @Test
  fun testBlockInjectionKeep(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
        X: |+
          <html>
          <body>hello world</body>
          </html<caret>>
          
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("XML")
      assertInjectedAndLiteralValue("""
        |<html>
        |<body>hello world</body>
        |</html>
        |""".trimMargin())
    }
  }

  @Test
  fun testBlockInjectionStrip(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
        X: |-
          <html>
          <body>hello world</body>
          </html<caret>>
          
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("XML")
      val fe = myInjectionFixture.openInFragmentEditor()
      assertEquals("""
        |<html>
        |<body>hello world</body>
        |</html>
        |""".trimMargin(), fe.file.text)
      fe.performEditorAction(IdeActions.ACTION_EDITOR_MOVE_LINE_END)
      fe.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      PsiDocumentManager.getInstance(project).commitAllDocuments()
      assertEquals("""
        |<html>
        |<body>hello world</body>
        |</html>
        |
        |""".trimMargin(), fe.file.text, "fragment editor should be")
      myFixture.checkResult("""
          X: |-
            <html>
            <body>hello world</body>
            </html>
            
            
      """.trimIndent())
      fe.performEditorAction(IdeActions.ACTION_SELECT_ALL)
      fe.performEditorAction(IdeActions.ACTION_DELETE)
      PsiDocumentManager.getInstance(project).commitAllDocuments()
      assertEquals("", fe.file.text, "fragment editor should be")
      myFixture.checkResult("""
          |X: |-
          |  """.trimMargin())

    }
  }


  @Test
  fun testPutEnterInTheEnd(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
        X: |
          <html>
          <body>hello world</body>
          </html<caret>>
          
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("XML")
      val quickEditHandler = QuickEditAction().invokeImpl(project,
                                                          myInjectionFixture.topLevelEditor, myInjectionFixture.topLevelFile)
      val fe = myInjectionFixture.openInFragmentEditor(quickEditHandler)
      fe.performEditorAction(IdeActions.ACTION_EDITOR_MOVE_LINE_END)
      fe.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      PsiDocumentManager.getInstance(project).commitAllDocuments()
      assertTrue(quickEditHandler.isValid, "editor should survive adding enter to the end")
      assertEquals("""
        |<html>
        |<body>hello world</body>
        |</html>
        |
        |""".trimMargin(), fe.file.text, "fragment editor should be")
      myFixture.checkResult("""
          X: |
            <html>
            <body>hello world</body>
            </html>
            
            
      """.trimIndent())

      fe.type("footer")
      PsiDocumentManager.getInstance(project).commitAllDocuments()
      assertEquals("""
        |<html>
        |<body>hello world</body>
        |</html>
        |footer
        |""".trimMargin(), fe.file.text, "fragment editor should be")
      myFixture.checkResult("""
          X: |
            <html>
            <body>hello world</body>
            </html>
            footer
            
      """.trimIndent())
    }
  }

  @Test
  fun testPutEnterInTheEndWithBlankLine(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
        X: |
          <html>
          <body>hello world</body>
          </html<caret>>
          
        Y: 12
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("XML")
      val quickEditHandler = QuickEditAction().invokeImpl(project,
                                                          myInjectionFixture.topLevelEditor, myInjectionFixture.topLevelFile)
      val fe = myInjectionFixture.openInFragmentEditor(quickEditHandler)
      fe.performEditorAction(IdeActions.ACTION_EDITOR_MOVE_LINE_END)
      fe.performEditorAction(IdeActions.ACTION_EDITOR_MOVE_CARET_DOWN)
      fe.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      PsiDocumentManager.getInstance(project).commitAllDocuments()
      assertTrue(quickEditHandler.isValid, "editor should survive adding enter to the end")
      assertEquals("""
        |<html>
        |<body>hello world</body>
        |</html>
        |
        |""".trimMargin(), fe.file.text, "fragment editor should be")
      myFixture.checkResult("""
          X: |
            <html>
            <body>hello world</body>
            </html>
            
            
          Y: 12
      """.trimIndent())

      fe.type("footer")
      PsiDocumentManager.getInstance(project).commitAllDocuments()
      assertEquals("""
        |<html>
        |<body>hello world</body>
        |</html>
        |
        |footer""".trimMargin(), fe.file.text, "fragment editor should be")
      myFixture.checkResult("""
          X: |
            <html>
            <body>hello world</body>
            </html>
            
            footer
          Y: 12
      """.trimIndent())
    }
  }

  @Test
  fun testTypeHtmlFromEmpty(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
        X: |
          <caret>
          
        Y: 12
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("XML")
      val quickEditHandler = QuickEditAction().invokeImpl(project,
                                                          myInjectionFixture.topLevelEditor, myInjectionFixture.topLevelFile)
      val fe = myInjectionFixture.openInFragmentEditor(quickEditHandler)
      fe.performEditorAction(IdeActions.ACTION_EDITOR_MOVE_LINE_END)
      fe.type("<html>")
      PsiDocumentManager.getInstance(project).commitAllDocuments()
      assertEquals("<html></html>\n", fe.file.text, "fragment editor should be")
      myFixture.checkResult("""
          X: |
            <html></html>
            
          Y: 12
      """.trimIndent())
    }
  }

  @Test
  fun testFEinPlainText(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
        myyaml:
          #language=XML
          xml:
            <xml>
                <caret><aaa></aaa>
            </xml>
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("XML")
      val fe = myInjectionFixture.openInFragmentEditor()
      fe.type(" ")
      PsiDocumentManager.getInstance(project).commitAllDocuments()
      myFixture.checkResult("""
        myyaml:
          #language=XML
          xml:
            <xml>
                 <aaa></aaa>
            </xml>
      """.trimIndent())
      fe.type(" ")
      PsiDocumentManager.getInstance(project).commitAllDocuments()
      myFixture.checkResult("""
        myyaml:
          #language=XML
          xml:
            <xml>
                  <aaa></aaa>
            </xml>
      """.trimIndent())
    }
  }

  @Test
  fun testSplitHtmlFromEmpty(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
        X: |
          <html><caret></html>
          
        Y: 12
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("XML")
      val quickEditHandler = QuickEditAction().invokeImpl(project,
                                                          myInjectionFixture.topLevelEditor, myInjectionFixture.topLevelFile)
      val fe = myInjectionFixture.openInFragmentEditor(quickEditHandler)
      fe.editor.caretModel.moveToOffset("<html>".length)
      fe.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      PsiDocumentManager.getInstance(project).commitAllDocuments()
      assertEquals("<html>\n    \n</html>\n", fe.file.text, "fragment editor should be")
      myFixture.checkResult("""
          X: |
            <html>
                
            </html>
            
          Y: 12
      """.trimIndent())
    }
  }

  @Test
  fun testIndentInFE(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
        X: |
          <html>
            <body>hello world</body>
          </html<caret>>
          
        Y: 12
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("XML")
      val quickEditHandler = QuickEditAction().invokeImpl(project,
                                                          myInjectionFixture.topLevelEditor, myInjectionFixture.topLevelFile)
      val fe = myInjectionFixture.openInFragmentEditor(quickEditHandler)
      fe.performEditorAction(IdeActions.ACTION_SELECT_ALL)
      fe.performEditorAction(IdeActions.ACTION_EDITOR_INDENT_SELECTION)
      PsiDocumentManager.getInstance(project).commitAllDocuments()
      assertTrue(quickEditHandler.isValid, "editor should survive adding enter to the end")
      assertEquals("""
        |    <html>
        |      <body>hello world</body>
        |    </html>
        |
      """.trimMargin(), fe.file.text, "fragment editor should be")
      myFixture.checkResult("""
          X: |
                <html>
                  <body>hello world</body>
                </html>
            
          Y: 12
      """.trimIndent())
    }
  }

  @Test
  fun testYamlToYamlQuotedInFragment(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
        myyaml: "root: <caret>"
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("yaml")
      assertInjectedAndLiteralValue("root: ")
      val fe = myInjectionFixture.openInFragmentEditor()
      fe.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      PsiDocumentManager.getInstance(project).commitAllDocuments()
      myFixture.checkResult("""
        myyaml: "root: \n\
                \  "
      """.trimIndent())
    }
  }

  @Test
  fun testMultilineInQuotedFragment(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
        X: "<caret>"
        
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedLangAtCaret("XML")
      val fe = myInjectionFixture.openInFragmentEditor()
      fe.type("""
        <html>
        <body>
        <h1>
      """.trimIndent())
      PsiDocumentManager.getInstance(project).commitAllDocuments()
      assertEquals("""
        <html>
            <body>
                <h1></h1>
            </body>
        </html>
      """.trimIndent(), fe.file.text, "fragment editor should be")
      myFixture.checkResult("""
        X: "<html>\n\
           \    <body>\n\
           \        <h1></h1>\n\
           \    </body>
           </html>"
        
      """.trimIndent())
    }
  }


  @Test
  fun testYamlToYamlQuotedMultiline(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
        myyaml: "abc: \<caret>
                "
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedContent("abc: \\\n")
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      myFixture.checkResult("""
        myyaml: "abc: \

                "
      """.trimIndent())
      myInjectionFixture.assertInjectedContent("abc: \\\n\n")
    }
  }

  @Test
  fun testYamlToYamlQuotedMultilineDoubleEscape(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      myyaml: "abc: \
                    \<caret>
      "
    """.trimIndent())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedContent("abc: \\\n\\\n")
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
      myFixture.checkResult("""
        myyaml: "abc: \
                      \
        
        "
      """.trimIndent())
      myInjectionFixture.assertInjectedContent("abc: \\\n\\\n\n")
    }
  }

  @PerformanceUnitTest
  @Test
  fun testLargeInjectionTypingPerformance(): Unit = timeoutRunBlocking(timeout = 2.minutes) {

    val size = 100
    val half = size / 2
    myFixture.configureByText("test.yaml", """
      |myyaml: |
      |  root:
      ${(0..size).map { i -> "|    key$i: val$i" }.joinToString("\n")}
      |
      |""".trimMargin())

    withContext(Dispatchers.EDT) {
      myInjectionFixture.assertInjectedContent("""root:
    ${(0..size).map { i -> "|  key$i: val$i" }.joinToString("\n")}
    |
    |
      """.trimMargin())

      val pos = myFixture.file.text.indexOf("key$half: val$half") + "key$half: val$half".length
      myFixture.editor.caretModel.moveToOffset(pos)
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
    }

    val className = this@AbstractYamlMultilineInjectionTest.javaClass.simpleName

    Benchmark.newBenchmark("Typing in injected") {
      timeoutRunBlocking(timeout = 2.minutes, context = Dispatchers.EDT) {
        for (i in 0..size) {
          myFixture.type("newkey$i: val$i")
          myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
        }
        waitForYamlCoroutines()
      }
    }.warmupIterations(0).attempts(1).runAsStressTest()
      .apply { startAsSubtest("$className - ${this.launchName}") }

    readAction {
      myInjectionFixture.assertInjectedContent("""root:
    ${(0..half).map { i -> "|  key$i: val$i" }.joinToString("\n")}
    ${(0..size).map { i -> "|  newkey$i: val$i" }.joinToString("\n")}
    |  
    ${((half + 1)..size).map { i -> "|  key$i: val$i" }.joinToString("\n")}
    |  
    |""".trimMargin())
    }
  }

  @PerformanceUnitTest
  @Test
  fun testLargeInjectionReformattingPerformance(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
    val size = 2000
    val rootsDepth = 10
    val rootsDepthSpace = " ".repeat(rootsDepth)
    myFixture.configureByText("test.yaml", """
      ${(0 until rootsDepth).map { i -> "|${" ".repeat(i)}root$i:" }.joinToString("\n")}
      |${rootsDepthSpace}#language=YAML
      |${rootsDepthSpace}myyaml: |
      |$rootsDepthSpace  root:
      ${(0..size).map { i -> "|    ${rootsDepthSpace}key$i: ${" ".repeat(i)}val$i" }.joinToString("\n")}
      |
      |""".trimMargin())

    val className = this@AbstractYamlMultilineInjectionTest.javaClass.simpleName

    Benchmark.newBenchmark("Reformatting large") {
      timeoutRunBlocking(timeout = 2.minutes, context = Dispatchers.EDT) {
        myFixture.performEditorAction(IdeActions.ACTION_EDITOR_REFORMAT)
      }
    }.attempts(1).runAsStressTest()
      .apply { startAsSubtest("$className - ${this.launchName}") }

    readAction {
      myInjectionFixture.assertInjectedContent("""root:
    ${(0..size).map { i -> "|  key$i: val$i" }.joinToString("\n")}
    |
    |""".trimMargin())
    }
  }


  private fun assertInjectedAndLiteralValue(expectedText: String) {
    assertEquals(expectedText, myInjectionFixture.openInFragmentEditor().file.text, "fragment editor should be")
    assertEquals(expectedText, literalTextAtTheCaret, "literal text should be")
  }

  val literalTextAtTheCaret: String
    get() {
      val elementAt = myInjectionFixture.topLevelFile.findElementAt(myInjectionFixture.topLevelCaretPosition)
      return elementAt?.parents(true)?.mapNotNull { it.asSafely<YAMLScalarImpl>() }?.firstOrNull()
               ?.let { psi -> psi.contentRanges.joinToString("") { it.subSequence(psi.text) } }
             ?: throw AssertionError("no literal element at the caret position, only $elementAt were found")
    }

}
