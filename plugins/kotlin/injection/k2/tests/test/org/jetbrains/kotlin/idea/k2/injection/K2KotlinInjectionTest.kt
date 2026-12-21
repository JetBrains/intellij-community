// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.injection

import com.intellij.codeInsight.completion.CodeCompletionHandlerBase
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.lang.Language
import com.intellij.lang.html.HTMLLanguage
import com.intellij.lang.xml.XMLLanguage
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.intellij.lang.regexp.RegExpLanguage
import org.intellij.plugins.intelliLang.Configuration
import org.intellij.plugins.intelliLang.inject.config.BaseInjection
import org.intellij.plugins.intelliLang.inject.config.InjectionPlace
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.base.injection.KotlinInjectionTester.Companion.range
import org.jetbrains.kotlin.idea.base.injection.KotlinInjectionTester.ShredInfo
import org.jetbrains.kotlin.idea.base.injection.kotlinInjectionTester
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

@TestApplication
class K2KotlinInjectionTest {
    private val codeInsightFixture = kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private val myFixture by codeInsightFixture
    private val injection by kotlinInjectionTester(codeInsightFixture)

    @Test
    fun testMapKeyDoesNotInheritOuterInjection() {
        checkNoOuterInjection("tables[\"<caret>users\"]")
    }

    @Test
    fun testMapKeyWithElvisDoesNotInheritOuterInjection() {
        checkNoOuterInjection("(tables[\"<caret>users\"] ?: \"tbl\")")
    }

    @Test
    fun testIndexedReceiverDoesNotInheritOuterInjection() {
        checkNoOuterInjection("\"<caret>users\"[0]")
    }

    @Test
    fun testParenthesizedIndexedReceiverDoesNotInheritOuterInjection() {
        checkNoOuterInjection("(\"<caret>users\")[0]")
    }

    @Test
    fun testGetValueKeyDoesNotInheritOuterInjection() {
        checkNoOuterInjection("tables.getValue(\"<caret>users\")")
    }

    private fun checkNoOuterInjection(expression: String) {
        injection.assertNoInjection(
            """
                import org.intellij.lang.annotations.Language

                fun html(@Language("HTML") text: String): String = text

                val tables = mapOf("users" to "tbl")
                val result = html("<div>" + $expression)
            """
        )
    }

    @Test
    fun testAnnotatedGetInjection() {
        checkAnnotatedGetInjection("tables[\"<caret><div></div>\"]")
    }

    @Test
    fun testAnnotatedGetInjectionInsideOuterArgument() {
        checkAnnotatedGetInjection("xml(\"<root>\" + tables[\"<caret><div></div>\"])")
    }

    private fun checkAnnotatedGetInjection(expression: String) {
        injection.doInjectionPresentTest(
            """
                import org.intellij.lang.annotations.Language

                class Tables {
                    operator fun get(@Language("HTML") key: String): String = key
                }

                fun xml(@Language("XML") text: String): String = text

                val tables = Tables()
                val result = $expression
            """,
            languageId = HTMLLanguage.INSTANCE.id,
            unInjectShouldBePresent = false,
            injectedText = "<div></div>"
        )
    }

    @Test
    fun testAnnotatedSetKeyInjection() {
        injection.doInjectionPresentTest(
            """
                import org.intellij.lang.annotations.Language

                class Tables {
                    operator fun set(@Language("HTML") key: String, value: String) {}
                }

                fun usage() {
                    Tables()["<caret><div></div>"] = "tbl"
                }
            """,
            languageId = HTMLLanguage.INSTANCE.id,
            unInjectShouldBePresent = false,
            injectedText = "<div></div>"
        )
    }

    @Test
    fun testSplitPropertyDeclarationInJavaHost(): Unit = timeoutRunBlocking {
        myFixture.configureByText(
            "JavaHost.java",
            """
                import org.intellij.lang.annotations.Language;

                public class JavaHost {
                    @Language("kotlin")
                    static final String SPLIT = "fun f(a: Int, b: Int) { <caret>val v = a + b }";
                }
            """.trimIndent()
        )

        withContext(Dispatchers.EDT) {
            myFixture.launchAction(myFixture.findSingleIntention("Split property declaration"))
        }

        val result = readAction { myFixture.file.text }
        assertThat(result).contains("val v: Int", "v = a + b")
    }

