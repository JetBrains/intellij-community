// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.injection

import com.intellij.codeInsight.intention.impl.QuickEditAction
import com.intellij.lang.Language
import com.intellij.lang.html.HTMLLanguage
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.injection.Injectable
import com.intellij.testFramework.ParsingTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.intellij.plugins.intelliLang.inject.InjectLanguageAction
import org.jetbrains.kotlin.idea.base.injection.kotlinInjectionTester
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class K2KotlinTrimmedInjectionTest {
    private val codeInsightFixture = kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private val myFixture by codeInsightFixture
    private val injection by kotlinInjectionTester(codeInsightFixture)

    @BeforeEach
    fun addTrimFunctions() {
        myFixture.addFileToProject("kotlin/text/trims.kt", """
            package kotlin.text
            
            public fun String.trimIndent(): String = this
            public fun String.trimMargin(marginPrefix: String = "|"): String = this
        """.trimIndent())
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    @Test
    fun testTrimIndentInJavaAnnotation() {
        injection.doInjectionPresentTest(
            """
                import kotlin.text.trimIndent
    
                fun bar(a: Int) { 
                    Test.foo(""${'"'}
                    some trim indented code
                        is written here
                    no spaces before each line should appear<caret>
                    ""${'"'}.trimIndent())
                }
                """,
            javaText =
            """
                import org.intellij.lang.annotations.Language;
    
                public class Test {
                    public static void foo(@Language("HTML") String str) {}
                }
                """,
            languageId = HTMLLanguage.INSTANCE.id,
            unInjectShouldBePresent = false,
            shreds = null,
            injectedText = "some trim indented code\n" +
                    "    is written here\n" +
                    "no spaces before each line should appear"
        )
    }

    @Test
    fun testTrimIndentInJavaAnnotationWithBlankPage() {
        injection.doInjectionPresentTest(
            """
                import kotlin.text.trimIndent
    
                fun bar(a: Int) { 
                    Test.foo(""${'"'}
                    some trim indented code
                        is written here
     
                    no spaces before each line should appear<caret>
                    ""${'"'}.trimIndent())
                }
                """,
            javaText =
                """
                import org.intellij.lang.annotations.Language;
    
                public class Test {
                    public static void foo(@Language("HTML") String str) {}
                }
                """,
            languageId = HTMLLanguage.INSTANCE.id,
            unInjectShouldBePresent = false,
            shreds = null,
            injectedText =
                """|    some trim indented code
                   |        is written here
                   |
                   |    no spaces before each line should appear"""
                    .trimMargin("|")
        )
    }

    @Test
    fun testTrimMarginInJavaAnnotation() {
        injection.doInjectionPresentTest(
            """
                import kotlin.text.trimIndent
    
                fun bar(a: Int) { 
                    Test.foo(""${'"'}
                    > <html><caret>
                    > <body>
                    >   <div>
                    >       <h1>
                    >       ${"\$"}a
                    >       </h1>
                    >  </div>
                    > </body>
                    ></head>
                ""${'"'}.trimMargin(">"))
                }
                """,
            javaText =
            """
                import org.intellij.lang.annotations.Language;
    
                public class Test {
                    public static void foo(@Language("HTML") String str) {}
                }
                """,
            languageId = HTMLLanguage.INSTANCE.id,
            unInjectShouldBePresent = false,
            shreds = null,
            injectedText = " <html>\n" +
                    " <body>\n" +
                    "   <div>\n" +
                    "       <h1>\n" +
                    "       a\n" +
                    "       </h1>\n" +
                    "  </div>\n" +
                    " </body>\n" +
                    "</head>"
        )
    }

    @Test
    fun testTrimIndentInKotlinAnnotation() {
        injection.doInjectionPresentTest(
            mkFoo(
                """
                        <html>
                            <body>
                                        
                            </body>
                        </html><caret>
                    """,
                "HTML"
            ),
            languageId = HTMLLanguage.INSTANCE.id,
            unInjectShouldBePresent = false,
            shreds = null,
            injectedText = "<html>\n" +
                    "    <body>\n" +
                    "                \n" +
                    "    </body>\n" +
                    "</html>"
        )
    }

    @Test
    fun testTempInjection() {
        injection.runOnEdtWithAnalysis {
            myFixture.configureByText(
                "Foo.kt", """
                import kotlin.text.trimIndent
                
                fun foo() {
                    val toInject = ""${'"'}
                        <html>
                            <body><caret>
                                        
                            </body>
                        </html>
                    ""${'"'}.trimIndent()
                }
            """.trimIndent()
            )

            InjectLanguageAction.invokeImpl(myFixture.project, myFixture.editor, myFixture.file, Injectable.fromLanguage(Language.findLanguageByID("HTML")))
            myFixture.checkResult(
                """
                import kotlin.text.trimIndent
                
                fun foo() {
                    val toInject = ""${'"'}
                        <html>
                            <body><caret>
                                        
                            </body>
                        </html>
                    ""${'"'}.trimIndent()
                }
            """.trimIndent()
            )

            assertEquals(
                """
            <html>
                <body>
                            
                </body>
            </html>
        """.trimIndent(), injection.injectionFixture.injectedElement?.containingFile?.text
            )

            val fragmentEditorFixture = injection.injectionFixture.openInFragmentEditor()
            assertEquals(
                "<html>\n" +
                        "    <body>\n" +
                        "                \n" +
                        "    </body>\n" +
                        "</html>", fragmentEditorFixture.file.text
            )

            fragmentEditorFixture.type('\n')
            fragmentEditorFixture.type("asss")
            fragmentEditorFixture.type("s")

            myFixture.checkResult(
                "Foo.kt", """
                import kotlin.text.trimIndent

                fun foo() {
                    val toInject = ""${'"'}
                        <html>
                            <body>
                            assss

                            </body>
                        </html>
                    ""${'"'}.trimIndent()
                }
            """.trimIndent(), true
            )

            assertEquals(
                "<html>\n" +
                        "    <body>\n" +
                        "    assss\n" +
                        "                \n" +
                        "    </body>\n" +
                        "</html>", fragmentEditorFixture.file.text
            )
        }
    }


    @Test
    fun testNewLineInFragmentEditor() {
        injection.runOnEdtWithAnalysis {
            myFixture.configureByText(
                "Foo.kt", mkFoo(
                    """
                        <html>
                            <body><caret>
                                        
                            </body>
                        </html>
                    """,
                    "HTML"
                )
            )

            val fragmentEditorFixture = injection.injectionFixture.openInFragmentEditor()
            val injectedFile = fragmentEditorFixture.file

            assertEquals(
                "<html>\n" +
                        "    <body>\n" +
                        "                \n" +
                        "    </body>\n" +
                        "</html>", injectedFile.text
            )

            fragmentEditorFixture.type('\n')
            fragmentEditorFixture.type("asss")
            fragmentEditorFixture.type("s")

            myFixture.checkResult(
                "Foo.kt",
                mkFoo(
                    """
                        <html>
                            <body>
                            assss
                
                            </body>
                        </html>
                    """,
                    "HTML"
                ), true
            )

            assertEquals(
                "<html>\n" +
                        "    <body>\n" +
                        "    assss\n" +
                        "                \n" +
                        "    </body>\n" +
                        "</html>", injectedFile.text
            )
        }
    }

    @Test
    fun testPutTagOnNewLineInFragmentEditor() {
        injection.runOnEdtWithAnalysis {
            myFixture.configureByText(
                "Foo.kt", mkFoo(
                    """
                        <html>
                            <body><caret></body>
                        </html>
                    """,
                    "HTML"
                )
            )

            val fragmentEditorFixture = injection.injectionFixture.openInFragmentEditor()
            fragmentEditorFixture.type('\n')

            myFixture.checkResult(
                "Foo.kt",
                mkFoo(
                    """
                        <html>
                            <body>
                
                            </body>
                        </html>
                    """,
                    "HTML"
                ), true
            )
        }
    }


    @Test
    fun testRemoveLineBreak() {
        injection.runOnEdtWithAnalysis {
            myFixture.configureByText(
                "Foo.kt", mkFoo(
                    """
                            <html>
                                <body>
                                <caret></body>
                            </html>
                        """, "HTML"
                )
            )

            val fragmentEditorFixture = injection.injectionFixture.openInFragmentEditor()
            fragmentEditorFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)

            myFixture.checkResult(
                "Foo.kt",
                mkFoo(
                    """
                            <html>
                                <body></body>
                            </html>
                        """,
                    "HTML"
                ), true
            )
        }
    }

    private fun mkFoo(literalText: String, lang: String): String {
        return """
                import kotlin.text.trimIndent
                import org.intellij.lang.annotations.Language;

                fun foo(@Language("$lang") html: String) {}

                fun bar(a: Int) {
                    foo(
                        ""${'"'}$literalText""${'"'}.trimIndent())
                }
                """.trimIndent()
    }


    @Test
    fun testNewLineBetweenBodies() {
        injection.runOnEdtWithAnalysis {
            myFixture.configureByText(
                "Foo.kt", mkFoo(
                    """
                        <html>
                            <body><caret></body>
                        </html>
                    """,
                    "HTML"
                )
            )

            myFixture.type("\n")
            myFixture.checkResult(
                mkFoo(
                    """
                        <html>
                            <body>
                            
                            </body>
                        </html>
                    """, "HTML"
                )
            )
        }
    }

    @Test
    fun testOneLineTrimIndent() {
        injection.runOnEdtWithAnalysis {
            myFixture.configureByText(
                "Foo.kt", mkFoo(""" <caret>""", "HTML")
            )

            val fragmentEditorFixture = injection.injectionFixture.openInFragmentEditor()
            fragmentEditorFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)

            myFixture.checkResult(
                "Foo.kt", mkFoo(
                    """
                """, "HTML"
                ), true
            )
        }
    }
    
    @Test
    fun testOneLineTrimIndentAndSpaces() {
        injection.runOnEdtWithAnalysis {
            myFixture.configureByText(
                "Foo.kt", mkFoo("""<caret><html></html>""", "HTML")
            )

            val fragmentEditorFixture = injection.injectionFixture.openInFragmentEditor()
            fragmentEditorFixture.type(" ")
            fragmentEditorFixture.type(" ")
            fragmentEditorFixture.type(" ")
            val injectedFile = fragmentEditorFixture.file
            assertEquals("<html></html>", injectedFile.text)
            myFixture.checkResult(
                "Foo.kt", mkFoo(
                    """   <html></html>""", "HTML"
                ), true
            )
        }
    }
    
    @Test
    fun `test pressing tab in fragment-editor with multiline-text`() {
        checkIndentInFragmentEditor(
            hostText = mkFoo(
                """
                    {
                      "abc": 1<caret>
                    }
                """,
                "JSON"
            ),
            expectedFragmentText = "{\n  \"abc\": 1\n}",
            expectedIndentedFragmentText = "  {\n    \"abc\": 1\n  }",
            expectedHostText = mkFoo(
                """
                      {
                        "abc": 1
                      }
                """,
                "JSON"
            )
        )
    }

    @Test
    fun testKotlinScriptInFragmentEditor() {
        checkIndentInFragmentEditor(
            hostText = """
                import org.intellij.lang.annotations.Language

                fun code(): String {
                    @Language("kotlin")
                    val code = "<caret>val top = 1\nprintln(top)"
                    return code
                }
            """.trimIndent(),
            expectedFragmentText = "val top = 1\nprintln(top)",
            expectedIndentedFragmentText = "    val top = 1\n    println(top)",
            expectedHostText = """
                import org.intellij.lang.annotations.Language

                fun code(): String {
                    @Language("kotlin")
                    val code = "    val top = 1\n    println(top)"
                    return code
                }
            """.trimIndent(),
            expectedFragmentTextAfterClose = "    val top = 1\n    println(top)"
        )
    }

    @Test
    fun testTrimmedKotlinScriptInFragmentEditor() {
        checkIndentInFragmentEditor(
            hostText = mkFoo(
                """
                    <caret>val top = 1
                    println(top)
                """,
                "kotlin"
            ),
            expectedFragmentText = "val top = 1\nprintln(top)",
            expectedIndentedFragmentText = "    val top = 1\n    println(top)",
            expectedHostText = mkFoo(
                """
                        val top = 1
                        println(top)
                """,
                "kotlin"
            )
        )
    }

    private fun checkIndentInFragmentEditor(
        hostText: String,
        expectedFragmentText: String,
        expectedIndentedFragmentText: String,
        expectedHostText: String,
        expectedFragmentTextAfterClose: String = expectedFragmentText
    ) {
        injection.runOnEdtWithAnalysis {
            myFixture.configureByText("Foo.kt", hostText)
            val injectionFixture = injection.injectionFixture
            val extension = injectionFixture.injectedElement!!.containingFile.virtualFile.extension
            val quickEditHandler = QuickEditAction().invokeImpl(
                myFixture.project, injectionFixture.topLevelEditor, injectionFixture.topLevelFile
            )
            try {
                val fragmentEditorFixture = injectionFixture.openInFragmentEditor(quickEditHandler)
                ParsingTestUtil.assertNoPsiErrorElements(fragmentEditorFixture.file)
                assertEquals(extension, fragmentEditorFixture.file.virtualFile.extension)
                assertEquals(expectedFragmentText, fragmentEditorFixture.file.text)
                assertEquals(quickEditHandler.newFile, fragmentEditorFixture.file)

                fragmentEditorFixture.performEditorAction(IdeActions.ACTION_SELECT_ALL)
                fragmentEditorFixture.performEditorAction(IdeActions.ACTION_EDITOR_INDENT_SELECTION)
                PsiDocumentManager.getInstance(myFixture.project).commitAllDocuments()

                assertTrue(quickEditHandler.isValid)
                assertEquals(expectedIndentedFragmentText, quickEditHandler.newFile.text)
                ParsingTestUtil.assertNoPsiErrorElements(fragmentEditorFixture.file)
                assertEquals(
                    listOf(expectedIndentedFragmentText),
                    injectionFixture.getAllInjections().map { injectionFixture.injectedLanguageManager.getUnescapedText(it.second) }
                )
                assertEquals(quickEditHandler.newFile, fragmentEditorFixture.file)
                myFixture.checkResult("Foo.kt", expectedHostText, true)
            } finally {
                quickEditHandler.closeEditorForTest()
            }
            PsiDocumentManager.getInstance(myFixture.project).reparseFiles(listOf(injectionFixture.topLevelFile.virtualFile), true)
            assertEquals(
                listOf(expectedFragmentTextAfterClose),
                injectionFixture.getAllInjections().map { injectionFixture.injectedLanguageManager.getUnescapedText(it.second) }
            )
        }
    }

    @Test
    fun testNewLineJSONAuthoComma() {
        injection.runOnEdtWithAnalysis {
            myFixture.configureByText(
                "Foo.kt", mkFoo(
                    """
                    {
                      "abc": 1<caret>
                    }
                """,
                    "JSON"
                )
            )
            val fragmentEditorFixture = injection.injectionFixture.openInFragmentEditor()
            fragmentEditorFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
            myFixture.checkResult(
                mkFoo(
                    """
                    {
                      "abc": 1,
                      
                    }
                """,
                    "JSON"
                )
            )
        }
    }

    @Test
    fun testJsonWrapBrackets() {
        injection.runOnEdtWithAnalysis {
            myFixture.configureByText(
                "Foo.kt", mkFoo(
                    """
                    {
                        "abc": 1,
                        "fffdd": <caret>{
                            "select abc where ": [1, 2, 3]
                        }
                    }
                """,
                    "JSON"
                )
            )
            val fragmentEditorFixture = injection.injectionFixture.openInFragmentEditor()

            val selectionRange = "{\n        \"select abc where \": [1, 2, 3]\n    }".let { toSelect ->
                TextRange.from(fragmentEditorFixture.file.text.let { text ->
                    text.indexOf(toSelect).also { if (it == -1) throw IllegalArgumentException("can't find text: '$toSelect' in '$text'") }
                }, toSelect.length)
            }

            fragmentEditorFixture.editor.selectionModel.setSelection(selectionRange.startOffset, selectionRange.endOffset)
            fragmentEditorFixture.type("boo")
            fragmentEditorFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
            myFixture.checkResult(
                mkFoo(
                    """
                    {
                        "abc": 1,
                        "fffdd": boo
                      
                    }
                """,
                    "JSON"
                )
            )
        }
    }

    @Test
    fun testJsonDeleteAll() {
        injection.runOnEdtWithAnalysis {
            myFixture.configureByText(
                "Foo.kt", mkFoo(
                    """
                    {
                        "abc": 1,
                        "fffdd": <caret>{
                            "select abc where ": [1, 2, 3]
                        }
                    }
                """,
                    "JSON"
                )
            )
            val fragmentEditorFixture = injection.injectionFixture.openInFragmentEditor()
            fragmentEditorFixture.performEditorAction(IdeActions.ACTION_SELECT_ALL)
            fragmentEditorFixture.performEditorAction(IdeActions.ACTION_EDITOR_DELETE)

            myFixture.checkResult(
                mkFoo(
                    """""",
                    "JSON"
                )
            )
        }
    }

    @Test
    fun testJsonDeleteAllAndEmptyLines() {
        injection.runOnEdtWithAnalysis {
            myFixture.configureByText(
                "Foo.kt", mkFoo(
                    """
                    {
                        "abc": 1,
                        "fffdd": <caret>{
                            "select abc where ": [1, 2, 3]
                        }
                    }
                    
                """,
                    "JSON"
                )
            )
            val fragmentEditorFixture = injection.injectionFixture.openInFragmentEditor()
            fragmentEditorFixture.performEditorAction(IdeActions.ACTION_SELECT_ALL)
            fragmentEditorFixture.performEditorAction(IdeActions.ACTION_EDITOR_DELETE)

            myFixture.checkResult(
                mkFoo(
                    """""",
                    "JSON"
                )
            )
        }
    }

    @Test
    fun testJsonDuplicateAll() {
        injection.runOnEdtWithAnalysis {
            myFixture.configureByText(
                "Foo.kt", mkFoo(
                    """
                    {
                        "abc": 1,
                        "fffdd": <caret>{
                            "select abc where ": [1, 2, 3]
                        }
                    }

                """,
                    "JSON"
                )
            )
            val fragmentEditorFixture = injection.injectionFixture.openInFragmentEditor()
            fragmentEditorFixture.performEditorAction(IdeActions.ACTION_SELECT_ALL)
            fragmentEditorFixture.performEditorAction(IdeActions.ACTION_EDITOR_DUPLICATE)

            myFixture.checkResult(
                mkFoo(
                    """
                    {
                        "abc": 1,
                        "fffdd": {
                            "select abc where ": [1, 2, 3]
                        }
                    }
                    {
                        "abc": 1,
                        "fffdd": {
                            "select abc where ": [1, 2, 3]
                        }
                    }

                """,
                    "JSON"
                )
            )
        }
    }


    @Test
    fun testJsonReplaceAll() {
        injection.runOnEdtWithAnalysis {
            myFixture.configureByText(
                "Foo.kt", mkFoo(
                    """
                    {<caret>
                        "select abc where ": [1, 2, 3]
                    }
                """,
                    "JSON"
                )
            )
            val fragmentEditorFixture = injection.injectionFixture.openInFragmentEditor()
            fragmentEditorFixture.performEditorAction(IdeActions.ACTION_SELECT_ALL)
            WriteCommandAction.runWriteCommandAction(myFixture.project) {
                fragmentEditorFixture.editor.document.setText("{\"abc\": { \n \"def\": 1 \n}")
            }

            myFixture.checkResult(
                mkFoo(
                    """
                    {"abc": { 
                     "def": 1 
                    }
                """,
                    "JSON"
                )
            )
        }
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
