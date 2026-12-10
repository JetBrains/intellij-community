// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.liveTemplates.k2.macro

import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.codeInsight.template.impl.TemplateState
import com.intellij.ide.DataManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.editor.actionSystem.EditorActionManager
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.util.ArrayUtil
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.NonNls
import org.jetbrains.kotlin.idea.artifacts.KotlinJvmLightProjectDescriptor
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.test.kotlinTestDataFixture
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.Arrays
import kotlin.time.Duration.Companion.minutes

@TestApplication
@TestRoot("code-insight/live-templates-k2")
@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/code-insight/live-templates-k2")
@TestMetadata("testData/simple")
class K2LiveTemplatesTest {
    companion object {
        private val projectFixture = lightJavaProjectFixture(KotlinJvmLightProjectDescriptor.DEFAULT)
    }

    private val testData by kotlinTestDataFixture(projectFixture)

    private val myFixture
        get() = testData.fixture

    @TestDisposable
    lateinit var testRootDisposable: Disposable

    @BeforeEach
    fun setUp() {
        TemplateManagerImpl.setTemplateTesting(testRootDisposable)
    }

    @Test
    @TestMetadata("sout.kt")
    fun testSout() {
        parameterless()
    }

    @Test
    @TestMetadata("sout_BeforeCall.kt")
    fun testSout_BeforeCall() {
        parameterless()
    }

    @Test
    @TestMetadata("sout_BeforeCallSpace.kt")
    fun testSout_BeforeCallSpace() {
        parameterless()
    }

    @Test
    @TestMetadata("sout_BeforeBinary.kt")
    fun testSout_BeforeBinary() {
        parameterless()
    }

    @Test
    @TestMetadata("sout_InCallArguments.kt")
    fun testSout_InCallArguments() {
        parameterless()
    }

    @Test
    @TestMetadata("sout_BeforeQualifiedCall.kt")
    fun testSout_BeforeQualifiedCall() {
        parameterless()
    }

    @Test
    @TestMetadata("sout_AfterSemicolon.kt")
    fun testSout_AfterSemicolon() {
        parameterless()
    }

    @Test
    @TestMetadata("soutf.kt")
    fun testSoutf() {
        parameterless()
    }

    @Test
    @TestMetadata("soutf_InCompanion.kt")
    fun testSoutf_InCompanion() {
        parameterless()
    }

    @Test
    @TestMetadata("serr.kt")
    fun testSerr() {
        parameterless()
    }

    @Test
    @TestMetadata("main.kt")
    fun testMain() {
        parameterless()
    }

    @Test
    @TestMetadata("maina.kt")
    fun testMaina() {
        parameterless()
    }

    @Test
    @TestMetadata("soutv.kt")
    fun testSoutv(): Unit = runTemplateTest {
        start()

        assertStringItemsFromDirective()
        typeAndNextTab("y.plus(\"test\")")

        checkAfter()
    }

    @Test
    @TestMetadata("soutp.kt")
    fun testSoutp() {
        parameterless()
    }

    @Test
    @TestMetadata("fun0.kt")
    fun testFun0(): Unit = runTemplateTest {
        start()

        type("foo")
        nextTab(2)

        checkAfter()
    }

    @Test
    @TestMetadata("fun1.kt")
    fun testFun1(): Unit = runTemplateTest {
        start()

        type("foo")
        nextTab(4)

        checkAfter()
    }

    @Test
    @TestMetadata("fun2.kt")
    fun testFun2(): Unit = runTemplateTest {
        start()

        type("foo")
        nextTab(6)

        checkAfter()
    }

    @Test
    @TestMetadata("exfun.kt")
    fun testExfun(): Unit = runTemplateTest {
        start()

        typeAndNextTab("Int")
        typeAndNextTab("foo")
        typeAndNextTab("arg : Int")
        nextTab()

        checkAfter()
    }

    @Test
    @TestMetadata("exval.kt")
    fun testExval(): Unit = runTemplateTest {
        start()

        typeAndNextTab("Int")
        nextTab()
        typeAndNextTab("Int")

        checkAfter()
    }

    @Test
    @TestMetadata("exvar.kt")
    fun testExvar(): Unit = runTemplateTest {
        start()

        typeAndNextTab("Int")
        nextTab()
        typeAndNextTab("Int")

        checkAfter()
    }

    @Test
    @TestMetadata("closure.kt")
    fun testClosure(): Unit = runTemplateTest {
        start()

        typeAndNextTab("param")
        nextTab()

        checkAfter()
    }

    @Test
    @TestMetadata("interface.kt")
    fun testInterface(): Unit = runTemplateTest {
        start()

        typeAndNextTab("SomeTrait")

        checkAfter()
    }

    @Test
    @TestMetadata("singleton.kt")
    fun testSingleton(): Unit = runTemplateTest {
        start()

        typeAndNextTab("MySingleton")

        checkAfter()
    }

    @Test
    @TestMetadata("void.kt")
    fun testVoid(): Unit = runTemplateTest {
        start()

        typeAndNextTab("foo")
        typeAndNextTab("x : Int")

        checkAfter()
    }