    @Test
    fun testSplitPropertyDeclarationInKotlinHost(): Unit = timeoutRunBlocking {
        myFixture.configureByText(
            "KotlinHost.kt",
            """
                import org.intellij.lang.annotations.Language

                @Language("kotlin")
                val SPLIT = "fun f(a: Int, b: Int) { <caret>val v = a + b }"
            """.trimIndent()
        )

        withContext(Dispatchers.EDT) {
            myFixture.launchAction(myFixture.findSingleIntention("Split property declaration"))
        }

        val result = readAction { myFixture.file.text }
        assertThat(result).contains("val v: Int", "v = a + b")
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    @Test
    fun testKotlinReplaceWithBuildInsInjection(): Unit = timeoutRunBlocking {
        myFixture.configureByText(
            "a.kt",
            """
            @kotlin.Deprecated("it's outdated", kotlin.ReplaceWith("do<caret>Fun(42)"))
            fun bar() {}
            """.trimIndent()
        )

        withContext(Dispatchers.EDT) {
            assertFalse(
                injection.isInjectLanguageActionAvailable(),
                "Injection action is available. There's probably no injection at caret place"
            )

            assertEquals(KotlinLanguage.INSTANCE, injection.injectedFile?.language, "Wrong injection language")
        }
    }

    @Test
    fun testInjectionIntoMultiDollarString(): Unit = timeoutRunBlocking {
        val file = myFixture.configureByText(
            "a.kt",
            """
                // COMPILER_ARGUMENTS: -Xmulti-dollar-interpolation
                
                import org.intellij.lang.annotations.Language
                
                @Language("JSON")
                val json = $$$""${'"'}
                {
                  "openapi": "3.0.2",
                  "info": {
                    "title": "REST",
                    "version": "1.0.0"
                  }
                }
                ""${'"'}
            """.trimIndent()
        )

        val fileText = readAction { file.text }
        withCustomCompilerOptions(fileText, myFixture.project, myFixture.module) {
            myFixture.checkHighlighting()
        }
    }

    @Test
    fun testInjectKotlinInJava() {
        myFixture.configureByText(
            "a.java",
            """
                
                import org.intellij.lang.annotations.Language;
                
                class Main {
                  {
                     @Language("kotlin")
                     var kotlinCode = "package foo; class A"; 
                  }
                }
            """.trimIndent()
        )

        myFixture.checkHighlighting()
    }

    @Test
    fun testInjectKotlinInKDocCodeBlock() {
        assertKDocInjectionPresent(
            """
            /**
             * ```
             * val foo = 42<caret>
             * println(foo)
             * ```
             */
            fun usage() {}
            """,
            KotlinLanguage.INSTANCE
        )
    }

    @Test
    fun testInjectKotlinInKDocCodeBlockWithTildes() {
        assertKDocInjectionPresent(
            """
            /**
             * ~~~~
             * val foo = 42<caret>
             * println(foo)
             * ~~~~
             */
            fun usage() {}
            """,
            KotlinLanguage.INSTANCE
        )
    }

    @Test
    fun testInjectKotlinInIndentation() {
        assertKDocInjectionPresent(
            """
            /**
             * Regular text
             *
             *    val foo = 42<caret>
             *    println(foo)
             *
             * some text
             */
            fun usage() {}
            """,
            KotlinLanguage.INSTANCE
        )
    }

    @Test
    fun testInjectKotlinInCodeSpanText() {
        assertKDocInjectionPresent(
            """
            /**
             * ````fun fo<caret>o(){}````
             */
            fun usage() {}
            """,
            KotlinLanguage.INSTANCE
        )
    }

    @Test
    fun testInjectKotlinInKDocCodeSpan() {
        assertKDocInjectionPresent(
            """
            /**
             * Inline: `prin<caret>tln(42)`
             */
            fun usage() {}
            """,
            KotlinLanguage.INSTANCE
        )
    }

    // KTIJ-39788
    @Test
    fun testNoInjectionInKDocCodeSpanWithFileName() {
        assertKDocInjectionPresent(
            """
            /**
             * The version from a `package.json` dependencies block, or from `package-lock.json`.
             */
            fun usage() {}
            """,
            PlainTextLanguage.INSTANCE)
    }

    // KTIJ-39788
    @Test
    fun testNoInjectionInKDocCodeSpanWithVersion() {
        assertKDocInjectionPresent(
            """
            /**
             * Typically this will be a dynamic version, e.g. `^1.0.0` or `1.0.0`.
             */
            fun usage() {}
            """,
            PlainTextLanguage.INSTANCE)
    }

    // KTIJ-39905
    @Test
    fun testKDocCodeBlockOnFirstLine() {
        myFixture.configureByText(
            "a.kt",
            """
            /**     val x = 1
             */
            fun usage() {}
            """.trimIndent()
        )

        myFixture.checkHighlighting()
    }

    // KTIJ-33305
    @Test
    fun testStringLiteralOnAssignmentLhs() {
        myFixture.configureByText(
            "a.kt",
            """
            fun foo() {
                "abc" = "def"
            }
            """.trimIndent()
        )
        myFixture.doHighlighting()
    }

    // KTIJ-33305
    @Test
    fun testStringLiteralOnAssignmentLhsQualified() {
        myFixture.configureByText(
            "a.kt",
            """
            fun foo(a: Any) {
                a."abc" = "def"
            }
            """.trimIndent()
        )
        myFixture.doHighlighting()
    }


    @OptIn(KaAllowAnalysisOnEdt::class)
    @Test
    fun testCompletionAfterEditingKDocCodeBlock(): Unit = timeoutRunBlocking {
        myFixture.configureByText(
            "a.kt",
            """
            /**
             * ```
             * <caret>
             * ```
             */
            fun usage() {}
            """.trimIndent()
        )

        withContext(Dispatchers.EDT) {
            allowAnalysisOnEdt {
                val project = myFixture.project
                val editor = myFixture.editor
                myFixture.type('a')
                CodeCompletionHandlerBase(CompletionType.BASIC).invokeCompletion(project, editor, 1)
                LookupManager.getActiveLookup(editor)!!.hideLookup(true)

                myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)
                PsiDocumentManager.getInstance(project).commitAllDocuments()
                assertNull(injection.injectionFixture.injectedElement)

                myFixture.type('a')
                PsiDocumentManager.getInstance(project).commitAllDocuments()
                assertNotNull(injection.injectionFixture.injectedElement)

                CodeCompletionHandlerBase(CompletionType.BASIC).invokeCompletion(project, editor, 1)
                assertNotNull(LookupManager.getActiveLookup(editor))
            }
        }
    }

