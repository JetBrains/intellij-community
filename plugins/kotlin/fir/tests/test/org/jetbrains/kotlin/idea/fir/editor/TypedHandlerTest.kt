// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.editor

import com.intellij.openapi.application.EDT
import com.intellij.psi.codeStyle.CodeStyleSettings
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.base.test.configureCodeStyleAndRun
import org.jetbrains.kotlin.idea.editor.KotlinEditorOptions
import org.jetbrains.kotlin.idea.formatter.KotlinObsoleteStyleGuide
import org.jetbrains.kotlin.idea.formatter.kotlinCommonSettings
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class TypedHandlerTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    private val dollar = '$'

    @Test
    fun testTypeStringTemplateStart(): Unit = doTypeTest(
        '{',
        """val x = "$<caret>" """,
        """val x = "$dollar{}" """
    )

    @Test
    fun testAutoIndentGetter(): Unit = doTypeTest(
        ch = '(',
        beforeText = """
            val i: Int
            get<caret>
        """.trimIndent(),
        afterText = """
            val i: Int
                get(<caret>)
        """.trimIndent(),
    )

    @Test
    fun testAutoIndentSetter(): Unit = doTypeTest(
        ch = '(',
        beforeText = """
            var i: Int
            set<caret>
        """.trimIndent(),
        afterText = """
            var i: Int
                set(<caret>)
        """.trimIndent(),
    )

    @Test
    fun testAutoIndentSetterAndGetter(): Unit = doTypeTest(
        ch = '(',
        beforeText = """
            var i: Int
                get() = 42
            set<caret>
        """.trimIndent(),
        afterText = """
            var i: Int
                get() = 42
                set(<caret>)
        """.trimIndent(),
    )

    @Test
    fun testAutoIndentSetterAndGetter2(): Unit = doTypeTest(
        ch = '(',
        beforeText = """
            var i: Int
                get() = 42
                set<caret>
        """.trimIndent(),
        afterText = """
            var i: Int
                get() = 42
                set(<caret>)
        """.trimIndent(),
    )

    @Test
    fun testAutoIndentGetterWithModifierBefore(): Unit = doTypeTest(
        ch = '(',
        beforeText = """
            val i: Int
            private get<caret>
        """.trimIndent(),
        afterText = """
            val i: Int
                private get(<caret>)
        """.trimIndent(),
    )

    @Test
    fun testAutoIndentSetterWithModifierBefore(): Unit = doTypeTest(
        ch = '(',
        beforeText = """
            var i: Int
            private set<caret>
        """.trimIndent(),
        afterText = """
            var i: Int
                private set(<caret>)
        """.trimIndent(),
    )

    @Test
    fun testAutoIndentRightOpenBrace(): Unit = doTypeTest(
        '{',

        "fun test() {\n" +
                "<caret>\n" +
                "}",

        "fun test() {\n" +
                "    {<caret>}\n" +
                "}"
    )

    @Test
    fun testAutoIndentLeftOpenBrace(): Unit = doTypeTest(
        '{',

        "fun test() {\n" +
                "      <caret>\n" +
                "}",

        "fun test() {\n" +
                "    {<caret>}\n" +
                "}"
    )

    @Test
    fun testTypeStringTemplateStartWithCloseBraceAfter(): Unit = doTypeTest(
        '{',
        """fun foo() { "$<caret>" }""",
        """fun foo() { "$dollar{}" }"""
    )

    @Test
    fun testTypeStringTemplateStartBeforeStringWithExistingDollar(): Unit = doTypeTest(
        '{',
        """fun foo() { "$<caret>something" }""",
        """fun foo() { "$dollar{something" }"""
    )

    @Test
    fun testTypeStringTemplateStartBeforeStringWithNoDollar(): Unit = doTypeTest(
        "$dollar{",
        """fun foo() { "<caret>something" }""",
        """fun foo() { "$dollar{<caret>}something" }"""
    )

    @Test
    fun testTypeStringTemplateWithUnmatchedBrace(): Unit = doTypeTest(
        "$dollar{",
        """val a = "<caret>bar}foo"""",
        """val a = "$dollar{<caret>bar}foo""""
    )

    @Test
    fun testTypeStringTemplateWithUnmatchedBraceComplex(): Unit = doTypeTest(
        "$dollar{",
        """val a = "<caret>bar + more}foo"""",
        """val a = "$dollar{<caret>}bar + more}foo""""
    )

    @Test
    fun testTypeStringTemplateStartInStringWithBraceLiterals(): Unit = doTypeTest(
        "$dollar{",
        """val test = "{ code <caret>other }"""",
        """val test = "{ code $dollar{<caret>}other }""""
    )

    @Test
    fun testTypeStringTemplateStartInEmptyString(): Unit = doTypeTest(
        '{',
        """fun foo() { "$<caret>" }""",
        """fun foo() { "$dollar{<caret>}" }"""
    )

    @Test
    fun testKT3575(): Unit = doTypeTest(
        '{',
        """val x = "$<caret>]" """,
        """val x = "$dollar{}]" """
    )

    @Test
    fun testAutoCloseRawStringInEnd(): Unit = doTypeTest(
        '"',
        """val x = ""<caret>""",
        """val x = ""${'"'}<caret>""${'"'}"""
    )

    @Test
    fun testNoAutoCloseRawStringInEnd(): Unit = doTypeTest(
        '"',
        """val x = ""${'"'}<caret>""",
        """val x = ""${'"'}""""
    )

    @Test
    fun testAutoCloseRawStringInMiddle(): Unit = doTypeTest(
        '"',
        """
            val x = ""<caret>
            val y = 12
            """.trimIndent(),
        """
            val x = ""${'"'}<caret>""${'"'}
            val y = 12
            """.trimIndent()
    )

    @Test
    fun testNoAutoCloseBetweenMultiQuotes(): Unit = doTypeTest(
        '"',
        """val x = ""${'"'}<caret>${'"'}""/**/""",
        """val x = ""${'"'}${'"'}<caret>""/**/"""
    )

    @Test
    fun testNoAutoCloseBetweenMultiQuotes1(): Unit = doTypeTest(
        '"',
        """val x = ""${'"'}"<caret>"${'"'}/**/""",
        """val x = ""${'"'}""<caret>${'"'}/**/"""
    )

    @Test
    fun testNoAutoCloseAfterEscape(): Unit = doTypeTest(
        '"',
        """val x = "\""<caret>""",
        """val x = "\""${'"'}<caret>""""
    )

    @Test
    fun testAutoCloseBraceInFunctionDeclaration(): Unit = doTypeTest(
        '{',
        "fun foo() <caret>",
        "fun foo() {<caret>}"
    )

    @Test
    fun testAutoCloseBraceInLocalFunctionDeclaration(): Unit = doTypeTest(
        '{',

        "fun foo() {\n" +
                "    fun bar() <caret>\n" +
                "}",

        "fun foo() {\n" +
                "    fun bar() {<caret>}\n" +
                "}"
    )

    @Test
    fun testAutoCloseBraceInAssignment(): Unit = doTypeTest(
        '{',
        "fun foo() {\n" +
                "    val a = <caret>\n" +
                "}",

        "fun foo() {\n" +
                "    val a = {<caret>}\n" +
                "}"
    )

    @Test
    fun testDoNotAutoCloseBraceInUnfinishedIfSurroundOnSameLine(): Unit = doTypeTest(
        '{',

        "fun foo() {\n" +
                "    if() <caret>foo()\n" +
                "}",

        "fun foo() {\n" +
                "    if() {foo()\n" +
                "}"
    )

    @Test
    fun testDoNotAutoCloseBraceInUnfinishedElseSurroundOnSameLine(): Unit = doTypeTest(
        '{',

        "fun foo() {\n" +
                "    if(true) {} else <caret>foo()\n" +
                "}",

        "fun foo() {\n" +
                "    if(true) {} else {foo()\n" +
                "}"
    )

    @Test
    fun testDoNotAutoCloseBraceInUnfinishedTryOnSameLine(): Unit = doTypeTest(
        '{',

        "fun foo() {\n" +
                "    try <caret>foo()\n" +
                "}",

        "fun foo() {\n" +
                "    try {foo()\n" +
                "}"
    )

    @Test
    fun testDoNotAutoCloseBraceInUnfinishedCatchOnSameLine(): Unit = doTypeTest(
        '{',

        "fun foo() {\n" +
                "    try {} catch (e: Exception) <caret>foo()\n" +
                "}",

        "fun foo() {\n" +
                "    try {} catch (e: Exception) {foo()\n" +
                "}"
    )

    @Test
    fun testDoNotAutoCloseBraceInUnfinishedFinallyOnSameLine(): Unit = doTypeTest(
        '{',

        "fun foo() {\n" +
                "    try {} catch (e: Exception) finally <caret>foo()\n" +
                "}",

        "fun foo() {\n" +
                "    try {} catch (e: Exception) finally {foo()\n" +
                "}"
    )

    @Test
    fun testDoNotAutoCloseBraceInUnfinishedWhileSurroundOnSameLine(): Unit = doTypeTest(
        '{',

        "fun foo() {\n" +
                "    while() <caret>foo()\n" +
                "}",

        "fun foo() {\n" +
                "    while() {foo()\n" +
                "}"
    )

    @Test
    fun testDoNotAutoCloseBraceInUnfinishedWhileSurroundOnNewLine(): Unit = doTypeTest(
        '{',

        "fun foo() {\n" +
                "    while()\n" +
                "<caret>\n" +
                "    foo()\n" +
                "}",

        "fun foo() {\n" +
                "    while()\n" +
                "    {\n" +
                "    foo()\n" +
                "}"
    )

    @Test
    fun testDoNotAutoCloseBraceInUnfinishedIfSurroundOnOtherLine(): Unit = doTypeTest(
        '{',

        "fun foo() {\n" +
                "    if(true) <caret>\n" +
                "    foo()\n" +
                "}",

        "fun foo() {\n" +
                "    if(true) {<caret>\n" +
                "    foo()\n" +
                "}"
    )

    @Test
    fun testDoNotAutoCloseBraceInUnfinishedElseSurroundOnOtherLine(): Unit = doTypeTest(
        '{',

        "fun foo() {\n" +
                "    if(true) {} else <caret>\n" +
                "    foo()\n" +
                "}",

        "fun foo() {\n" +
                "    if(true) {} else {<caret>\n" +
                "    foo()\n" +
                "}"
    )

    @Test
    fun testDoNotAutoCloseBraceInUnfinishedTryOnOtherLine(): Unit = doTypeTest(
        '{',

        "fun foo() {\n" +
                "    try <caret>\n" +
                "    foo()\n" +
                "}",

        "fun foo() {\n" +
                "    try {<caret>\n" +
                "    foo()\n" +
                "}"
    )

    @Test
    fun testDoNotAutoCloseBraceInUnfinishedIfSurroundOnNewLine(): Unit = doTypeTest(
        '{',

        "fun foo() {\n" +
                "    if(true)\n" +
                "        <caret>\n" +
                "    foo()\n" +
                "}",

        "fun foo() {\n" +
                "    if(true)\n" +
                "    {<caret>\n" +
                "    foo()\n" +
                "}"
    )

    @Test
    fun testDoNotAutoCloseBraceInUnfinishedElseSurroundOnNewLine(): Unit = doTypeTest(
        '{',

        "fun foo() {\n" +
                "    if(true) {} else\n" +
                "        <caret>\n" +
                "    foo()\n" +
                "}",

        "fun foo() {\n" +
                "    if(true) {} else\n" +
                "    {<caret>\n" +
                "    foo()\n" +
                "}"
    )

    @Test
    fun testDoNotAutoCloseBraceInUnfinishedTryOnNewLine(): Unit = doTypeTest(
        '{',

        "fun foo() {\n" +
                "    try\n" +
                "        <caret>\n" +
                "    foo()\n" +
                "}",

        "fun foo() {\n" +
                "    try\n" +
                "    {<caret>\n" +
                "    foo()\n" +
                "}"
    )

    @Test
    fun testAutoCloseBraceInsideFor(): Unit = doTypeTest(
        '{',

        "fun foo() {\n" +
                "    for (elem in some.filter <caret>) {\n" +
                "    }\n" +
                "}",

        "fun foo() {\n" +
                "    for (elem in some.filter {<caret>}) {\n" +
                "    }\n" +
                "}"
    )

    @Test
    fun testAutoCloseBraceInsideForAfterCloseParen(): Unit = doTypeTest(
        '{',

        "fun foo() {\n" +
                "    for (elem in some.foo(true) <caret>) {\n" +
                "    }\n" +
                "}",

        "fun foo() {\n" +
                "    for (elem in some.foo(true) {<caret>}) {\n" +
                "    }\n" +
                "}"
    )

    @Test
    fun testAutoCloseBraceBeforeIf(): Unit = doTypeTest(
        '{',

        "fun foo() {\n" +
                "    <caret>if (true) {}\n" +
                "}",

        "fun foo() {\n" +
                "    {<caret>if (true) {}\n" +
                "}"
    )

    @Test
    fun testAutoCloseBraceInIfCondition(): Unit = doTypeTest(
        '{',

        "fun foo() {\n" +
                "    if (some.hello (12) <caret>)\n" +
                "}",

        "fun foo() {\n" +
                "    if (some.hello (12) {<caret>})\n" +
                "}"
    )

    @Test
    fun testInsertSpaceAfterRightBraceOfNestedLambda(): Unit = doTypeTest(
        '{',
        "val t = Array(100) { Array(200) <caret>}",
        "val t = Array(100) { Array(200) {<caret>} }"
    )

    @Test
    fun testAutoInsertParenInStringLiteral(): Unit = doTypeTest(
        '(',
        """fun f() { println("$dollar{f<caret>}") }""",
        """fun f() { println("$dollar{f(<caret>)}") }"""
    )

    @Test
    fun testAutoInsertParenInCode(): Unit = doTypeTest(
        '(',
        """fun f() { val a = f<caret> }""",
        """fun f() { val a = f(<caret>) }"""
    )

    @Test
    fun testTypeLtInFunDeclaration(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doLtGtTest("fun <caret>")
    }

    @Test
    fun testTypeLtInOngoingConstructorCall(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doLtGtTest("fun test() { Collection<caret> }")
    }

    @Test
    fun testTypeLtInClassDeclaration(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doLtGtTest("class Some<caret> {}")
    }

    @Test
    fun testTypeLtInPropertyType(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doLtGtTest("val a: List<caret> ")
    }

    @Test
    fun testTypeLtInExtensionFunctionReceiver(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doLtGtTest("fun <T> Collection<caret> ")
    }

    @Test
    fun testTypeLtInFunParam(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doLtGtTest("fun some(a : HashSet<caret>)")
    }

    @Test
    fun testTypeLtInClassDeclarationAtEndOfFile(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doLtGtTest("class Some<caret>")
    }

    @Test
    fun testTypeLtInFun(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doLtGtTestNoAutoClose("fun some() { <<caret> }")
    }

    @Test
    fun testTypeLtInLess(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doLtGtTestNoAutoClose("fun some() { val a = 12; a <<caret> }")
    }

    @Test
    fun testColonOfSuperTypeList() {
        doTypeTest(
            ':',
            """
                |open class A
                |class B
                |<caret>
                """,
            """
                |open class A
                |class B
                |    :<caret>
                """
        )
    }

    @Test
    fun testColonOfSuperTypeListInObject() {
        doTypeTest(
            ':',
            """
                |interface A
                |object B
                |<caret>
                """,
            """
                |interface A
                |object B
                |    :<caret>
                """
        )
    }

    @Test
    fun testColonOfSuperTypeListInCompanionObject() {
        doTypeTest(
            ':',
            """
                |interface A
                |class B {
                |    companion object
                |    <caret>
                |}
                """,
            """
                |interface A
                |class B {
                |    companion object
                |        :<caret>
                |}
                """
        )
    }

    @Test
    fun testColonOfSuperTypeListBeforeBody() {
        doTypeTest(
            ':',
            """
                |open class A
                |class B
                |<caret> {
                |}
                """,
            """
                |open class A
                |class B
                |    :<caret> {
                |}
                """
        )
    }

    @Test
    fun testColonOfSuperTypeListNotNullIndent() {
        doTypeTest(
            ':',
            """
                |fun test() {
                |    open class A
                |    class B
                |    <caret>
                |}
                """,
            """
                |fun test() {
                |    open class A
                |    class B
                |        :<caret>
                |}
                """
        )
    }

    @Test
    fun testChainCallContinueWithDot() {
        doTypeTest(
            '.',
            """
                |class Test{ fun test() = this }
                |fun some() {
                |    Test()
                |    <caret>
                |}
                """,
            """
                |class Test{ fun test() = this }
                |fun some() {
                |    Test()
                |            .<caret>
                |}
                """,
            enableKotlinObsoleteCodeStyle,
        )
    }

    @Test
    fun testChainCallContinueWithDotWithOfficialCodeStyle() {
        doTypeTest(
            '.',
            """
                |class Test{ fun test() = this }
                |fun some() {
                |    Test()
                |    <caret>
                |}
                """,
            """
                |class Test{ fun test() = this }
                |fun some() {
                |    Test()
                |        .<caret>
                |}
                """,
        )
    }

    @Test
    fun testChainCallContinueWithSafeCall() {
        doTypeTest(
            '.',
            """
                |class Test{ fun test() = this }
                |fun some() {
                |    Test()
                |    ?<caret>
                |}
                """,
            """
                |class Test{ fun test() = this }
                |fun some() {
                |    Test()
                |            ?.<caret>
                |}
                """,
            enableKotlinObsoleteCodeStyle
        )
    }

    @Test
    fun testChainCallContinueWithSafeCallWithOfficialCodeStyle() {
        doTypeTest(
            '.',
            """
                |class Test{ fun test() = this }
                |fun some() {
                |    Test()
                |    ?<caret>
                |}
                """,
            """
                |class Test{ fun test() = this }
                |fun some() {
                |    Test()
                |            ?.<caret>
                |}
                """,
            enableKotlinObsoleteCodeStyle
        )
    }

    @Test
    fun testContinueWithElvis() {
        doTypeTest(
            ':',
            """
                |fun test(): Any? = null
                |fun some() {
                |    test()
                |    ?<caret>
                |}
            """,
            """
                |fun test(): Any? = null
                |fun some() {
                |    test()
                |            ?:<caret>
                |}
            """,
            enableKotlinObsoleteCodeStyle
        )
    }

    @Test
    fun testContinueWithElvisWithOfficialCodeStyle() {
        doTypeTest(
            ':',
            """
                |fun test(): Any? = null
                |fun some() {
                |    test()
                |    ?<caret>
                |}
            """,
            """
                |fun test(): Any? = null
                |fun some() {
                |    test()
                |        ?:<caret>
                |}
            """
        )
    }

    @Test
    fun testContinueWithOr() {
        doTypeTest(
            '|',
            """
                |fun some() {
                |    if (true
                |    |<caret>)
                |}
            """,
            """
                |fun some() {
                |    if (true
                |            ||<caret>)
                |}
            """,
            enableKotlinObsoleteCodeStyle
        )
    }

    @Test
    fun testContinueWithOrWithOfficialCodeStyle() {
        doTypeTest(
            '|',
            """
                |fun some() {
                |    if (true
                |    |<caret>)
                |}
            """,
            """
                |fun some() {
                |    if (true
                |        ||<caret>)
                |}
            """
        )
    }

    @Test
    fun testContinueWithAnd() {
        doTypeTest(
            '&',
            """
                |fun some() {
                |    val test = true
                |    &<caret>
                |}
            """,
            """
                |fun some() {
                |    val test = true
                |            &&<caret>
                |}
            """
        )
    }

    @Test
    fun testSpaceAroundRange() {
        doTypeTest(
            '.',
            """
                | val test = 1 <caret>
                """,
            """
                | val test = 1 .<caret>
                """
        )
    }

    @Test
    fun testIndentOnFinishedVariableEndAfterEquals() {
        doTypeTest(
            '\n',
            """
                |fun test() {
                |    val a =<caret>
                |    foo()
                |}
                """,
            """
                |fun test() {
                |    val a =
                |            <caret>
                |    foo()
                |}
                """,
            enableKotlinObsoleteCodeStyle
        )
    }

    @Test
    fun testIndentNotFinishedVariableEndAfterEquals() {
        doTypeTest(
            '\n',
            """
                |fun test() {
                |    val a =<caret>
                |}
                """,
            """
                |fun test() {
                |    val a =
                |            <caret>
                |}
                """,
            enableKotlinObsoleteCodeStyle
        )
    }

    @Test
    fun testSmartEnterBetweenOpeningAndClosingBrackets() {
        doTypeTest(
            '\n',
            """
                |fun method(<caret>) {}
                """,
            """
                |fun method(
                |        <caret>
                |) {}
                """
        ) {
            enableKotlinObsoleteCodeStyle(it)
            enableSmartEnter(it)
        }
    }

    private val enableSettingsWithInvertedAlignWhenMultiline: (CodeStyleSettings) -> Unit
        get() = {
            val settings = it.kotlinCommonSettings
            settings.ALIGN_MULTILINE_PARAMETERS = !settings.ALIGN_MULTILINE_PARAMETERS
            settings.ALIGN_MULTILINE_PARAMETERS_IN_CALLS = !settings.ALIGN_MULTILINE_PARAMETERS_IN_CALLS
        }

    @Test
    fun testSmartEnterWithTabsOnConstructorParametersWithInvertedAlignWhenMultiline() {
        doTypeTest(
            '\n',
            """
                |class A(
                |		a: Int,<caret>
                |)
                """,
            """
                |class A(
                |		a: Int,
                |		<caret>
                |)
                """
        ) {
            enableKotlinObsoleteCodeStyle(it)
            enableSettingsWithInvertedAlignWhenMultiline(it)
            enableSmartEnter(it)
            enableTabs(it)
        }
    }

    @Test
    fun testSmartEnterWithTabsInMethodParametersWithInvertedAlignWhenMultiline() {
        doTypeTest(
            '\n',
            """
                |fun method(
                |		arg1: String,<caret>
                |) {}
                """,
            """
                |fun method(
                |		arg1: String,
                |		<caret>
                |) {}
                """
        ) {
            enableKotlinObsoleteCodeStyle(it)
            enableSettingsWithInvertedAlignWhenMultiline(it)
            enableSmartEnter(it)
            enableTabs(it)
        }
    }

    @Test
    fun testSmartEnterBetweenOpeningAndClosingBracketsWithInvertedAlignWhenMultiline() {
        doTypeTest(
            '\n',
            """
                       |fun method(<caret>) {}
                       """,
            """
                       |fun method(
                       |        <caret>
                       |) {}
                       """
        ) {
            enableKotlinObsoleteCodeStyle(it)
            enableSettingsWithInvertedAlignWhenMultiline(it)
            enableSmartEnter(it)
        }
    }

    @Test
    fun testValInserterOnClass(): Unit =
        testValInserter(',', """data class xxx(val x: Int<caret>)""", """data class xxx(val x: Int,<caret>)""")

    @Test
    fun testValInserterOnSimpleDataClass(): Unit =
        testValInserter(',', """data class xxx(x: Int<caret>)""", """data class xxx(val x: Int,<caret>)""")

    @Test
    fun testValInserterOnValWithComment(): Unit =
        testValInserter(',', """data class xxx(x: Int /*comment*/ <caret>)""", """data class xxx(val x: Int /*comment*/ ,<caret>)""")

    @Test
    fun testValInserterOnValWithInitializer(): Unit =
        testValInserter(',', """data class xxx(x: Int = 2<caret>)""", """data class xxx(val x: Int = 2,<caret>)""")

    @Test
    fun testValInserterOnValWithInitializerWithOutType(): Unit =
        testValInserter(',', """data class xxx(x = 2<caret>)""", """data class xxx(x = 2,<caret>)""")

    @Test
    fun testValInserterOnValWithGenericType(): Unit =
        testValInserter(',', """data class xxx(x: A<B><caret>)""", """data class xxx(val x: A<B>,<caret>)""")

    @Test
    fun testValInserterOnValWithNoType(): Unit =
        testValInserter(',', """data class xxx(x<caret>)""", """data class xxx(x,<caret>)""")

    @Test
    fun testValInserterOnValWithIncompleteGenericType(): Unit =
        testValInserter(',', """data class xxx(x: A<B,C<caret>)""", """data class xxx(x: A<B,C,<caret>)""")

    @Test
    fun testValInserterOnValWithInvalidComma(): Unit =
        testValInserter(',', """data class xxx(x:<caret> A<B>)""", """data class xxx(x:,<caret> A<B>)""")

    @Test
    fun testValInserterOnValWithInvalidGenericType(): Unit =
        testValInserter(',', """data class xxx(x: A><caret>)""", """data class xxx(x: A>,<caret>)""")

    @Test
    fun testValInserterOnInMultiline(): Unit =
        testValInserter(
            ',',
            """
                |data class xxx(
                |  val a: A,
                |  b: B<caret>
                |  val c: C
                |)
                """,
            """
                |data class xxx(
                |  val a: A,
                |  val b: B,<caret>
                |  val c: C
                |)
                """
        )

    @Test
    fun testValInserterOnValInsertedInsideOtherParameters(): Unit =
        testValInserter(
            ',',
            """data class xxx(val a: A, b: A<caret>val c: A)""",
            """data class xxx(val a: A, val b: A,<caret>val c: A)"""
        )

    @Test
    fun testValInserterOnSimpleInlineClass(): Unit =
        testValInserter(')', """inline class xxx(a: A<caret>)""", """inline class xxx(val a: A)<caret>""")

    @Test
    fun testValInserterOnValInsertedWithSquare(): Unit =
        testValInserter(')', """data class xxx(val a: A, b: A<caret>)""", """data class xxx(val a: A, val b: A)<caret>""")

    @Test
    fun testValInserterOnTypingMissedSquare(): Unit =
        testValInserter(')', """data class xxx(val a: A, b: A<caret>""", """data class xxx(val a: A, val b: A)<caret>""")

    @Test
    fun testValInserterWithDisabledSetting(): Unit =
        testValInserter(',', """data class xxx(x: Int<caret>)""", """data class xxx(x: Int,<caret>)""", inserterEnabled = false)

    @Test
    fun testMoveThroughGT(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        myFixture.configureByText("a.kt", "val a: List<Set<Int<caret>>>")
        withContext(Dispatchers.EDT) {
            EditorTestUtil.performTypingAction(myFixture.editor, '>')
            EditorTestUtil.performTypingAction(myFixture.editor, '>')
        }
        myFixture.checkResult("val a: List<Set<Int>><caret>")
    }

    @Test
    fun testCharClosingQuote() {
        doTypeTest('\'', "val c = <caret>", "val c = ''")
    }

    @Test
    fun testDontInsertExtraRBraceWithGTSymbolInTheMiddleOnTyping() {
        doTypeTest(
            ")",
            "fun foo() { if (1 > 2<caret>) {} }",
            "fun foo() { if (1 > 2)<caret> {} }",
        )
    }

    @Test
    fun testDontInsertExtraRBraceWithLTSymbolInTheMiddleOnTyping() {
        doTypeTest(
            ")",
            "fun foo() { if (1 < 2<caret>) {} }",
            "fun foo() { if (1 < 2)<caret> {} }",
        )
    }


    private val enableSmartEnter: (CodeStyleSettings) -> Unit
        get() = {
            val indentOptions = it.getLanguageIndentOptions(KotlinLanguage.INSTANCE)
            indentOptions.SMART_TABS = true
        }

    private val enableTabs: (CodeStyleSettings) -> Unit
        get() = {
            val indentOptions = it.getLanguageIndentOptions(KotlinLanguage.INSTANCE)
            indentOptions.USE_TAB_CHARACTER = true
        }

    private fun doTypeTest(ch: Char, beforeText: String, afterText: String, settingsModifier: ((CodeStyleSettings) -> Unit) = { }) {
        doTypeTest(ch.toString(), beforeText, afterText, settingsModifier)
    }

    private fun doTypeTest(text: String, beforeText: String, afterText: String, settingsModifier: ((CodeStyleSettings) -> Unit) = { }) {
        configureCodeStyleAndRun(
            myFixture.project,
            configurator = { it: CodeStyleSettings -> settingsModifier(it) }) {
            myFixture.configureByText("a.kt", beforeText.trimMargin())
            for (ch in text) {
                myFixture.type(ch)
            }

            myFixture.checkResult(afterText.trimMargin())
        }
    }

    private fun testValInserter(ch: Char, beforeText: String, afterText: String, inserterEnabled: Boolean = true) {
        val editorOptions = KotlinEditorOptions.getInstance()
        val wasEnabled = editorOptions.isAutoAddValKeywordToDataClassParameters
        try {
            editorOptions.isAutoAddValKeywordToDataClassParameters = inserterEnabled
            doTypeTest(ch, beforeText, afterText)
        } finally {
            editorOptions.isAutoAddValKeywordToDataClassParameters = wasEnabled
        }
    }

    private suspend fun doLtGtTestNoAutoClose(initText: String) {
        doLtGtTest(initText, false)
    }

    private suspend fun doLtGtTest(initText: String, shouldCloseBeInsert: Boolean) {
        myFixture.configureByText("a.kt", initText)

        withContext(Dispatchers.EDT) { EditorTestUtil.performTypingAction(myFixture.editor, '<') }
        myFixture.checkResult(
            if (shouldCloseBeInsert) initText.replace("<caret>", "<<caret>>") else initText.replace(
                "<caret>",
                "<<caret>"
            )
        )

        withContext(Dispatchers.EDT) { EditorTestUtil.performTypingAction(myFixture.editor, EditorTestUtil.BACKSPACE_FAKE_CHAR) }
        myFixture.checkResult(initText)
    }

    private suspend fun doLtGtTest(initText: String) {
        doLtGtTest(initText, true)
    }

    private val enableKotlinObsoleteCodeStyle: (CodeStyleSettings) -> Unit = {
        KotlinObsoleteStyleGuide.apply(it)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}