    @Test
    @TestMetadata("iter.kt")
    fun testIter(): Unit = runTemplateTest {
        start()

        assertStringItemsFromDirective()
        type("args")
        nextTab(2)

        checkAfter()
    }

    @Test
    @TestMetadata("iter_ForKeywordVariable.kt")
    fun testIter_ForKeywordVariable(): Unit = runTemplateTest {
        start()
        nextTab(2)
        checkAfter()
    }

    @Test
    @TestMetadata("iter_TypingKeepsVariableNameUntilNextTab.kt")
    fun testIter_TypingKeepsVariableNameUntilNextTab(): Unit = runTemplateTest {
        start()
        assertLoopHeader("for (string in names)")

        type("numbers")
        assertLoopHeader("for (string in numbers)")

        nextTab()
        assertLoopHeader("for (i in numbers)")
        nextTab()

        checkAfter()
    }

    @Test
    @TestMetadata("anonymous_1.kt")
    fun testAnonymous_1(): Unit = runTemplateTest {
        start()

        typeAndNextTab("Runnable")

        checkAfter()
    }

    @Test
    @TestMetadata("anonymous_2.kt")
    fun testAnonymous_2(): Unit = runTemplateTest {
        start()

        typeAndNextTab("Thread")

        checkAfter()
    }

    @Test
    @TestMetadata("object_ForClass.kt")
    fun testObject_ForClass(): Unit = runTemplateTest {
        start()

        typeAndNextTab("A")

        checkAfter()
    }

    @Test
    @TestMetadata("ifn.kt")
    fun testIfn() {
        doTestIfnInn()
    }

    @Test
    @TestMetadata("ifnInName.kt")
    fun testIfnInName(): Unit = runTemplateTest {
        start()

        assertStringItems()
        typeAndNextTab("b")

        checkAfter()
    }

    @Test
    @TestMetadata("inn.kt")
    fun testInn() {
        doTestIfnInn()
    }

    private fun doTestIfnInn(): Unit = runTemplateTest {
        start()

        assertStringItems("b", "t", "y")
        typeAndNextTab("b")

        checkAfter()
    }

    private fun parameterless(): Unit = runTemplateTest {
        start()

        checkAfter()
    }

    /**
     * Runs the template sequence of a test on the EDT. The template state lives on the EDT until the last check.
     */
    private fun runTemplateTest(sequence: () -> Unit): Unit = timeoutRunBlocking(1.minutes) {
        withContext(Dispatchers.EDT) {
            sequence()
        }
    }

    private fun start() {
        testData.configureByDefaultFile()
        myFixture.type(templateName)

        doAction("ExpandLiveTemplateByTab")
    }

    private val templateName: String
        get() {
            val testName = myFixture.getTestName(true)
            if (testName.contains("_")) {
                return testName.substring(0, testName.indexOf("_"))
            }
            return testName
        }

    private fun checkAfter() {
        assertNull(templateState)
        testData.checkContentByExpectedPath(".exp")
    }

    private fun assertLoopHeader(expected: String) {
        val header = myFixture.editor.document.text.lines().map { it.trim() }.firstOrNull { it.startsWith("for (") }
        assertEquals("$expected {", header)
    }

    private fun typeAndNextTab(s: String) {
        type(s)
        nextTab()
    }

    private fun type(s: String) {
        myFixture.type(s)
    }

    private fun nextTab() {
        val project = myFixture.project
        UIUtil.invokeAndWaitIfNeeded(Runnable {
            CommandProcessor.getInstance().executeCommand(
                project,
                {
                    templateState?.nextTab()
                },
                "nextTab",
                null
            )
        })
    }

    private fun nextTab(times: Int) {
        for (i in 0 until times) {
            nextTab()
        }
    }

    private val templateState: TemplateState?
        get() = TemplateManagerImpl.getTemplateState(myFixture.editor)

    private fun doAction(@Suppress("SameParameterValue") actionId: String) {
        val actionManager = EditorActionManager.getInstance()
        val actionHandler = actionManager.getActionHandler(actionId)
        actionHandler.execute(
            myFixture.editor, myFixture.editor.caretModel.currentCaret,
            DataManager.getInstance().getDataContext(myFixture.editor.component)
        )
    }

    private val itemsDirective: String = "K2_ITEMS"

    private fun assertStringItemsFromDirective() {
        val items =
            InTextDirectivesUtils.findListWithPrefixes(myFixture.file.text, itemsDirective)
        assertStringItems(*items.toTypedArray())
    }

    private fun assertStringItems(@NonNls vararg items: String) {
        assertEquals(listOf(*items), listOf(*itemStringsSorted))
    }

    private val itemStrings: Array<String>
        get() {
            val lookup = LookupManager.getActiveLookup(myFixture.editor) ?: return emptyArray()
            val result = ArrayList<String>()
            for (element in lookup.items) {
                result.add(element.lookupString)
            }
            return ArrayUtil.toStringArray(result)
        }

    private val itemStringsSorted: Array<String>
        get() {
            val items = itemStrings
            Arrays.sort(items)
            return items
        }
}