    @OptIn(KaAllowAnalysisOnEdt::class)
    @Test
    fun testEnterInEmptyInjectedRawStringKeepsInjectedFileValid(): Unit = timeoutRunBlocking {
        myFixture.configureByText(
            "a.kt",
            "fun reported01() {\n" +
            "    // language=kotlin\n" +
            "    val kotlinCode = \"\"\"<caret>\"\"\"\n" +
            "}\n"
        )
        withContext(Dispatchers.EDT) {
            allowAnalysisOnEdt {
                PsiDocumentManager.getInstance(myFixture.project).commitAllDocuments()
                assertNotNull(injection.injectionFixture.injectedElement)
                myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
                PsiDocumentManager.getInstance(myFixture.project).commitAllDocuments()
                assertNotNull(injection.injectionFixture.injectedElement)
                myFixture.checkResult(
                    "fun reported01() {\n" +
                    "    // language=kotlin\n" +
                    "    val kotlinCode = \"\"\"\n" +
                    "        <caret>\n" +
                    "    \"\"\".trimIndent()\n" +
                    "}\n"
                )
            }
        }
    }

    private fun assertKDocInjectionPresent(text: String, language: Language): Unit = timeoutRunBlocking {
        myFixture.configureByText("a.kt", text.trimIndent())

        myFixture.checkHighlighting()

        val expectedLanguage = readAction {
            injection.injectionFixture.getAllInjections().mapTo(hashSetOf()) { it.second.language }.singleOrNull()
        }
        assertEquals(language, expectedLanguage, "Wrong injection language")
    }

    @Test
    fun testInjectionLanguageOnString() {
        injection.doInjectLanguageOrReferenceTest(
            before = """
            fun bar(){ val code = "fun foo() { <caret> }" }
        """.trimIndent(),
            after = """
            import org.intellij.lang.annotations.Language

            fun bar(){ @Language("kotlin") val code = "fun foo() {  }" }
        """.trimIndent()
        )
    }

    @Test
    fun testInjectionLanguageOnStringSplitDeclaration() {
        injection.doInjectLanguageOrReferenceTest(
            before = """
            var code: String? = null
            fun bar(){ code = "fun foo() { <caret> }" }
        """.trimIndent(),
            after = """
            import org.intellij.lang.annotations.Language

            @Language("kotlin")
            var code: String? = null
            fun bar(){ code = "fun foo() {  }" }
        """.trimIndent()
        )
    }

    @Test
    fun testInjectionLanguageOnLibraryDeclaration() {
        injection.doInjectLanguageOrReferenceTest(
            before = """
            val s = buildString { 
                append("<caret>val x = 1")
            }
        """.trimIndent(),
            after = """
            val s = buildString { 
                // language="kotlin"
                append("val x = 1")
            }
        """.trimIndent()
        )
    }

    @Test
    fun testInjectionOnJavaPredefinedMethodWithAnnotation(): Unit = injection.doInjectionPresentTest(
        """
        val test1 = java.util.regex.Pattern.compile("<caret>pattern")
        """,
        RegExpLanguage.INSTANCE.id,
        unInjectShouldBePresent = false
    )

    @Test
    fun testInjectionOnJavaCustomInjectionWithAnnotation() {
        val customInjection = BaseInjection("java")
        customInjection.injectedLanguageId = HTMLLanguage.INSTANCE.id
        val elementPattern = customInjection.compiler.createElementPattern(
            """psiParameter().ofMethod(2, psiMethod().withName("replace").withParameters("int", "int", "java.lang.String").definedInClass("java.lang.StringBuilder"))""",
            "HTML temp rule"
        )
        customInjection.setInjectionPlaces(InjectionPlace(elementPattern, true))

        try {
            Configuration.getInstance().replaceInjections(listOf(customInjection), listOf(), true)

            injection.doInjectionPresentTest(
                """
                val stringBuilder = StringBuilder().replace(0, 0, "<caret><html></html>")
                """,
                HTMLLanguage.INSTANCE.id,
                unInjectShouldBePresent = false
            )
        } finally {
            Configuration.getInstance().replaceInjections(listOf(), listOf(customInjection), true)
        }
    }

    @Test
    fun testInjectionWithCommentOnProperty(): Unit = injection.doInjectionPresentTest(
        """
        //language=file-reference
        val test = "<caret>simple"
        """
    )

    @Test
    fun testInjectionWithUsageOnReceiverWithRuntime(): Unit = injection.doInjectionPresentTest(
        """
        val test = "<caret>some"
        fun foo() = test.toRegex()
        """,
        languageId = RegExpLanguage.INSTANCE.id, unInjectShouldBePresent = false
    )

    @Test
    fun testInjectionWithUsageInParameterWithRuntime(): Unit = injection.doInjectionPresentTest(
        """
        val test = "<caret>some"
        fun foo() = Regex(test)
        """,
        languageId = RegExpLanguage.INSTANCE.id, unInjectShouldBePresent = false
    )

    @Test
    fun testNoInjectionThoughSeveralAssignmentsWithRuntime(): Unit = injection.assertNoInjection(
        """
        val first = "<caret>some"
        val test = first
        fun foo() = Regex(test)
        """
    )

    @Test
    fun testInjectionWithMultipleCommentsOnFun(): Unit = injection.doInjectionPresentTest(
        """
        // Some comment
        // Other comment
        //language=file-reference
        fun test() = "<caret>simple"
        """
    )

    @Test
    fun testInjectionWithAnnotationOnPropertyWithAnnotation(): Unit = injection.doInjectionPresentTest(
        """
        @org.intellij.lang.annotations.Language("file-reference")
        val test = "<caret>simple"
        """
    )

    @Test
    fun testInjectWithCommentOnProperty(): Unit = injection.doFileReferenceInjectTest(
        """
        val test = "<caret>simple"
        """,
        """
        import org.intellij.lang.annotations.Language
        
        @Language("file-reference")
        val test = "simple"
        """
    )

    @Test
    fun testInjectWithCommentOnCommentedProperty(): Unit = injection.doFileReferenceInjectTest(
        """
        // Hello
        val test = "<caret>simple"
        """,
        """
        import org.intellij.lang.annotations.Language
        
        // Hello
        @Language("file-reference")
        val test = "simple"
        """
    )

    @Test
    fun testInjectWithCommentOnPropertyWithKDoc(): Unit = injection.doFileReferenceInjectTest(
        """
        /**
         * Hi
         */
        val test = "<caret>simple"
        """,
        """
        import org.intellij.lang.annotations.Language
        
        /**
         * Hi
         */
        @Language("file-reference")
        val test = "<caret>simple"
        """
    )

    @Test
    fun testInjectWithCommentOnExpression(): Unit = injection.doFileReferenceInjectTest(
        """
        fun test() {
            "<caret>"
        }
        """,
        """
        fun test() {
            // language="file-reference"
            "<caret>"
        }
        """
    )

    @Test
    fun testInjectWithCommentOnDeepExpression(): Unit = injection.doFileReferenceInjectTest(
        """
        fun test() {
            "" + "<caret>"
        }
        """,
        """
        fun test() {
            "" + "<caret>"
        }
        """
    )

    @Test
    fun testInjectOnPropertyWithAnnotation(): Unit = injection.doFileReferenceInjectTest(
        """
        val test = "<caret>simple"
        """,
        """
        import org.intellij.lang.annotations.Language
        
        @Language("file-reference")
        val test = "simple"
        """
    )

    @Test
    fun testInjectWithOnExpressionWithAnnotation(): Unit = injection.doFileReferenceInjectTest(
        """
        fun test() {
            "<caret>"
        }
        """,
        """
        fun test() {
            // language="file-reference"
            "<caret>"
        }
        """
    )

    // TODO: add test for non-default language annotation

    @Test
    fun testRemoveInjectionWithAnnotation(): Unit = injection.doRemoveInjectionTest(
        """
        import org.intellij.lang.annotations.Language
        
        @Language("file-reference")
        val test = "<caret>simple"
        """,
        """
        import org.intellij.lang.annotations.Language
        
        val test = "simple"
        """
    )

    @Test
    fun testRemoveInjectionWithComment(): Unit = injection.doRemoveInjectionTest(
        """
        //language=file-reference
        val test = "<caret>simple"
        """,
        """
        val test = "simple"
        """
    )

    @Test
    fun testRemoveInjectionWithCommentNotFirst(): Unit = injection.doRemoveInjectionTest(
        """
        // Some comment. To do a language injection, add a line comment language=some instruction.
        //   language=file-reference
        val test = "<caret>simple"
        """,
        """
        // Some comment. To do a language injection, add a line comment language=some instruction.
        val test = "simple"
        """
    )

    @Test
    fun testRemoveInjectionWithCommentAfterKDoc(): Unit = injection.doRemoveInjectionTest(
        """
        /**Property*/
        // language=file-reference
        val test = "<caret>simple"
        """,
        """
        /**Property*/
        val test = "simple"
        """
    )

    @Test
    fun testRemoveInjectionWithCommentInExpression(): Unit = injection.doRemoveInjectionTest(
        """
        fun test() {
            // This is my favorite part
            // language=RegExp
            "<caret>something"
        }
        """,
        """
        fun test() {
            // This is my favorite part
            "something"
        }
        """
    )

    @Test
    fun testInjectionWithUsageInFunctionWithMarkedParameterWithAnnotation(): Unit = injection.doInjectionPresentTest(
        """
        import org.intellij.lang.annotations.Language

        val v = "<caret>some"

        fun foo(@Language("HTML") s: String) {}

        fun other() { foo(v) }
        """,
        languageId = HTMLLanguage.INSTANCE.id, unInjectShouldBePresent = false
    )

    @Test
    fun testInjectionOfCustomParameterWithAnnotation(): Unit = injection.doInjectionPresentTest(
        """
        import org.intellij.lang.annotations.Language

        fun foo(@Language("HTML") s: String) {}

        fun other() { foo("<caret>some") }
        """,
        languageId = HTMLLanguage.INSTANCE.id, unInjectShouldBePresent = false
    )

    @Test
    fun testInjectionOfCustomParameterInConstructorWithAnnotation(): Unit = injection.doInjectionPresentTest(
        """
        import org.intellij.lang.annotations.Language

        class Test(@Language("HTML") val s: String)

        fun other() { Test("<caret>some") }
        """,
        languageId = HTMLLanguage.INSTANCE.id, unInjectShouldBePresent = false
    )

    @Test
    fun testInjectionOfCustomParameterDefaultCallWithAnnotation(): Unit = injection.doInjectionPresentTest(
        """
        import org.intellij.lang.annotations.Language

        fun foo(@Language("HTML") s: String) {}

        fun other() { foo(s = "<caret>some") }
        """,
        languageId = HTMLLanguage.INSTANCE.id, unInjectShouldBePresent = false
    )

    @Test
    fun testInjectionOfCustomParameterInJavaConstructorWithAnnotationWithAnnotation(): Unit = injection.doInjectionPresentTest(
        """
        fun bar() { Test("<caret>some") }
        """,
        javaText =
        """
        import org.intellij.lang.annotations.Language;

        public class Test {
            public Test(@Language("HTML") String str) {}
        }
        """,
        languageId = HTMLLanguage.INSTANCE.id, unInjectShouldBePresent = false
    )

    @Test
    fun testInjectionOffCustomParameterInEnumConstructorWithAnnotation(): Unit = injection.doInjectionPresentTest(
        """
        import org.intellij.lang.annotations.Language

        enum class Test(@Language("HTML") val s: String){
          ONE("<caret>some")
        }
        """,
        languageId = HTMLLanguage.INSTANCE.id, unInjectShouldBePresent = false
    )

    @Test
    fun testInjectionOfCustomParameterJavaWithAnnotation(): Unit = injection.doInjectionPresentTest(
        """
        fun bar() { Test.foo("<caret>some") }
        """,
        javaText =
        """
        import org.intellij.lang.annotations.Language;

        public class Test {
            public static void foo(@Language("HTML") String str) {}
        }
        """,
        languageId = HTMLLanguage.INSTANCE.id, unInjectShouldBePresent = false
    )

    @Test
    fun testInjectionOnInterpolationWithAnnotation(): Unit = injection.doInjectionPresentTest(
        """
        val b = 2

        @org.intellij.lang.annotations.Language("HTML")
        val test = "<caret>simple${'$'}{b}.kt"
        """,
        unInjectShouldBePresent = false,
        shreds = listOf(
            ShredInfo(range(0, 6), hostRange = range(1, 7)),
            ShredInfo(range(6, 21), hostRange = range(11, 14), prefix = "missingValue")
        ),
        injectedText = "simplemissingValue.kt"
    )

    @Test
    fun testInjectionOnInterpolatedStringWithComment(): Unit = injection.doInjectionPresentTest(
        """
        val some = 42
        // language=HTML
        val test = "<ht<caret>ml>${'$'}some</html>"
        """,
        languageId = HTMLLanguage.INSTANCE.id, unInjectShouldBePresent = false,
        shreds = listOf(
            ShredInfo(range(0, 6), hostRange = range(1, 7)),
            ShredInfo(range(6, 17), hostRange = range(12, 19), prefix = "some")
        ),
        injectedText = "<html>some</html>"
    )

    @Test
    fun testEditorShortShreadsInInterpolatedInjection(): Unit = injection.doInjectionPresentTest(
        """
        val s = 42
        // language=TEXT
        val test = "${'$'}s <caret>text ${'$'}s${'$'}{s}${'$'}s text ${'$'}s"
        """,
        languageId = PlainTextLanguage.INSTANCE.id, unInjectShouldBePresent = false,
        shreds = listOf(
            ShredInfo(range(0, 0), hostRange = range(1, 1)),
            ShredInfo(range(0, 7), hostRange = range(3, 9), prefix = "s"),
            ShredInfo(range(7, 8), hostRange = range(11, 11), prefix = "s"),
            ShredInfo(range(8, 20), hostRange = range(15, 15), prefix = "missingValue"),
            ShredInfo(range(20, 27), hostRange = range(17, 23), prefix = "s"),
            ShredInfo(range(27, 28), hostRange = range(25, 25), prefix = "s")
        ),
        injectedText = "s text smissingValues text s"
    )

    @Test
    fun testEditorShortShreadsInInterpolatedInjectionWithEscapes(): Unit = injection.doInjectionPresentTest(
        """
        const val s = "text1"
        // language=TEXT
        val test = "${'$'}s <caret>text"
        """,
        languageId = PlainTextLanguage.INSTANCE.id, unInjectShouldBePresent = false,
        shreds = listOf(
            ShredInfo(range(0, 0), hostRange = range(1, 1)),
            ShredInfo(range(0, 10), hostRange = range(3, 8), prefix = "text1")
        ),
        injectedText = "text1 text"
    )

    @Test
    fun testEditorLongShreadsInInterpolatedInjection(): Unit = injection.doInjectionPresentTest(
        """
        val s = 42
        // language=TEXT
        val test = "${'$'}{s} <caret>text ${'$'}{s}${'$'}s${'$'}{s} text ${'$'}{s}"
        """,
        languageId = PlainTextLanguage.INSTANCE.id, unInjectShouldBePresent = false,
        shreds = listOf(
            ShredInfo(range(0, 0), hostRange = range(1, 1)),
            ShredInfo(range(0, 18), hostRange = range(5, 11), prefix = "missingValue"),
            ShredInfo(range(18, 30), hostRange = range(15, 15), prefix = "missingValue"),
            ShredInfo(range(30, 31), hostRange = range(17, 17), prefix = "s"),
            ShredInfo(range(31, 49), hostRange = range(21, 27), prefix = "missingValue"),
            ShredInfo(range(49, 61), hostRange = range(31, 31), prefix = "missingValue")
        ),
        injectedText = "missingValue text missingValuesmissingValue text missingValue"
    )

    @Test
    fun testEditorShreadsWithEscapingInjection(): Unit = injection.doInjectionPresentTest(
        """
        // language=TEXT
        val test = "\rte<caret>xt\ttext\n\t"
        """,
        languageId = PlainTextLanguage.INSTANCE.id, unInjectShouldBePresent = false,
        shreds = listOf(
            ShredInfo(range(0, 12), hostRange = range(1, 17))
        )
    )

    @Test
    fun testEditorShreadsInInterpolatedWithEscapingInjection(): Unit = injection.doInjectionPresentTest(
        """
        val s = 1
        // language=TEXT
        val test = "\r${'$'}s te<caret>xt${'$'}s\ttext\n\t"
        """,
        languageId = PlainTextLanguage.INSTANCE.id, unInjectShouldBePresent = false,
        shreds = listOf(
            ShredInfo(range(0, 1), hostRange = range(1, 3)),
            ShredInfo(range(1, 7), hostRange = range(5, 10), prefix = "s"),
            ShredInfo(range(7, 15), hostRange = range(12, 22), prefix = "s")
        )
    )

    @Test
    fun testSuffixPrefixWithAnnotation(): Unit = injection.doInjectionPresentTest(
        """
        @org.intellij.lang.annotations.Language("TEXT", prefix = "abc", suffix = "ghi")
        val test = "<caret>def"
        """,
        languageId = PlainTextLanguage.INSTANCE.id, unInjectShouldBePresent = false,
        shreds = listOf(ShredInfo(range(0, 9), hostRange = range(1, 4), prefix = "abc", suffix = "ghi"))
    )

    @Test
    fun testSuffixPrefixWithCallWithAnnotation(): Unit = injection.doInjectionPresentTest(
        """
        fun highlight(@org.intellij.lang.annotations.Language("TEXT", prefix = "fun __f(it: dynamic) = ", suffix = ";") code: String) {}

        fun test() {
            highlight("<caret>it > 0")
        }
    """,
        languageId = PlainTextLanguage.INSTANCE.id, unInjectShouldBePresent = false,
        shreds = listOf(ShredInfo(range(0, 30), hostRange = range(1, 7), prefix = "fun __f(it: dynamic) = ", suffix = ";"))
    )

    @Test
    fun testSuffixPrefixInComment(): Unit = injection.doInjectionPresentTest(
        """
        // language="TEXT" prefix="abc" suffix=ghi
        val test = "<caret>def"
        """,
        languageId = PlainTextLanguage.INSTANCE.id, unInjectShouldBePresent = false,
        shreds = listOf(ShredInfo(range(0, 9), hostRange = range(1, 4), prefix = "abc", suffix = "ghi"))
    )

    @Test
    fun testSuffixAfterInterpolationInMultiline(): Unit = injection.doInjectionPresentTest(
        """
    //language=TEXT suffix="check"
    val some = 1
    val text = ""${'"'}
      <caret>${'$'}{some}
      ""${'"'} // Position is important! Shouldn't be start of the line.
    """,
        languageId = PlainTextLanguage.INSTANCE.id, unInjectShouldBePresent = false,
        shreds = listOf(
            ShredInfo(range(0, 3), hostRange = range(3, 6), prefix = "", suffix = ""),
            ShredInfo(range(3, 23), hostRange = range(13, 16), prefix = "missingValue", suffix = "check")
        )
    )

    @Test
    fun testMutation(): Unit = injection.doInjectionPresentTest(
        """
        @org.intellij.lang.annotations.Language("HTML")
        var html = ""

        fun test() {
          html = "<ht<caret>ml></html>"
        }
        """,
        languageId = HTMLLanguage.INSTANCE.id, unInjectShouldBePresent = false,
        injectedText = "<html></html>"
    )

    @Test
    fun testMutationNested(): Unit = injection.doInjectionPresentTest(
        """
        class A { val b: B = B() }
        class B {
            @org.intellij.lang.annotations.Language("HTML")
            var html = ""
        }
        fun test() {
            val a = A()
            a.b.html = "<ht<caret>ml></html>"
        }
        """,
        languageId = HTMLLanguage.INSTANCE.id, unInjectShouldBePresent = false,
        injectedText = "<html></html>"
    )

    @Test
    fun testMutationAbstract(): Unit = injection.doInjectionPresentTest(
        """
        abstract class A {
            @org.intellij.lang.annotations.Language("HTML")
            var html: String
        }
        fun A.test() {
          html = "<ht<caret>ml></html>"
        }
        """,
        languageId = HTMLLanguage.INSTANCE.id, unInjectShouldBePresent = false,
        injectedText = "<html></html>"
    )

    @Test
    fun testPlusEqMutation(): Unit = injection.doInjectionPresentTest(
        """
        @org.intellij.lang.annotations.Language("TEXT")
        var text = "hello"

        fun test() {
          text += "wor<caret>ld"
        }
        """,
        languageId = PlainTextLanguage.INSTANCE.id, unInjectShouldBePresent = false,
        injectedText = "world"
    )

    @Test
    fun testJavaAnnotationsPattern() {
        myFixture.addClass(
            """
            @interface Matches { String value(); }
            """
        )

        injection.doAnnotationInjectionTest(
            injectedLanguage = RegExpLanguage.INSTANCE.id,
            pattern = """psiMethod().withName("value").withParameters().definedInClass("Matches")""",
            kotlinCode = """
                                    @Matches("[A-Z]<caret>[a-z]+")
                                    val name = "John"
                                """
        )
    }

    @Test
    fun testKotlinAnnotationsPattern() {
        injection.doAnnotationInjectionTest(
            patternLanguage = "kotlin",
            injectedLanguage = RegExpLanguage.INSTANCE.id,
            pattern = """kotlinParameter().ofFunction(0, kotlinFunction().withName("Matches").definedInClass("Matches"))""",
            kotlinCode = """
                    annotation class Matches(val pattern: String)

                    @Matches("[A-Z]<caret>[a-z]+")
                    val name = "John"
                                """
        )
    }

    @Test
    fun testKotlinNestedAnnotationsPattern() {
        injection.doAnnotationInjectionTest(
            patternLanguage = "kotlin",
            injectedLanguage = RegExpLanguage.INSTANCE.id,
            pattern = """kotlinParameter().ofFunction(0, kotlinFunction().withName("Matches").definedInClass("Matches"))""",
            kotlinCode = """
                    annotation class Matches(val pattern: String)
                    annotation class ManyMatches(val patterns: Array<Matches>)

                    @ManyMatches(patterns = [Matches("[A-Z]<caret>[a-z]+")])
                    val name = "John"
                                """
        )
    }

    @Test
    fun testKotlinAnnotationsPatternNamed() {
        injection.doAnnotationInjectionTest(
            patternLanguage = "kotlin",
            injectedLanguage = RegExpLanguage.INSTANCE.id,
            pattern = """kotlinParameter().ofFunction(0, kotlinFunction().withName("Matches").definedInClass("Matches"))""",
            kotlinCode = """
                    annotation class Matches(val pattern: String)

                    @Matches(pattern = "[A-Z]<caret>[a-z]+")
                    val name = "John"
                                """
        )
    }

    @Test
    fun testKotlinAnnotationsPatternNamedArrayLiteral() {
        injection.doAnnotationInjectionTest(
            patternLanguage = "kotlin",
            injectedLanguage = RegExpLanguage.INSTANCE.id,
            pattern = """kotlinParameter().ofFunction(0, kotlinFunction().withName("Matches").definedInClass("Matches"))""",
            kotlinCode = """
                    annotation class Matches(val pattern: Array<String>)

                    @Matches(pattern = ["[A-Z]<caret>[a-z]+"])
                    val name = "John"
                                """
        )
    }

    @Test
    fun testKotlinAnnotationsPatternNamedArray() {
        injection.doAnnotationInjectionTest(
            patternLanguage = "kotlin",
            injectedLanguage = RegExpLanguage.INSTANCE.id,
            pattern = """kotlinParameter().ofFunction(0, kotlinFunction().withName("Matches").definedInClass("Matches"))""",
            kotlinCode = """
                    annotation class Matches(val pattern: Array<String>)

                    @Matches(pattern = arrayOf("[A-Z]<caret>[a-z]+"))
                    val name = "John"
                                """
        )
    }

    @Test
    fun testInjectionInJavaAnnotation() {

        myFixture.addClass(
            """
            @interface InHtml {
                String value();
            }
            """
        )

        injection.doAnnotationInjectionTest(
            injectedLanguage = HTMLLanguage.INSTANCE.id,
            pattern = """psiMethod().withName("value").withParameters().definedInClass("InHtml")""",
            kotlinCode = """
                                @InHtml("<htm<caret>l></html>")
                                fun foo() {
                                }
                                """,
            additionalAsserts = { assertThat(myFixture.complete(CompletionType.BASIC).flatMap { it.allLookupStrings }).containsExactlyInAnyOrder("html") }
        )

    }

    @Test
    fun testInjectionInJavaAnnotationWithNamedParam() {
        myFixture.addClass(
            """
                        package myinjection;

                        @interface InHtml {
                        String html();
                        }
                        """
        )
        injection.doAnnotationInjectionTest(
            injectedLanguage = HTMLLanguage.INSTANCE.id,
            pattern = """psiMethod().withName("html").withParameters().definedInClass("myinjection.InHtml")""",
            kotlinCode = """
                                        import myinjection.InHtml

                                        @InHtml(html = "<htm<caret>l></html>")
                                        fun foo() {
                                        }
                                        """
        )
    }

    @Test
    fun testInjectionInJavaAnnotationWithNamedParamArray() {
        myFixture.addClass(
            """
                        package myinjection;

                        @interface InHtml {
                        String[] htmls();
                        }
                        """
        )
        injection.doAnnotationInjectionTest(
            injectedLanguage = HTMLLanguage.INSTANCE.id,
            pattern = """psiMethod().withName("htmls").withParameters().definedInClass("myinjection.InHtml")""",
            kotlinCode = """
                                        import myinjection.InHtml

                                        @InHtml(htmls = arrayOf("<br/>", "<htm<caret>l></html>"))
                                        fun foo() {
                                        }
                                        """
        )
    }

    @Test
    fun testInjectionInJavaAnnotationWithNamedParamLiterals() {
        myFixture.addClass(
            """
                        package myinjection;

                        @interface InHtml {
                        String[] htmls();
                        }
                        """
        )
        injection.doAnnotationInjectionTest(
            injectedLanguage = HTMLLanguage.INSTANCE.id,
            pattern = """psiMethod().withName("htmls").withParameters().definedInClass("myinjection.InHtml")""",
            kotlinCode = """
                                        import myinjection.InHtml

                                        @InHtml(htmls = ["<br/>", "<htm<caret>l></html>"])
                                        fun foo() {
                                        }
                                        """
        )
    }

    @Test
    fun testInjectionInJavaNestedAnnotation() {
        myFixture.addClass(
            """
                        package myinjection;

                        public @interface InHtml {
                        String html();
                        }
                        """
        )
        myFixture.addClass(
            """
                        package myinjection;

                        public @interface InHtmls {
                        InHtml[] htmls();
                        }
                        """
        )
        injection.doAnnotationInjectionTest(
            injectedLanguage = HTMLLanguage.INSTANCE.id,
            pattern = """psiMethod().withName("html").withParameters().definedInClass("myinjection.InHtml")""",
            kotlinCode = """
                                        import myinjection.InHtml
                                        import myinjection.InHtmls

                                        @InHtmls(htmls = [InHtml(html = "<htm<caret>l></html>")])
                                        fun foo() {
                                        }
                                        """
        )
    }

    @Test
    fun testInjectionInAliasedJavaAnnotation() {
        myFixture.addClass(
            """
                            @interface InHtml {
                            String html();
                            }
                            """
        )
        injection.doAnnotationInjectionTest(
            injectedLanguage = HTMLLanguage.INSTANCE.id,
            pattern = """psiMethod().withName("html").withParameters().definedInClass("InHtml")""",
            kotlinCode = """
                                            import InHtml as InHtmlAliased

                                            @InHtmlAliased(html = "<htm<caret>l></html>")
                                            fun foo() {
                                            }
                                            """
        )
    }

    @Test
    fun testInjectionOnReturnResultWithAnnotation(): Unit = injection.doInjectionPresentTest(
        """
        import org.intellij.lang.annotations.Language

        @Language("HTML")
        fun htmlProvider(): String {
            return "<ht<caret>ml></html>"
        }
        """,
        languageId = HTMLLanguage.INSTANCE.id, unInjectShouldBePresent = false
    )

    @Test
    fun testInjectionOnReturnResultWithElvisWithAnnotation(): Unit = injection.doInjectionPresentTest(
        """
        import org.intellij.lang.annotations.Language

        @Language("HTML")
        fun htmlProvider(arg: String?): String {
            return arg ?: "<ht<caret>ml></html>"
        }
        """,
        languageId = HTMLLanguage.INSTANCE.id, unInjectShouldBePresent = false
    )

    @Test
    fun testInjectionOnReturnResultWithIfWithAnnotation(): Unit = injection.doInjectionPresentTest(
        """
        import org.intellij.lang.annotations.Language

        @Language("HTML")
        fun htmlProvider(arg: String?): String {
            return if (arg == null) "<div>" else "<ht<caret>ml></html>"
        }
        """,
        languageId = HTMLLanguage.INSTANCE.id, unInjectShouldBePresent = false
    )

    @Test
    fun testInjectionExpressionBodyWithAnnotation(): Unit = injection.doInjectionPresentTest(
        """
        import org.intellij.lang.annotations.Language

        @Language("HTML")
        fun htmlProvider() = "<ht<caret>ml></html>"
        """,
        languageId = HTMLLanguage.INSTANCE.id, unInjectShouldBePresent = false
    )

    @Test
    fun testInjectionExpressionBodyElvisWithAnnotation(): Unit = injection.doInjectionPresentTest(
        """
        import org.intellij.lang.annotations.Language

        @Language("HTML")
        fun htmlProvider(arg: String?) = arg ?: "<ht<caret>ml></html>"
        """,
        languageId = HTMLLanguage.INSTANCE.id, unInjectShouldBePresent = false
    )

    @Test
    fun testInjectionWithUsageInFunctionWithMarkedSecondNamedParameterWithAnnotation(): Unit = injection.doInjectionPresentTest(
        """
        import org.intellij.lang.annotations.Language

        fun foo(@Language("XML") a: String = "", @Language("HTML") b: String = "") {}

        fun other() { foo(b = "some<caret>") }
        """,
        languageId = HTMLLanguage.INSTANCE.id, unInjectShouldBePresent = false
    )

    @Test
    fun testInjectionWithUsageInFunctionWithMarkedFirstNamedParameterWithAnnotation(): Unit = injection.doInjectionPresentTest(
        """
        import org.intellij.lang.annotations.Language

        fun foo(@Language("XML") a: String = "", @Language("HTML") b: String = "") {}

        fun other() { foo(a = "some<caret>") }
        """,
        languageId = XMLLanguage.INSTANCE.id, unInjectShouldBePresent = false
    )

    @Test
    fun testParenthesizedTrimIndentInFragmentEditor() {
        checkParenthesizedTrim("trimIndent()", parentheses = 2)
    }

    @Test
    fun testParenthesizedTrimMarginInFragmentEditor() {
        checkParenthesizedTrim("trimMargin()", marginPrefix = "|")
    }

    @Test
    fun testParenthesizedTrimMarginWithCustomPrefixInFragmentEditor() {
        checkParenthesizedTrim("trimMargin(\">\")", marginPrefix = ">", parentheses = 2)
    }

    private fun checkParenthesizedTrim(trimCall: String, marginPrefix: String = "", parentheses: Int = 1) {
        injection.runOnEdtWithAnalysis {
            val openingParentheses = "(".repeat(parentheses)
            val closingParentheses = ")".repeat(parentheses)
            myFixture.configureByText(
                "Foo.kt",
                """
                    import org.intellij.lang.annotations.Language

                    fun foo(@Language("JSON") json: String) {}

                    fun bar() {
                        foo($openingParentheses""${'"'}
                            $marginPrefix{
                            $marginPrefix  "abc": 1<caret>
                            $marginPrefix}
                        ""${'"'}$closingParentheses.$trimCall)
                    }
                """.trimIndent()
            )

            assertEquals("{\n  \"abc\": 1\n}", injection.injectionFixture.openInFragmentEditor().file.text)
        }
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
