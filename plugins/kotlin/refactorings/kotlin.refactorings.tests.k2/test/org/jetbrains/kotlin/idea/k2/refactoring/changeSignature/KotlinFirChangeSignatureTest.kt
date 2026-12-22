// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.changeSignature

import com.intellij.application.options.CodeStyle
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiTypes
import com.intellij.psi.impl.java.stubs.index.JavaFullClassNameIndex
import com.intellij.psi.impl.source.PsiMethodImpl
import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.refactoring.BaseRefactoringProcessor.ConflictsInTestsException.withIgnoredConflicts
import com.intellij.refactoring.changeSignature.ParameterInfoImpl
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.analysis.api.diagnostics.diagnostics
import org.jetbrains.kotlin.analysis.api.javaInterop.asPsiMethods
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.idea.base.util.allScope
import org.jetbrains.kotlin.idea.refactoring.changeSignature.KotlinValVar
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import java.io.File
import kotlin.reflect.KClass
import kotlin.reflect.full.allSuperclasses
import kotlin.reflect.full.declaredMemberFunctions

/**
 * The K2 change signature tests. [KotlinChangeSignatureTestHelper] runs them.
 * The private members delegate to the helper with the names of the old JUnit 3 base.
 * Thus the test bodies stay the same.
 */
@TestApplication
class KotlinFirChangeSignatureTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private lateinit var cs: KotlinChangeSignatureTestHelper

    private val project get() = myFixture.project
    private val editor get() = myFixture.editor
    private val module get() = myFixture.module
    private val testDataDirectory: File get() = cs.testDataDirectory

    @BeforeEach
    fun setUp(testInfo: TestInfo) {
        cs = KotlinChangeSignatureTestHelper(myFixture, PlatformTestUtil.getTestName(testInfo.testMethod.get().name, false))
        myFixture.addClass(
            """package org.jetbrains.annotations;
import java.lang.annotation.*;
@Documented
@Retention(RetentionPolicy.CLASS)
@Target({ElementType.METHOD, ElementType.FIELD, ElementType.PARAMETER, ElementType.LOCAL_VARIABLE, ElementType.TYPE_USE})
public @interface NotNull {
  String value() default "";
}"""
        )
        CodeStyle.getSettings(project).clearCodeStyleSettings()
    }

    private fun getTestName(lowercaseFirstLetter: Boolean): String = cs.getTestName(lowercaseFirstLetter)
    private fun configureFiles() = cs.configureFiles()
    private fun findTargetElement(): PsiElement? = cs.findTargetElement()
    private fun findCallers(method: PsiMethod): LinkedHashSet<PsiMethod> = cs.findCallers(method)
    private inline fun <reified T> doTestTargetElement(code: String) = cs.doTestTargetElement(code, T::class)
    private fun doTestInvokePosition(code: String) = doTestTargetElement<KtNamedFunction>(code)
    private fun createExpressionWithImports(context: PsiElement, expression: String, imports: List<String>): KtExpression? =
        cs.createExpressionWithImports(context, expression, imports)
    private fun doTest(configureFiles: Boolean = true, configure: KotlinChangeInfo.() -> Unit = {}) = cs.doTest(configureFiles, configure)
    private fun doTestAndIgnoreConflicts(configure: KotlinChangeInfo.() -> Unit = {}) = cs.doTestAndIgnoreConflicts(configure)
    private fun doTestConflict(configure: KotlinChangeInfo.() -> Unit = {}) = cs.doTestConflict(configure)
    private fun doTestUnmodifiable(configure: KotlinChangeInfo.() -> Unit = {}) = cs.doTestUnmodifiable(configure)
    private fun doJavaTest(configure: JavaRefactoringConfiguration.() -> Unit) = cs.doJavaTest(configure)
    private fun doJavaTestConflict(configure: JavaRefactoringConfiguration.() -> Unit) = cs.doJavaTestConflict(configure)
    private fun runAndCheckConflicts(testAction: () -> Unit) = cs.runAndCheckConflicts(testAction)
    private fun ignoreTestData(fileName: String): Boolean = fileName.contains("Propagat")

    // --------------------------------- Tests ---------------------------------

    @Test
    fun testAllTestsPresented() {
        val classes = mutableListOf<KClass<*>>()
        classes.add(this::class)
        classes.addAll(this::class.allSuperclasses)
        val functionNames = classes.flatMap {
            it.declaredMemberFunctions
                    .asSequence()
                    .map { it.name }
                    .filter { it.startsWith("test") }
                    .map { it.removePrefix("test") }
                    .map { it + "Before" }
        }.toSet()

        for (file in testDataDirectory.listFiles()!!) {
            val fileName = file.name.substringBefore(".")
            if (fileName.endsWith("Messages") || fileName.endsWith("After")) continue
            if (ignoreTestData(fileName)) continue

            assertTrue(
              fileName in functionNames,
              "test function for ${file.name} not found",
            )
        }
    }

    @Test
    fun testBadSelection() {
        myFixture.configureByFile(getTestName(false) + "Before.kt")
        assertNull(findTargetElement())
    }

    @Test
    fun testDeconstructionEntry() {
        myFixture.configureByText("dummy.kt", """
            fun main(args: Array<String>) {

    val result = mapOf<String, Int>("A" to 1, "B" to 2, "C" to 3)

    result.forEach { (k<caret>ey, value) ->
    }
}""")
        assertNull(findTargetElement())
    }

    @Test
    fun testPositionOnNameForPropertyInsideConstructor(): Unit = doTestTargetElement<KtParameter>("class A(val <caret>a: String)")
    @Test
    fun testPositionOnValForPropertyInsideConstructor(): Unit = doTestTargetElement<KtParameter>("class A(v<caret>al a: String)")
    @Test
    fun testPositionOnVarForPropertyInsideConstructor(): Unit = doTestTargetElement<KtParameter>("class A(v<caret>ar a: String)")
    @Test
    fun testPositionBeforeColonForPropertyInsideConstructor(): Unit = doTestTargetElement<KtParameter>("class A(var a<caret>: String)")
    @Test
    fun testPositionAfterColonForPropertyInsideConstructor(): Unit = doTestTargetElement<KtParameter>("class A(var a:<caret> String)")

    @Test
    fun testPositionOnTypeForPropertyInsideConstructor(): Unit = doTestTargetElement<KtPrimaryConstructor>("class A(var a: St<caret>ring)")
    @Test
    fun testPositionParameterInsideConstructor(): Unit = doTestTargetElement<KtPrimaryConstructor>("class A(<caret>a: String)")

    @Test
    fun testPositionOnVarForProperty(): Unit = doTestTargetElement<KtProperty>("v<caret>ar a: String = \"\"")
    @Test
    fun testPositionOnValForProperty(): Unit = doTestTargetElement<KtProperty>("v<caret>al a: String = \"\"")
    @Test
    fun testPositionOnNameForProperty(): Unit = doTestTargetElement<KtProperty>("val <caret>a: String = \"\"")

    @Test
    fun testPositionOnInvokeArgument(): Unit = doTestInvokePosition(
      """
            class WithInvoke
            operator fun WithInvoke.invoke() {}
            fun checkInvoke(w: WithInvoke) = w(<caret>)
    """.trimIndent()
    )

    @Test
    fun testPositionOnInvokeObject(): Unit = doTestInvokePosition(
      """
            object InvokeObject {
                operator fun invoke() {}
            } 
        
            val invokeObjectCall = InvokeObject(<caret>)
    """.trimIndent()
    )

    @Test
    fun testCaretAtReferenceAsValueParameter(): Unit = doTestConflict()

    @Test
    fun testSynthesized(): Unit = doTestConflict()

    @Test
    fun testPositionOnClassWithoutPrimaryButWithSecondaryConstructor(): Unit = doTestConflict()

    @Test
    fun testUnmodifiableFromLibrary(): Unit = doTestUnmodifiable()

    @Test
    fun testUnmodifiableFromBuiltins(): Unit = doTestUnmodifiable()


    @Test
    fun testFunctionFromStdlibConflict(): Unit = doTestUnmodifiable()

    @Test
    fun testExtensionFromStdlibConflict(): Unit = doTestUnmodifiable()


    // -----  top level properties ----

    @Test
    fun testAddTopLevelPropertyReceiver(): Unit = doTestAndIgnoreConflicts {
        val defaultValueForCall = KtPsiFactory(project).createExpression("A()")
        receiverParameterInfo = createKotlinParameter("receiver", null, defaultValueForCall, currentType = "test.A")
    }

    @Test
    fun testAddPropertyReceiverWithDefaultValue(): Unit = doTest {
        val expression = createExpressionWithImports(method, "Dep.MY_CONSTANT_FROM_DEP", listOf("a.b.c.Dep"))
        receiverParameterInfo = createKotlinIntParameter(defaultValueForCall = expression)
    }

    @Test
    fun testAddPropertyReceiverWithDefaultValue2(): Unit = doTest {
        val expression = createExpressionWithImports(
            method,
            "MY_CONSTANT_FROM_DEP",
            listOf("a.b.c.Dep.Companion.MY_CONSTANT_FROM_DEP"),
        )

        receiverParameterInfo = createKotlinIntParameter(defaultValueForCall = expression)
    }

    @Test
    fun testAddPropertyReceiverWithComplexDefaultValue(): Unit = doTest {
        val expression = createExpressionWithImports(
            context = method,
            expression = "Dep2().eval(MY_CONSTANT_FROM_DEP + NUMBER)",
            imports = listOf("a.b.c.Dep.Companion.MY_CONSTANT_FROM_DEP", "a.b.Dep2.Companion.NUMBER", "a.b.Dep2"),
        )

        receiverParameterInfo = createKotlinIntParameter(defaultValueForCall = expression)
    }

    @Test
    fun testRemoveTopLevelPropertyReceiver(): Unit = doTest { receiverParameterInfo = null }

    //todo "String" is not available as receiver
    @Test
    fun testChangeTopLevelPropertyReceiver(): Unit = doTest {
        receiverParameterInfo!!.setType("String")
    }

    //todo private property should java usages and usage in another file must raise a conflict
    @Test
    fun testTopLevelPropertyVisibility(): Unit = doTest { setNewVisibility(KaSymbolVisibility.PRIVATE) }

    //todo extension properties can't have initializers
    @Test
    fun testAddTopLevelPropertyReceiverWithInitializer(): Unit = doTest {
        val defaultValueForCall = KtPsiFactory(project).createExpression("\"\"")
        receiverParameterInfo = createKotlinParameter("receiver", null, defaultValueForCall, currentType = "kotlin.String")
    }


    // ----- member properties

    @Test
    fun testAddPropertyReceiver(): Unit = doTestAndIgnoreConflicts {
        val defaultValueForCall = KtPsiFactory(project).createExpression("\"\"")
        receiverParameterInfo = createKotlinParameter("receiver", "String", defaultValueForCall)
    }

    //todo extension property in constructor parameters
    @Test
    fun testAddPropertyReceiverWithConstructorOverride(): Unit = doTest {
        val defaultValueForCall = KtPsiFactory(project).createExpression("\"\"")
        receiverParameterInfo = createKotlinParameter("receiver", "String", defaultValueForCall)
    }

    @Test
    fun testAddPropertyReceiverConflict(): Unit = doTestConflict {
        val defaultValueForCall = KtPsiFactory(project).createExpression("\"\"")
        receiverParameterInfo = createKotlinParameter("receiver", "String", defaultValueForCall)
    }

    @Test
    fun testAddPropertyReceiverConflict2(): Unit = doTestConflict {
        val defaultValueForCall = KtPsiFactory(project).createExpression("\"\"")
        receiverParameterInfo = createKotlinParameter("receiver", "String", defaultValueForCall)
    }

    //todo constructor declares parameters: disabled in dialog
    @Test
    fun testAddReceiverPropertyInConstructor(): Unit = doTest {
        val defaultValueForCall = KtPsiFactory(project).createExpression("\"\"")
        receiverParameterInfo = createKotlinParameter("receiver", null, defaultValueForCall, currentType = "kotlin.String")
    }

    @Test
    fun testRemovePropertyReceiver(): Unit = doTest { receiverParameterInfo = null }

    @Test
    fun testChangePropertyReceiver(): Unit = doTest {
        receiverParameterInfo!!.setType("Int")
    }

    @Test
    fun testChangeProperty(): Unit = doTest {
        newName = "s"
        setType("String")
    }

    @Test
    fun testAddPropertyReceiverInCompanion(): Unit = doTestAndIgnoreConflicts {
        val defaultValueForCall = KtPsiFactory(project).createExpression("\"\"")
        receiverParameterInfo = createKotlinParameter("receiver", "String", defaultValueForCall)
    }

    // ------------- add parameter ------------

    @Test
    fun testAddParameterWithSameNameConflict(): Unit = doTestConflict {
        addParameter(createKotlinIntParameter())
    }

    @Test
    fun testAddNewParameterWithDefaultValueToFunctionWithEmptyArguments(): Unit = withIgnoredConflicts<Throwable> {
        doTest {
            addNewIntParameterWithValue(true)
        }
    }

    @Test
    fun testAddNewLastParameterWithDefaultValue(): Unit = doTest {
        addNewIntParameterWithValue(true)
    }

    @Test
    fun testAddNewLastParameterWithDefaultValueSkipFirstDefaultValue(): Unit = doTest {
        addNewIntParameterWithValue(true)
    }

    @Test
    fun testAddNewLastParameterWithDefaultValue2(): Unit = doTest {
        addNewIntParameterWithValue(true)
    }

    @Test
    fun testAddNewLastParameterWithDefaultValue3(): Unit = doTest {
        addNewIntParameterWithValue(true)
    }

    @Test
    fun testAddParameterToOperator(): Unit = doTest {
        addNewIntParameterWithValue(true)
    }

    @Test
    fun testAddNewFirstParameterWithDefaultValue(): Unit = doTest {
        addNewIntParameterWithValue(true, 0)
    }

    @Test
    fun testAddNewMiddleParameterWithDefaultValue(): Unit = doTest {
        addNewIntParameterWithValue(true, 2)
    }

    @Test
    fun testAddNewParameterToFunctionWithEmptyArguments(): Unit = doTest {
        addNewIntParameterWithValue(false)
    }

    @Test
    fun testAddNewLastParameter(): Unit = doTest {
        addNewIntParameterWithValue(false)
    }

    @Test
    fun testAddNewLastParameter2(): Unit = doTest {
        addNewIntParameterWithValue(false)
    }

    @Test
    fun testAddNewLastParameter3(): Unit = doTest {
        addNewIntParameterWithValue(false)
    }

    @Test
    fun testAddNewFirstParameter(): Unit = doTest {
        addNewIntParameterWithValue(false, 0)
    }

    @Test
    fun testAddNewMiddleParameter(): Unit = doTest {
        addNewIntParameterWithValue(false, 2)
    }

    @Test
    fun testAddNewMiddleParameterKotlinWithoutMixedArgument() {
        configureFiles()
        withCustomCompilerOptions("// COMPILER_ARGUMENTS: -XXLanguage:-MixedNamedArgumentsInTheirOwnPosition", project, module) {
            doTest(configureFiles = false) {
                addNewIntParameterWithValue(false, 2)
            }
        }
    }

    @Test
    fun testAddFunctionParameterWithDefaultValue(): Unit = doTest {
        val expression = createExpressionWithImports(
          method,
          "Dep.MY_CONSTANT_FROM_DEP",
          listOf("a.b.c.Dep"),
        )

        addParameter(createKotlinIntParameter(defaultValueForCall = expression))
    }

    @Test
    fun testAddFunctionParameterWithDefaultValue2(): Unit = doTest {
        val expression = createExpressionWithImports(method, "MY_CONSTANT_FROM_DEP", listOf("a.b.c.Dep.Companion.MY_CONSTANT_FROM_DEP"))
        addParameter(createKotlinIntParameter(defaultValueForCall = expression))
    }

    @Test
    fun testAddNewLastParameterWithDefaultValueToJava(): Unit = doTestConflict {
        addParameter(createKotlinIntParameter(defaultValueAsDefaultParameter = true))
    }

    @Test
    fun testParameterListAddParam(): Unit = doTest {
        addParameter(createKotlinParameter("l", "Long"))
    }

    @Test
    fun testParameterModifiers(): Unit = doTest {
        addParameter(createKotlinIntParameter(name = "n"))
    }

    @Test
    fun testNoConflictWithReceiverName(): Unit = doTest {
        val defaultValueForCall = KtPsiFactory(project).createExpression("0")
        addParameter(createKotlinIntParameter(defaultValueForCall = defaultValueForCall))
    }

    @Test
    fun testOverridesInEnumEntries(): Unit = doTest {
        addParameter(createKotlinStringParameter())
    }

    @Test
    fun testFakeOverride(): Unit = doTest {//todo multiple inheritance, java doesn't support
        addParameter(createKotlinIntParameter())
    }

    @Test
    fun testAddParameterKeepFormat(): Unit = doTest {
        val psiFactory = KtPsiFactory(project)
        val defaultValue1 = psiFactory.createExpression("4")
        val defaultValue2 = psiFactory.createExpression("5")
        addParameter(createKotlinIntParameter("d", defaultValue1), 2)
        addParameter(
            createKotlinIntParameter("e", defaultValue2)
        )
    }

    @Test
    fun testExpressionFunction(): Unit = doTest {
        newParameters[0].name = "x1"

        addParameter(createKotlinIntParameter("y1"))
    }

    @Test
    fun testAddParameterAfterLambdaParameter(): Unit = doTest {
        addParameter(createKotlinIntParameter(defaultValueForCall = KtPsiFactory(project).createExpression("0")))
    }

    @Test
    fun testNewParamValueRefsOtherParam(): Unit = doTest {
        val codeFragment = KtPsiFactory(project).createExpressionCodeFragment("p1 * p1", method)
        addParameter(createKotlinIntParameter("p2", codeFragment.getContentElement()!!))
    }

    @Test
    fun testNewParamValueRefsProperty(): Unit = doTest {
        val codeFragment = KtPsiFactory(project).createExpressionCodeFragment("n + 1", method)
        addParameter(createKotlinIntParameter("p2", codeFragment.getContentElement()!!))
    }

    @Test
    fun testNewParamValueRefsCallExpressions(): Unit = doTest {
        val codeFragment = KtPsiFactory(project).createExpressionCodeFragment("a * b", method)
        addParameter(createKotlinIntParameter("p2", codeFragment.getContentElement()!!))
    }

    @Test
    fun testNewParamValueRefsIncrement(): Unit = doTest {
        val codeFragment = KtPsiFactory(project).createExpressionCodeFragment("a * b", method)
        addParameter(createKotlinIntParameter("p2", codeFragment.getContentElement()!!))
    }

    @Test
    fun testNewParamValueRefsPrimaryConstructor(): Unit = doTest {
        val codeFragment = KtPsiFactory(project).createExpressionCodeFragment("a + 1", method)
        addParameter(createKotlinIntParameter("p2", codeFragment.getContentElement()!!))
    }

    @Test
    fun testNewParamValueRefsOtherParamReceiver(): Unit = doTest {
        val codeFragment = KtPsiFactory(project).createExpressionCodeFragment("this + 1", method)
        addParameter(createKotlinIntParameter("p2", codeFragment.getContentElement()!!))
    }

    @Test
    fun testNewParamValueRefsOtherParamRemoveReceiver(): Unit = doTest {
        val codeFragment = KtPsiFactory(project).createExpressionCodeFragment("n + 1", method)
        addParameter(createKotlinIntParameter("p2", codeFragment.getContentElement()!!))
        removeParameter(0)
    }

    @Test
    fun testNewParamValueRefsSimpleNameWithDefaultValue(): Unit = doTest {
        val codeFragment = KtPsiFactory(project).createExpressionCodeFragment("prop", method)
        addParameter(createKotlinIntParameter("p2", codeFragment.getContentElement()!!))
        removeParameter(0)
    }

    @Test
    fun testNewParamValueRefsOtherParamReceiver1(): Unit = doTest {
        val codeFragment = KtPsiFactory(project).createExpressionCodeFragment("this@foo.a", method)
        addParameter(createKotlinIntParameter("p2", codeFragment.getContentElement()!!))
    }

    @Test
    fun testNewParamValueRefsOtherParamNeedVariable(): Unit = doTest {
        val codeFragment = KtPsiFactory(project).createExpressionCodeFragment("this.a", method)
        addParameter(createKotlinIntParameter("p2", codeFragment.getContentElement()!!))
    }

    @Test
    fun testFqNameShortening(): Unit = doTest {
        addParameter(createKotlinParameter("s", originalType = "Any", currentType = "kotlin.String"))
    }

    @Test
    fun testEnumEntriesWithoutSuperCalls(): Unit = doTest {
        val defaultValueForCall = KtPsiFactory(project).createExpression("1")
        addParameter(createKotlinIntParameter(name = "n", defaultValueForCall = defaultValueForCall))
    }

    @Test
    fun testConstructorJavaUsages(): Unit = doTestAndIgnoreConflicts {
        val defaultValueForCall = KtPsiFactory(project).createExpression("\"abc\"")
        addParameter(createKotlinStringParameter(defaultValueForCall = defaultValueForCall))
    }

    @Test
    fun testConstructorJavaUsages1(): Unit = doTestAndIgnoreConflicts {
        val defaultValueForCall = KtPsiFactory(project).createExpression("\"abc\"")
        addParameter(createKotlinStringParameter(defaultValueForCall = defaultValueForCall))
    }

    //------------ remove parameters ------------

    @Test
    fun testRemoveParameterInOverriderOnly(): Unit = doTest { removeParameter(0) }

    @Test
    fun testRemoveLastNonLambdaParameter(): Unit = doTest { removeParameter(0) }

    @Test
    fun testRemoveLastNonLambdaParameter2(): Unit = doTest { removeParameter(1) }

    @Test
    fun testRemoveParameterPreserveReceiver(): Unit = doTest { removeParameter(1) }

    @Test
    fun testRemoveParameterWithNextDefaults(): Unit = doTest { removeParameter(2) }

    @Test
    fun testRemoveParameterInParentConflict(): Unit = doTestConflict {
        removeParameter(0)
    }

    @Test
    fun testRemoveParameterInParentConflict2(): Unit = doTestConflict {
        removeParameter(0)
    }

    @Test
    fun testRemoveParameterInParentConflict3(): Unit = doTestConflict {
        removeParameter(0)
    }

    @Test
    fun testRemoveParameterInParentConflict4(): Unit = doTestConflict { removeParameter(0) }

    @Test
    fun testRemoveParameterInParentConflict5(): Unit = doTestConflict { removeParameter(1) }

    @Test
    fun testParameterListRemoveParam(): Unit = doTest { removeParameter(getNewParameters().size - 1) }

    @Test
    fun testParameterListRemoveAllParams(): Unit = doTest { clearParameters() }

    @Test
    fun testRemoveLambdaParameter(): Unit = doTest { removeParameter(2) }

    @Test
    fun testRemoveLambdaParameterConflict(): Unit = doTestConflict { removeParameter(2) }

    @Test
    fun testObjectMember(): Unit = doTest { removeParameter(0) }

    @Test
    fun testParameterConflict(): Unit = doTestConflict {
        clearParameters()
    }

    @Test
    fun testParameterConflict2(): Unit = doTestConflict {
        clearParameters()
    }

    @Test
    fun testParameterConflictAlreadyExists(): Unit = doTestConflict {
        removeParameter(0)
    }

    @Test
    fun testParameterConflictAlreadyExistsInSuper(): Unit = doTestConflict {
        removeParameter(0)
    }

    @Test
    fun testRemoveParameterBeforeLambda(): Unit = doTest { removeParameter(1) }

    @Test
    fun testRemoveParameterKeepFormat1(): Unit = doTest { removeParameter(0) }

    @Test
    fun testRemoveParameterKeepFormat2(): Unit = doTest { removeParameter(1) }

    @Test
    fun testRemoveParameterKeepFormat3(): Unit = doTest { removeParameter(2) }

    @Test
    fun testRemoveLambdaParameter2(): Unit = doTest { removeParameter(0) }

    @Test
    fun testRemoveDefaultParameterBeforeLambda(): Unit = doTest { removeParameter(1) }
    @Test
    fun testRemoveParameterKeepOtherComments(): Unit = doTest { removeParameter(1) }

    @Test
    fun testCalledByJvmName(): Unit = doTest { removeParameter(0) }

    //----------- receivers ---------------

    @Test
    fun testAddFunctionReceiverWithDefaultValue(): Unit = doTest {
        val expression = createExpressionWithImports(method, "Dep.MY_CONSTANT_FROM_DEP", listOf("a.b.c.Dep"))
        receiverParameterInfo = createKotlinIntParameter(defaultValueForCall = expression)
    }

    @Test
    fun testRemoveUsedReceiver(): Unit = doTestConflict {
        removeParameter(0)
    }

    @Test
    fun testRemoveUsedReceiver2(): Unit = doTestConflict {
        removeParameter(0)
    }

    @Test
    fun testRemoveUsedInParametersReceiver(): Unit = doTestConflict {
        removeParameter(0)
    }

    @Test
    fun testRemoveUsedInParametersReceiver2(): Unit = doTestConflict {
        removeParameter(0)
    }

    @Test
    fun testRemoveUsedReceiverExplicitThis(): Unit = doTestConflict {
        removeParameter(0)
    }

    @Test
    fun testRemoveReceiver(): Unit = doTest { removeParameter(0) }

    @Test
    fun testRemoveReceiverConflict(): Unit = doTestConflict { removeParameter(0) }

    @Test
    fun testRemoveReceiverInParentConflict(): Unit = doTestConflict { removeParameter(0) }

    @Test
    fun testRemoveReceiverInParentConflict2(): Unit = doTestConflict { removeParameter(0) }

    @Test
    fun testRemoveReceiverInParentConflict3(): Unit = doTestConflict { removeParameter(0) }

    @Test
    fun testRemoveReceiverInParentConflict4(): Unit = doTestConflict { removeParameter(0) }

    @Test
    fun testRemoveReceiverForMember(): Unit = doTest { removeParameter(0) }

    @Test
    fun testRemoveReceiverForMemberConflict(): Unit = doTestConflict { removeParameter(0) }

    @Test
    fun testReceiverToParameterExplicitReceiver(): Unit = doTest { receiverParameterInfo = null }//suggested names for receiver is different

    @Test
    fun testReceiverToParameterImplicitReceivers(): Unit = doTest { receiverParameterInfo = null }//suggested names for receiver is different

    @Test
    fun testCompanionUsagesParameterToReceiver(): Unit = doTest { receiverParameterInfo = newParameters[0] }

    @Test
    fun testCompanionUsagesReceiverToParameter(): Unit = doTest {
        receiverParameterInfo = null
        newParameters[0].name = "text"
    }

    @Test
    fun testCompanionBlockParameterToReceiver(): Unit = doTestConflict { receiverParameterInfo = newParameters[0] }

    @Test
    fun testCompanionBlockNoClash(): Unit = doTest { newName = "beta" }

    @Test
    fun testCompanionWithJavaUsage(): Unit = doTest { newParameters[1].name = "bar" }

    @Test
    fun testCompanionBlockOverloadClash(): Unit = doTestConflict { newParameters[0].setType("kotlin.Int") }

    @Test
    fun testBlockMemberNoClashWithCompanionExtension(): Unit = doTest { newName = "fromExtension" }

    @Test
    fun testBlockMemberClashWithCompanionExtension(): Unit = doTestConflict {
        newName = "fromExtension"
        newParameters[0].setType("kotlin.Int")
    }

    @Test
    fun testOuterCompanionBlockShadowing(): Unit = doTest { newName = "beta" }

    @Test
    fun testEnumMemberClashWithEntry(): Unit = doTest { newName = "A" }

    @Test
    fun testMemberClashWithInheritedJavaStatic(): Unit = doTest { newName = "helper" }

    @Test
    fun testMemberClashWithNestedClass(): Unit = doTestConflict { newName = "Nested" }

    @Test
    fun testCompanionExtensionReceiverToParameter(): Unit = doTestConflict {
        receiverParameterInfo = null
        newParameters[0].name = "text"
    }

    @Test
    fun testCompanionExtensionParameterToReceiver(): Unit = doTestConflict { receiverParameterInfo = newParameters[1] }
    @Test
    fun testCompanionExtensionParameterToReceiverNoUsages(): Unit = doTest { receiverParameterInfo = newParameters[1] }
    @Test
    fun testCompanionExtensionParameterToReceiverUsageOfThis(): Unit = doTestConflict { receiverParameterInfo = newParameters[1] }
    @Test
    fun testCompanionExtensionParameterToReceiverWithRenamedParameter(): Unit = doTest {
        receiverParameterInfo = newParameters[1]
        newParameters[2].name = "renamed"
    }

    @Test
    fun testCompanionExtensionChangeReceiverType(): Unit = doTestConflict { receiverParameterInfo!!.setType("OtherHost") }
    @Test
    fun testCompanionExtensionChangeReceiverTypeUnused(): Unit = doTest { receiverParameterInfo!!.setType("OtherHost") }

    @Test
    fun testCompanionExtensionNullableReceiver(): Unit = doTestConflict { receiverParameterInfo!!.setType("Host?") }

    @Test
    fun testCompanionExtensionContextParameterToReceiver(): Unit = doTestConflict {
        val contextParameter = newParameters[0]
        contextParameter.isContextParameter = false
        receiverParameterInfo = contextParameter
    }

    @Test
    fun testParameterToReceiverExplicitReceiver(): Unit = doTest { receiverParameterInfo = newParameters[0] }

    @Test
    fun testParameterToReceiverImplicitReceivers(): Unit = doTest { receiverParameterInfo = newParameters[0] }

    @Test
    fun testConvertLambdaParameterToReceiver(): Unit = doTest { receiverParameterInfo = newParameters[2] }

    @Test
    fun testConvertReceiverToParameterForMember2(): Unit = doTest {//unrelated "this@label" is not collapsed
        receiverParameterInfo = null

        val newParameters = newParameters
        setNewParameter(0, newParameters[1])
        setNewParameter(1, newParameters[0])
    }

    @Test
    fun testConvertReceiverToParameterForMember3(): Unit = doTest {//unrelated "this@label" is not collapsed
        receiverParameterInfo = null
    }

    @Test
    fun testConvertReceiverToParameterWithNameClash(): Unit = doTest { receiverParameterInfo = null }

    @Test
    fun testConvertReceiverToParameterAndChangeName(): Unit = doTest {
        receiverParameterInfo = null
        newParameters[0].name = "abc"
    }

    @Test
    fun testChangeReceiver(): Unit = doTest { receiverParameterInfo = newParameters[1] }

    @Test
    fun testChangeReceiverForMember(): Unit = doTest { receiverParameterInfo = newParameters[1] }

    @Test
    fun testConvertParameterToReceiverForMember1(): Unit = doTest { receiverParameterInfo = newParameters[0] }

    @Test
    fun testConvertParameterToReceiverForMemberUltraLight(): Unit = doTest { receiverParameterInfo = newParameters[0] }

    @Test
    fun testConvertParameterToReceiverForMember2(): Unit = doTest { receiverParameterInfo = newParameters[1] }

    @Test
    fun testConvertParameterToReceiverForMemberThisArg(): Unit = doTest { receiverParameterInfo = newParameters[0] }

    @Test
    fun testConvertParameterToReceiverForMemberThisArgObject(): Unit = doTest { receiverParameterInfo = newParameters[0] }

    @Test
    fun testConvertParameterToReceiverForMemberConflict(): Unit = doTestConflict { receiverParameterInfo = newParameters[0] }

    @Test
    fun testConvertParameterToReceiverForMemberDispatchReceiver(): Unit = doTest { receiverParameterInfo = newParameters[0] }

    @Test
    fun testConvertReceiverToParameterForMember1(): Unit = doTest { receiverParameterInfo = null }

    @Test
    fun testAddNewReceiver(): Unit = doTestAndIgnoreConflicts {
        val defaultValueForCall = KtPsiFactory(project).createExpression("X(0)")
        receiverParameterInfo = createKotlinParameter("_", "Any", defaultValueForCall, currentType = "X")
    }

    @Test
    fun testAddNewReceiverForMember(): Unit = doTestAndIgnoreConflicts {
        val defaultValueForCall = KtPsiFactory(project).createExpression("X(0)")
        receiverParameterInfo = createKotlinParameter("_", "Any", defaultValueForCall, currentType = "X")
    }

    @Test
    fun testAddNewReceiverForMemberConflict(): Unit = doTestConflict {
        val defaultValueForCall = KtPsiFactory(project).createExpression("X(0)")
        receiverParameterInfo = createKotlinParameter("_", "Any", defaultValueForCall, currentType = "X")
    }

    @Test
    fun testAddNewReceiverConflict(): Unit = doTestConflict {
        val defaultValueForCall = KtPsiFactory(project).createExpression("X(0)")
        receiverParameterInfo = createKotlinParameter("_", "Any", defaultValueForCall, currentType = "X")
    }

    @Test
    fun testAddNewReceiverNoConflict(): Unit = doTest {
        val defaultValueForCall = KtPsiFactory(project).createExpression("X(0)")
        receiverParameterInfo = createKotlinParameter("_", "Any", defaultValueForCall, currentType = "X")
    }

    @Test
    fun testConvertParameterToReceiver1(): Unit = doTest { receiverParameterInfo = newParameters[0] }

    @Test
    fun testConvertParameterToReceiver2(): Unit = doTest { receiverParameterInfo = newParameters[1] }

    @Test
    fun testConvertReceiverToParameter1(): Unit = doTest { receiverParameterInfo = null }

    @Test
    fun testConvertReceiverToParameter2(): Unit = doTest {
        receiverParameterInfo = null

        val newParameters = newParameters
        setNewParameter(0, newParameters[1])
        setNewParameter(1, newParameters[0])
    }

    @Test
    fun testImplicitReceiverInRecursiveCall(): Unit = doTest {
        receiverParameterInfo = null
        newParameters[0].name = "a"
    }

    @Test
    fun testReceiverInSafeCall(): Unit = doTest { receiverParameterInfo = null }

    @Test
    fun testReceiverInSafeCallWithImplicitLambdaParameter(): Unit = doTest { receiverParameterInfo = null }


    @Test
    fun testConvertToExtensionAndRename(): Unit = doTest {
        receiverParameterInfo = newParameters[0]
        newName = "foo1"
    }

    @Test
    fun testConvertParameterToReceiverAddParents(): Unit = doTest { receiverParameterInfo = newParameters[0] }

    @Test
    fun testThisReplacement(): Unit = doTest { receiverParameterInfo = null }
    @Test
    fun testThisReplacement1(): Unit = doTest { receiverParameterInfo = null }

    @Test
    fun testImplicitThisToParameterWithChangedType(): Unit = doTest {
        receiverParameterInfo!!.setType("Older")
        receiverParameterInfo = null
    }

    @Test
    fun testAddReceiverToGenericsWithOverrides(): Unit = doTest {
        val parameterInfo = newParameters[0]
        parameterInfo.setType("U<A>")
        receiverParameterInfo = parameterInfo
    }

    @Test
    fun testConvertReceiverToParameterWithChild(): Unit = doTest {
        receiverParameterInfo = null
    }


    //-----  conflicts with parents ------------------------
    @Test
    fun testAddReceiverConflict(): Unit = doTestConflict {
        receiverParameterInfo = createKotlinParameter("receiver", "String", currentType = "kotlin.String")
    }

    @Test
    fun testRemoveParameterInContainingClassConflict(): Unit = doTestConflict {
        removeParameter(0)
    }

    @Test
    fun testRemoveReceiverInContainingClassConflict(): Unit = doTestConflict {
        removeParameter(0)
    }

    @Test
    fun testRemoveParameterUsedInClassBody(): Unit = doTestConflict {
        removeParameter(0)
    }

    @Test
    fun testRemovePropertyUsedInAnotherClass(): Unit = doTestConflict {
        removeParameter(0)
    }

    // ----  renames ----------------------------------


    @Test
    fun testVarargs(): Unit = doTestConflict()


    @Test
    fun testInnerFunctionsConflict(): Unit = doTestConflict {
        newName = "inner2"
        newParameters[0].name = "y"
    }


    @Test
    fun testMemberFunctionsConflict(): Unit = doTestConflict {
        newName = "inner2"
        newParameters[0].name = "y"
    }

    @Test
    fun testTopLevelFunctionsConflict(): Unit = doTestConflict { newName = "fun2" }

    @Test
    fun testConstructorsConflict(): Unit = doTestConflict {
        newParameters[0].name = "_x"
        newParameters[1].name = "_y"
        newParameters[2].name = "_z"
    }

    @Test
    fun testFunctionRenameJavaUsages(): Unit = doTest { newName = "bar" }


    @Test
    fun testRenameExtensionParameter(): Unit = doTest { newParameters[1].name = "b" }


    @Test
    fun testChangeClassParameterWithInvalidCharacter(): Unit = doTest {
        newParameters[0].name = "a@bc"
    }

    @Test
    fun testChangeClassParameterWithEscapedName(): Unit = doTest {
        newParameters[0].name = "`x@yz`"
    }

    @Test
    fun testNamedLambdaArgumentIsNotMovedOutsideParentheses(): Unit = doTest {
        newParameters[0].name = "p11"
    }

    @Test
    fun testMultipleLambdaArgumentsAreNotMovedOutsideParentheses(): Unit = doTest {
        newParameters[0].name = "p11"
    }

    @Test
    fun testRenameExtensionParameterWithNamedArgs(): Unit = doTest { newParameters[2].name = "bb" }

    @Test
    fun testOverrideInAnonymousObjectWithTypeParameters(): Unit = doTest { newName = "bar" }

    @Test
    fun testRenameFunction(): Unit = doTest { newName = "after" }

    @Test
    fun testRenameExplicitContextArgument(): Unit = doTest { newParameters[0].name = "s" }

    @Test
    fun testRenameExplicitContextArgument2(): Unit = doTest { newParameters[0].name = "s" }

    @Test
    fun testRenameExplicitContextArgument3(): Unit = doTest { newParameters[1].name = "str" }

    //--------------------reorder----------------------------

    @Test
    fun testConstructorSwapArguments(): Unit = doTest {//default parameter is not passed explicitly
        newParameters[0].name = "_x1"
        newParameters[1].name = "_x2"

        swapParameters(0, 2)
    }

    @Test
    fun testSwapArgumentsToHaveNamed(): Unit = doTest {
        val newParameters = newParameters
        setNewParameter(1, newParameters[2])
        setNewParameter(2, newParameters[1])
    }

    @Test
    fun testNoDefaultValuesInOverrides(): Unit = doTest { swapParameters(0, 1) }

    @Test
    fun testDefaultAfterLambda(): Unit = doTest { swapParameters(0, 1) }

    @Test
    fun testSwapParametersKeepFormat(): Unit = doTest { swapParameters(0, 2) }

    @Test
    fun testMoveLambdaParameterToLast(): Unit = doTest { swapParameters(0, 1) }


    @Test
    fun testMoveLambdaParameter(): Unit = doTest {
        val newParameters = newParameters
        setNewParameter(1, newParameters[2])
        setNewParameter(2, newParameters[1])
    }


    //---------------------------------

    @Test
    fun testParameterChangeInOverrides(): Unit = doTest {
        newParameters[0].name = "n"
        newParameters[0].setType("Int")
    }

    @Test
    fun testParameterInConstructorConflictAlreadyExists(): Unit = doTestConflict {
        newParameters[0].setType("Int")
    }

    @Test
    fun testMakePrimaryConstructorPrivateNoParams(): Unit = doTest { setNewVisibility(KaSymbolVisibility.PRIVATE) }

    @Test
    fun testMakePrimaryConstructorPublic(): Unit = doTest { setNewVisibility(KaSymbolVisibility.PUBLIC) }

    @Test
    fun testCompanionBlockChangeSignature(): Unit = doTest {
        setNewVisibility(KaSymbolVisibility.PRIVATE)
        newParameters[0].name = "count"
        swapParameters(0, 1)
    }

    @Test
    fun testCompanionExtensionChangeSignature(): Unit = doTest {
        setNewVisibility(KaSymbolVisibility.PRIVATE)
        newParameters[1].name = "count"
        swapParameters(1, 2)
    }

    @Test
    fun testVisibilityFromJavaSuper() {
        withIgnoredConflicts<Throwable> {
            doJavaTest {
                newVisibility = "public"
            }
        }
    }


    @Test
    fun testFunctionsAddRemoveArgumentsConflict(): Unit = doTestConflict {
        setNewVisibility(KaSymbolVisibility.INTERNAL)

        val defaultValueForCall = KtPsiFactory(project).createExpression("null")
        val newParameters = newParameters
        setNewParameter(2, newParameters[1])
        setNewParameter(1, newParameters[0])
        setNewParameter(
          index = 0,
          parameterInfo = createKotlinParameter("x0", "Any?", defaultValueForCall = defaultValueForCall)
        )
    }

    @Test
    fun testFunctionsAddRemoveArgumentsConflict2(): Unit = doTestConflict {
        setNewVisibility(KaSymbolVisibility.INTERNAL)

        val defaultValueForCall = KtPsiFactory(project).createExpression("null")
        val newParameters = newParameters
        setNewParameter(2, newParameters[1])
        setNewParameter(1, newParameters[0])
        setNewParameter(
            index = 0,
            createKotlinParameter("x0", "Any?", defaultValueForCall)
        )
    }


    @Test
    fun testFunctionJavaUsagesAndOverridesAddParam(): Unit = doTestAndIgnoreConflicts {
        val psiFactory = KtPsiFactory(project)
        val defaultValueForCall1 = psiFactory.createExpression("\"abc\"")
        val defaultValueForCall2 = psiFactory.createExpression("\"def\"")
        addParameter(createKotlinStringParameter(defaultValueForCall = defaultValueForCall1))
        addParameter(createKotlinParameter("o", "Any?", defaultValueForCall2))
    }



    @Test
    fun testSetErrorReceiverType(): Unit = doTest { receiverParameterInfo!!.setType("XYZ") }

    @Test
    fun testSetErrorParameterType(): Unit = doTest { newParameters[1].setType("XYZ") }


    @Test
    fun testChangeParameterTypeWithImport(): Unit = doTest {
        newParameters[0].setType("a.Bar")
    }

    @Test
    fun testFunctions(): Unit = doTest {
        setNewVisibility(KaSymbolVisibility.PUBLIC)

        newParameters[0].name = "_x1"
        newParameters[1].name = "_x2"
        newParameters[2].name = "_x3"

        newParameters[1].setType("Float?")
    }

    @Test
    fun testGenericFunctions(): Unit = doTest {
        setNewVisibility(KaSymbolVisibility.PUBLIC)

        newParameters[0].name = "_x1"
        newParameters[1].name = "_x2"
        newParameters[2].name = "_x3"

        newParameters[1].setType("Double?")
    }

    @Test
    fun testFunctionLiteral(): Unit = doTest {
        newParameters[1].name = "y1"
        addParameter(createKotlinParameter("x", "Any"))

        setType("Int")
    }

    @Test
    fun testFunctionJavaUsagesAndOverridesChangeNullability(): Unit = doTest {//todo duplicated nullability
        newParameters[1].setType("String?")
        newParameters[2].setType("Any")

        setType("String?")
    }

    @Test
    fun testFunctionJavaUsagesAndOverridesChangeTypes(): Unit = doTest {
        newParameters[0].setType("String?")
        newParameters[1].setType("Int")
        newParameters[2].setType("Long?")

        setType("Any?")
    }

    @Test
    fun testGenericsWithOverrides(): Unit = doTest {
        newParameters[0].setType("List<C>")
        newParameters[1].setType("A?")
        newParameters[2].setType("U<B>")

        setType("U<C>?")
    }


    @Test
    fun testChangeClassParameter(): Unit = doTest {
        newName = "s"
        setType("String")
    }


    //------------- return type -------------------

    @Test
    fun testSetErrorReturnType(): Unit = doTest {
        setType("XYZ")
    }

    @Test
    fun testChangeReturnTypeToNonUnit(): Unit = doTest {
        setType("Int")
    }


    @Test
    fun testChangeReturnType(): Unit = doTest { setType("Float") }

    @Test
    fun testAddReturnType(): Unit = doTest { setType("Float") }

    @Test
    fun testRemoveReturnType(): Unit = doTest { setType("Unit") }

    @Test
    fun testReturnTypeViaCodeFragment(): Unit = doTest {
        newName = "bar"
        setType("A<T, U>")
    }

    // ---- constructors --------------

    @Test
    fun testAddParameterToAnnotation(): Unit = doTest {
        val defaultValueForCall = KtPsiFactory(project).createExpression("3")
        addParameter(createKotlinIntParameter(name = "p3", defaultValueForCall = defaultValueForCall))
    }

    @Test
    fun testSecondaryConstructor(): Unit = doTestAndIgnoreConflicts {
        val defaultValueForCall = KtPsiFactory(project).createExpression("\"foo\"")
        addParameter(createKotlinStringParameter(defaultValueForCall = defaultValueForCall))
    }

    @Test
    fun testPrimaryConstructorOnConstructorKeyword(): Unit = doTest {
        val defaultValueForCall = KtPsiFactory(project).createExpression("\"foo\"")
        addParameter(createKotlinStringParameter(defaultValueForCall = defaultValueForCall))
    }

    @Test
    fun testPrimaryConstructorByThisRef(): Unit = doTest {
        val defaultValueForCall = KtPsiFactory(project).createExpression("\"foo\"")
        addParameter(createKotlinStringParameter(defaultValueForCall = defaultValueForCall))
    }

    @Test
    fun testPrimaryConstructorBySuperRef(): Unit = doTest {
        val defaultValueForCall = KtPsiFactory(project).createExpression("\"foo\"")
        addParameter(createKotlinStringParameter(defaultValueForCall = defaultValueForCall))
    }

    @Test
    fun testSecondaryConstructorByThisRef(): Unit = doTest {
        val defaultValueForCall = KtPsiFactory(project).createExpression("\"foo\"")
        addParameter(createKotlinStringParameter(defaultValueForCall = defaultValueForCall))
    }

    @Test
    fun testSecondaryConstructorBySuperRef(): Unit = doTest {
        val defaultValueForCall = KtPsiFactory(project).createExpression("\"foo\"")
        addParameter(createKotlinStringParameter(defaultValueForCall = defaultValueForCall))
    }

    @Test
    fun testRemoveEnumConstructorParameter(): Unit = doTest { removeParameter(1) }

    @Test
    fun testRemoveAllEnumConstructorParameters(): Unit = doTest { clearParameters() }

    @Test
    fun testConstructor(): Unit = doTest {
        setNewVisibility(KaSymbolVisibility.PUBLIC)

        newParameters[0].valOrVar = KotlinValVar.Var
        newParameters[1].valOrVar = KotlinValVar.None
        newParameters[2].valOrVar = KotlinValVar.Val

        newParameters[0].name = "_x1"
        newParameters[1].name = "_x2"
        newParameters[2].name = "_x3"

        newParameters[1].setType("Float?")
    }

    @Test
    fun testAddValParameterToConstructorConflictWithClass(): Unit = doTestConflict {
        val parameter = createKotlinIntParameter("c")
        parameter.valOrVar = KotlinValVar.Val
        addParameter(parameter)
    }

    @Test
    fun testAddValParameterToConstructorConflictWithProperty(): Unit = doTestConflict {
        val parameter = createKotlinIntParameter("p")
        parameter.valOrVar = KotlinValVar.Val
        addParameter(parameter)
    }

    @Test
    fun testAddValParameterToConstructorConflictWithFunction(): Unit = doTest {
        val parameter = createKotlinParameter("f", "() -> Unit", null, false)
        parameter.valOrVar = KotlinValVar.Val
        addParameter(parameter)
    }

    @Test
    fun testGenericConstructor(): Unit = doTest {
        setNewVisibility(KaSymbolVisibility.PUBLIC)

        newParameters[0].valOrVar = KotlinValVar.Var
        newParameters[1].valOrVar = KotlinValVar.None
        newParameters[2].valOrVar = KotlinValVar.Val

        newParameters[0].name = "_x1"
        newParameters[1].name = "_x2"
        newParameters[2].name = "_x3"

        newParameters[1].setType("Double?")
    }

    @Test
    fun testAddConstructorVisibility(): Unit = doTest {
        setNewVisibility(KaSymbolVisibility.PROTECTED)

        val newParameter = createKotlinParameter("x", "Any", KtPsiFactory(project).createExpression("12")).apply {
            valOrVar = KotlinValVar.Val
        }
        addParameter(newParameter)
    }

    @Test
    fun testChangeConstructorPropertyWithChild(): Unit = doTest {
        val parameterInfo = newParameters[0]
        parameterInfo.name = "b"
        parameterInfo.setType("Int")
    }

    @Test
    fun testChangeConstructorPropertyWithChildCallableReferences(): Unit = doTest {
        newParameters[0].name = "b"
    }

    @Test
    fun testChangeConstructorPropertyWithChild2(): Unit = doTest {
        val parameterInfo = newParameters[0]
        parameterInfo.name = "b"
        parameterInfo.setType("Int")
    }

    @Test
    fun testPrimaryConstructorByRef(): Unit = doTest {
        val defaultValueForCall = KtPsiFactory(project).createExpression("1")
        addParameter(createKotlinIntParameter(name = "n", defaultValueForCall = defaultValueForCall))
    }

    @Test
    fun testSyntheticPrimaryConstructorByRef(): Unit = doTest {
        val defaultValueForCall = KtPsiFactory(project).createExpression("1")
        addParameter(createKotlinIntParameter(name = "n", defaultValueForCall = defaultValueForCall))
    }

    @Test
    fun testChangeConstructorVisibility(): Unit = doTest { setNewVisibility(KaSymbolVisibility.PROTECTED) }

    @Test
    fun testDoNotApplyPrimarySignatureToSecondaryCalls(): Unit = doTest {
        val newParameters = newParameters
        setNewParameter(0, newParameters[1])
        setNewParameter(1, newParameters[0])
    }

    // ------- JvmOverloads ---------------

    private fun doTestJvmOverloadedAddDefault(index: Int) = doTestAndIgnoreConflicts {
        val defaultValue = KtPsiFactory(project).createExpression("2")
        addParameter(
            createKotlinIntParameter(name = "n", defaultValueForCall = defaultValue, defaultValueAsDefaultParameter = true),
            index,
        )
    }

    private fun doTestJvmOverloadedAddNonDefault(index: Int) = doTestAndIgnoreConflicts {
        val defaultValue = KtPsiFactory(project).createExpression("2")
        addParameter(
            createKotlinIntParameter(name = "n", defaultValueForCall = defaultValue),
            index,
        )
    }


    @Test
    fun testJvmOverloadedSwapParams1(): Unit = doTestAndIgnoreConflicts { swapParameters(1, 2) }

    @Test
    fun testJvmOverloadedSwapParams2(): Unit = doTestAndIgnoreConflicts { swapParameters(0, 2) }//todo

    @Test
    fun testJvmOverloadedConstructorSwapParams(): Unit = doTestAndIgnoreConflicts { swapParameters(1, 2) }

    @Test
    fun testJvmOverloadedAddDefault1(): Unit = doTestJvmOverloadedAddDefault(0)

    @Test
    fun testJvmOverloadedAddDefault2(): Unit = doTestJvmOverloadedAddDefault(1)

    @Test
    fun testJvmOverloadedAddDefault3(): Unit = doTestJvmOverloadedAddDefault(-1)

    @Test
    fun testJvmOverloadedAddNonDefault1(): Unit = doTestJvmOverloadedAddNonDefault(0)

    @Test
    fun testJvmOverloadedAddNonDefault2(): Unit = doTestJvmOverloadedAddNonDefault(1)

    @Test
    fun testJvmOverloadedAddNonDefault3(): Unit = doTestJvmOverloadedAddNonDefault(-1)

    @Test
    fun testJvmOverloadedRemoveDefault1(): Unit = doTestAndIgnoreConflicts { removeParameter(0) }

    @Test
    fun testJvmOverloadedRemoveDefault2(): Unit = doTestAndIgnoreConflicts { removeParameter(1) }

    @Test
    fun testJvmOverloadedRemoveDefault3(): Unit = doTestAndIgnoreConflicts { removeParameter(getNewParameters().size - 1) }

    @Test
    fun testJvmOverloadedRemoveNonDefault1(): Unit = doTestAndIgnoreConflicts { removeParameter(0) }

    @Test
    fun testJvmOverloadedRemoveNonDefault2(): Unit = doTestAndIgnoreConflicts { removeParameter(1) }

    @Test
    fun testJvmOverloadedRemoveNonDefault3(): Unit = doTestAndIgnoreConflicts { removeParameter(getNewParameters().size - 1) }

    // ---- operators -------------------

    @Test
    fun testAddParameterToInvokeFunction(): Unit = doTest {
        addNewIntParameterWithValue(false)
    }

    @Test
    fun testAddParameterToInvokeFunctionFromObject(): Unit = doTest {
        addNewIntParameterWithValue(false)
    }

    @Test
    fun testInvokeConventionAddParameter(): Unit = doTest {
        addParameter(createKotlinParameter("b", "Boolean", KtPsiFactory(project).createExpression("false")))
    }

    @Test
    fun testInvokeOperatorInClass(): Unit = doTest {
        addParameter(createKotlinIntParameter(defaultValueForCall = kotlinDefaultIntValue))
    }

    @Test
    fun testInvokeOperatorInObject(): Unit = doTest {
        addParameter(createKotlinIntParameter(defaultValueForCall = kotlinDefaultIntValue))
    }

    @Test
    fun testGetConventionParameterToReceiver(): Unit = doTestConflict { receiverParameterInfo = newParameters[0] }

    @Test
    fun testGetConventionReceiverToParameter(): Unit = doTest { receiverParameterInfo = null }

    @Test
    fun testInvokeConventionParameterToReceiver(): Unit = doTestConflict { receiverParameterInfo = newParameters[0] }

    @Test
    fun testInvokeConventionReceiverToParameter(): Unit = doTest { receiverParameterInfo = null }

    @Test
    fun testInvokeConventionRemoveParameter(): Unit = doTest { removeParameter(0) }

    @Test
    fun testGetConventionAddParameter(): Unit = doTest {
        addParameter(createKotlinParameter("b", originalType = "Boolean", KtPsiFactory(project).createExpression("false")))
    }

    @Test
    fun testGetConventionRenameToFoo(): Unit = doTest { newName = "foo" }

    @Test
    fun testGetConventionRenameToInvoke(): Unit = doTest { newName = "invoke" }

    @Test
    fun testGetConventionSwapParameters(): Unit = doTest { swapParameters(0, 1) }

    @Test
    fun testInvokeConventionSwapParameters(): Unit = doTest { swapParameters(0, 1) }

    @Test
    fun testInvokeConventionRenameToFoo(): Unit = doTest { newName = "foo" }

    @Test
    fun testInvokeConventionRenameToGet(): Unit = doTest { newName = "get" }

    @Test
    fun testGetConventionRemoveParameter(): Unit = doTest { removeParameter(0) }

    @Test
    fun testJvmOverloadedRenameParameter(): Unit = doTest { newParameters[0].name = "aa" }

    // ------- java super ------------
    @Test
    fun testChangeJavaMethod(): Unit = doJavaTest { newParameters.add(ParameterInfoImpl(-1, "i", PsiTypes.intType())) }

    @Test
    fun testChangeJavaMethodWithPrimitiveType(): Unit = doJavaTest { newParameters.add(ParameterInfoImpl(-1, "s", stringPsiType)) }

    @Test
    fun testChangeJavaMethodWithBoxedType(): Unit = doJavaTest { newParameters.add(ParameterInfoImpl(-1, "s", stringPsiType)) }

    @Test
    fun testChangeJavaMethodWithFlexibleMutableType(): Unit = doJavaTest { newParameters.add(ParameterInfoImpl(-1, "s", stringPsiType)) }

    @Test
    fun testChangeJavaMethodWithNestedFlexibleType(): Unit = doJavaTest { newParameters.add(ParameterInfoImpl(-1, "i", PsiTypes.intType())) }

    @Test
    fun testChangeJavaMethodWithFlexibleMutableType1(): Unit = doJavaTest { newParameters.add(ParameterInfoImpl(-1, "s", stringPsiType)) }

    @Test
    fun testChangeJavaMethodWithRawType(): Unit = doJavaTest { newParameters.add(ParameterInfoImpl(-1, "i", PsiTypes.intType())) }

    @Test
    fun testSimpleFlexibleType(): Unit = doJavaTest { newParameters.add(javaIntegerParameter()) }

    @Test
    fun testSimpleFlexibleType2(): Unit = doJavaTest { newParameters.add(javaIntegerParameter()) }

    @Test
    fun testMutableFlexibleType(): Unit = doJavaTest { newParameters.add(javaIntegerParameter()) }

    @Test
    fun testMutableFlexibleType2(): Unit = doJavaTest { newParameters.add(javaIntegerParameter()) }

    @Test
    fun testMutableFlexibleType3(): Unit = doJavaTest { newParameters.add(javaIntegerParameter()) }

    @Test
    fun testMutableFlexibleType4(): Unit = doJavaTest { newParameters.add(javaIntegerParameter()) }

    @Test
    fun testMutableFlexibleType5(): Unit = doJavaTest { newParameters.add(javaIntegerParameter()) }

    @Test
    fun testMutableFlexibleType6(): Unit = doJavaTest { newParameters.add(javaIntegerParameter()) }

    @Test
    fun testMutableFlexibleType7(): Unit = doJavaTest { newParameters.add(javaIntegerParameter()) }

    @Test
    fun testMutableFlexibleType8(): Unit = doJavaTest { newParameters.add(javaIntegerParameter()) }

    private fun javaIntegerParameter() = ParameterInfoImpl(-1, "integer", PsiTypes.intType())

    @Test
    fun testJavaMethodKotlinUsages(): Unit = doJavaTest {
        newName = "bar"
        newParameters.removeAt(1)
    }

    @Test
    fun testJavaConstructorKotlinUsages(): Unit = doJavaTest { newParameters.removeAt(1) }

    @Test
    fun testSAMAddToEmptyParamList(): Unit = doJavaTest { newParameters.add(ParameterInfoImpl(-1, "s", stringPsiType)) }

    @Test
    fun testSAMAddToEmptyParamListFromKotlin(): Unit = doTest {
        addParameter(createKotlinIntParameter())
    }

    @Test
    fun testSAMAddToSingletonParamList(): Unit = doJavaTest { newParameters.add(0, ParameterInfoImpl(-1, "n", PsiTypes.intType())) }

    @Test
    fun testSAMAddToNonEmptyParamList(): Unit = doJavaTest { newParameters.add(ParameterInfoImpl(-1, "o", objectPsiType)) }

    @Test
    fun testSAMRemoveSingletonParamList(): Unit = doJavaTest { newParameters.clear() }

    @Test
    fun testSAMRemoveParam(): Unit = doJavaTest { newParameters.removeAt(0) }

    @Test
    fun testSAMRenameParam(): Unit = doJavaTest { newParameters[0].name = "p" }

    @Test
    fun testSAMChangeParamType(): Unit = doJavaTest { newParameters[0].setType(objectPsiType) }

    @Test
    fun testJavaParameterToNotNull(): Unit = doJavaTest {
        val notNullString =
            JavaPsiFacade.getElementFactory(project).createTypeFromText("@org.jetbrains.annotations.NotNull String", method)
        newParameters[0].setType(notNullString)
    }

    @Test
    fun testSAMRenameMethod(): Unit = doJavaTest { newName = "bar" }

    @Test
    fun testSAMChangeMethodReturnType(): Unit = doJavaTest { newReturnType = objectPsiType }

    @Test
    fun testGenericsWithSAMConstructors(): Unit = doJavaTest {
        newParameters[0].setType(psiFactory.createTypeFromText("java.util.List<X<B>>", method.parameterList))
        newParameters[1].setType(psiFactory.createTypeFromText("X<java.util.Set<A>>", method.parameterList))

        newReturnType = psiFactory.createTypeFromText("X<java.util.List<A>>", method)
    }

    @Test
    fun testJavaConstructorInDelegationCall(): Unit = doJavaTest { newParameters.add(ParameterInfoImpl(-1, "s", stringPsiType, "\"foo\"")) }


    @Test
    fun testJavaConstructorBySuperRef(): Unit = doJavaTest { newParameters.add(ParameterInfoImpl(-1, "s", stringPsiType, "\"foo\"")) }

    @Test
    fun testJavaMethodOverridesReplaceParam(): Unit = doJavaTestConflict {
        newReturnType = stringPsiType
        newParameters[0] = ParameterInfoImpl(-1, "x", PsiTypes.intType(), "1")
    }

    @Test
    fun testJavaMethodOverridesChangeParam(): Unit = doJavaTest {
        newReturnType = stringPsiType

        newParameters[0].name = "x"
        newParameters[0].setType(PsiTypes.intType())
    }

    @OptIn(KaAllowAnalysisOnEdt::class)
    @Test
    fun testJavaParameterPropagation(): Unit = doJavaTest {
        newParameters.add(ParameterInfoImpl(-1, "n", PsiTypes.intType(), "1"))
        newParameters.add(ParameterInfoImpl(-1, "s", stringPsiType, "\"abc\""))

        val classA = JavaFullClassNameIndex.getInstance().getClasses("A", project, project.allScope()).first { it.name == "A" }
        val methodBar = classA.methods.first { it.name == "bar" }
        parameterPropagationTargets.add(methodBar)

        val functionTest = KotlinTopLevelFunctionFqnNameIndex.get("test", project, project.allScope()).first()
        // FIXME: KTIJ-40145
        allowAnalysisOnEdt {
            analyze(functionTest) {
                parameterPropagationTargets.add(functionTest.symbol.asPsiMethods().first())
            }
        }
    }


    @Test
    fun testJavaConstructorParameterPropagation(): Unit = doJavaTest {
        newParameters.add(ParameterInfoImpl(-1, "n", PsiTypes.intType(), "1"))
        parameterPropagationTargets.addAll(findCallers(method))
    }

    @Test
    fun testJavaMethodOverridesOmitUnitType(): Unit = doJavaTest {}

    @Test
    fun testKotlinOverridingJavaWithDifferentParamName(): Unit = doJavaTest {
        newParameters.add(ParameterInfoImpl(-1, "n", PsiTypes.intType()))
    }

    @Test
    fun testRemoveParameterFromFunctionWithReceiver(): Unit = doJavaTest { newParameters.clear() }

    @Test
    fun testAddParameterFromFunctionWithReceiver(): Unit = doJavaTest { newParameters.add(ParameterInfoImpl(-1, "i", PsiTypes.intType())) }

    // ---- data class ---------
    @Test
    fun testRemoveDataClassParameter(): Unit = runAndCheckConflicts {
        doTest { removeParameter(1) }
    }
    @Test
    fun testSwapDataClassParameters(): Unit = doTest {
        swapParameters(0, 2)
        swapParameters(1, 2)
    }

    @Test
    fun testAddDataClassParameter(): Unit = doTest {
        //different name validation schema
        addParameter(
            createKotlinIntParameter("c", KtPsiFactory(project).createExpression("3")).apply { valOrVar = KotlinValVar.Val },
            1,
        )
    }

    @Test
    fun testRemoveAllOriginalDataClassParameters(): Unit = runAndCheckConflicts {
        doTest {
            val psiFactory = KtPsiFactory(project)

            swapParameters(1, 2)
            setNewParameter(
                0,
                createKotlinIntParameter("d", psiFactory.createExpression("4")).apply { valOrVar = KotlinValVar.Val }
            )

            setNewParameter(
                2,
                createKotlinIntParameter("e", psiFactory.createExpression("5")).apply { valOrVar = KotlinValVar.Val }
            )
        }
    }

    //-------------------- K2 only --------------------
    @Test
    fun testJavaMethodJvmStaticKotlinUsages(): Unit = doTest {
        swapParameters(0, 1)
    }

    private inline fun <reified T> doTestTargetDeclaration(code: String, name: String) {
        myFixture.configureByText("dummy.kt", code)
        val element = findTargetElement() as KtElement
        runReadAction {
            val declaration = KotlinChangeSignatureHandler.findDeclaration(element, element, project, editor)!!
            assertEquals(T::class, declaration::class)
            assertEquals(name, (declaration as PsiNamedElement).name)
        }
    }

    @Test
    fun testJavaTarget() {
        myFixture.addClass("public class A { public void fooBar() {} }")
        doTestTargetDeclaration<PsiMethodImpl>("class B { fun m(a: A) { a.fooB<caret>ar() } }", "fooBar")
    }

    @Test
    fun testKotlinTarget() {
        doTestTargetDeclaration<KtNamedFunction>("class B { fun m() { fooB<caret>ar() } fun fooBar(){} }", "fooBar")
    }

    private fun doTestConflict(code: String, conflict: String) {
        myFixture.configureByText("dummy.kt", code)
        val element = findTargetElement() as KtElement
        try {
            runReadAction { KotlinChangeSignatureHandler.findDeclaration(element, element, project, editor) }
        } catch (e: CommonRefactoringUtil.RefactoringErrorHintException) {
            assertEquals(conflict, e.message)
            return
        }
        fail<Unit>("Expected conflict message")
    }

    @Test
    fun testStdlib() {
        doTestConflict("fun main() { lis<caret>tOf(\"\") } ", "Cannot perform refactoring.\nLibrary declarations cannot be changed")
    }

    @Test
    fun testInterface() {
        doTestConflict(
            "interface <caret>A {}",
            "Cannot perform refactoring.\nThe caret should be positioned at the name of the function or constructor to be refactored."
        )
    }

    @Test
    fun testLocalVariable() {
        doTestConflict(
            "fun main() { val <caret>x = 42 }",
            "Cannot perform refactoring.\nThe caret should be positioned at the name of the function or constructor to be refactored."
        )
    }

    @Test
    fun testEnumGetEntriesFromJava() {
        myFixture.addFileToProject("A.kt", "enum class A { A1, A2 }")
        myFixture.configureByText("B.java", "class B { void m() { A.get<caret>Entries(); } }")

        try {
            val elementAtCaret = runReadAction { myFixture.elementAtCaret }
            runInEdtAndWait { KotlinChangeSignatureHandler.invoke(myFixture.project, arrayOf(elementAtCaret), null) }
            fail<Unit>("No conflicts found")
        } catch (e: Throwable) {
            val message = when {
                e is BaseRefactoringProcessor.ConflictsInTestsException -> e.messages.sorted().joinToString(separator = "\n")
                e is CommonRefactoringUtil.RefactoringErrorHintException -> e.message
                e is RuntimeException && e.message!!.startsWith("Refactoring cannot be performed") -> e.message
                else -> throw e
            }
            assertEquals(message, "Cannot refactor synthesized function")
        }
    }

    @OptIn(KaAllowAnalysisOnEdt::class)
    @Test
    fun testExpressionFragmentErrors() {
        val psiFile = myFixture.addFileToProject("CommonList.kt", "class CustomList<in T>")
        val fragment = runReadAction { KtPsiFactory(project).createTypeCodeFragment("CustomList<out String>", psiFile) }
        assertTrue(
            runReadAction {
                allowAnalysisOnEdt {
                    analyze(fragment) {
                        fragment.diagnostics().any()
                    }
                }
            }
        )
    }

    @OptIn(KaAllowAnalysisOnEdt::class)
    @Test
    fun testTypeFragmentErrors() {
        val psiFile = myFixture.addFileToProject("CommonList.kt", "class CustomList<in T>")
        val fragment = runReadAction { KtPsiFactory(project).createTypeCodeFragment("", psiFile) }
        val diagnostics = runReadAction {
            allowAnalysisOnEdt {
                analyze(fragment) {
                    fragment.diagnostics()
                        .map { it.defaultMessage }
                        .toList()
                }
            }
        }
        assertTrue(diagnostics.isNotEmpty())
        assertEquals(1, diagnostics.size, "Unexpected diagnostics number")
        assertEquals("Syntax error: Incomplete code.", diagnostics.first())

        runWriteCommandAction(project) {
            fragment.containingFile.fileDocument.setText("CustomList<String>")
            PsiDocumentManager.getInstance(project).commitDocument(fragment.containingFile.fileDocument)
        }

        assertTrue(
            runReadAction {
                allowAnalysisOnEdt {
                    analyze(fragment) {
                        fragment.diagnostics().none()
                    }
                }
            }
        )
    }

    @Test
    fun testToContextParameterClassFunction(): Unit = doTest {
        newParameters[0].isContextParameter = true
    }

    @Test
    fun testToContextParameterClassFunctionWithReturnValue(): Unit = doTest {
        newParameters[0].isContextParameter = true
    }

    @Test
    fun testToContextParameterExtensionClassFunction(): Unit = doTest {
        newParameters[1].isContextParameter = true
    }

    @Test
    fun testToContextParameterExtensionFunction(): Unit = doTest {
        newParameters[1].isContextParameter = true
    }

    @Test
    fun testAddContextParameter(): Unit = doTest {
        val newIntParameter = createKotlinIntParameter(
            defaultValueForCall = kotlinDefaultIntValue,
            defaultValueAsDefaultParameter = true
        )
        newIntParameter.isContextParameter = true
        addParameter(newIntParameter)
    }

    @Test
    fun testAddMultipleContextParameters(): Unit = doTest {
        val psiFactory = KtPsiFactory(project)
        val newIntParameter = createKotlinIntParameter(
            defaultValueForCall = kotlinDefaultIntValue,
            defaultValueAsDefaultParameter = true
        )
        newIntParameter.isContextParameter = true
        val newStringParameter = createKotlinStringParameter("s", defaultValueForCall = psiFactory.createExpression("\"ctx\""))
        newStringParameter.isContextParameter = true
        addParameter(newIntParameter)
        addParameter(newStringParameter)
    }

    @Test
    fun testToContextParameterExtensionTopLevelFunctionReceiver(): Unit = doTest {
        newParameters[0].isContextParameter = true
        receiverParameterInfo = null
    }

    @Test
    fun testToContextParameterClassFunctionFromReceiver(): Unit = doTest {
        newParameters[0].isContextParameter = true
        receiverParameterInfo = null
    }

    @Test
    fun testToContextParameterFromReceiverWithUnqualifiedThisInFunctionalLiteral(): Unit = doTest {
        newParameters[0].isContextParameter = true
        receiverParameterInfo = null
    }

    @Test
    fun testFromContextParameterClassFunction(): Unit = doTest {
        newParameters[0].isContextParameter = false
    }

    @Test
    fun testFromContextParameterClassFunctionSubtyping(): Unit = doTest {
        newParameters[0].isContextParameter = false
    }

    @Test
    fun testFromContextParameterInsideAnotherContextFunction(): Unit = doTest {
        newParameters[0].isContextParameter = false
    }

    @Test
    fun testFromContextParameterExtensionFunction(): Unit = doTest {
        newParameters[0].isContextParameter = false
    }

    @Test
    fun testFromContextParameterClassFunctionToReceiver(): Unit = doTest {
        val parameterInfo = newParameters[0]
        parameterInfo.isContextParameter = false
        receiverParameterInfo = parameterInfo
    }

    @Test
    fun testFromContextParameterClassFunctionToReceiver1(): Unit = doTest {
        val parameterInfo = newParameters[0]
        parameterInfo.isContextParameter = false
        receiverParameterInfo = parameterInfo
    }

    @Test
    fun testFromContextParameterToParameter(): Unit = doTest {
        val parameterInfo = newParameters[0]
        parameterInfo.isContextParameter = false
    }

    @Test
    fun testContextParameterToReceiver(): Unit = doTest {
        val parameterInfo = newParameters[0]
        parameterInfo.isContextParameter = false
        receiverParameterInfo = parameterInfo
    }

    @Test
    fun testExplicitContextArgumentToReceiver(): Unit = doTest {
        val parameterInfo = newParameters[0]
        parameterInfo.isContextParameter = false
        receiverParameterInfo = parameterInfo
    }

    @Test
    fun testExplicitContextArgumentThisToReceiver(): Unit = doTest {
        val parameterInfo = newParameters[0]
        parameterInfo.isContextParameter = false
        receiverParameterInfo = parameterInfo
    }

    @Test
    fun testPropertyContextArgumentThisToReceiver(): Unit = doTest {
        val parameterInfo = newParameters[0]
        parameterInfo.isContextParameter = false
        receiverParameterInfo = parameterInfo
    }

    @Test
    fun testExplicitContextArgumentClassThisToReceiver(): Unit = doTest {
        val parameterInfo = newParameters[0]
        parameterInfo.isContextParameter = false
        receiverParameterInfo = parameterInfo
    }

    @Test
    fun testDeleteUsedContextParameter(): Unit = doTestConflict {
        removeContextParameter(0)
    }

    @Test
    fun testChangingTypeOfContextParameter(): Unit = doTest {
        newParameters[0].setType("kotlin.String")
    }

    @Test
    fun testChangingContextParametersOrder(): Unit = doTest {
        swapParameters(0, 1)
    }

    @Test
    fun testConflictingRenameContextParameter(): Unit = doTestConflict {
        newParameters[0].name = "a"
    }

    @Test
    fun testRenameContextParameter(): Unit = doTest {
        newParameters[0].name = "a"
    }

    @Test
    fun testContextParameterInDeepHierarchy(): Unit = doTest {
        newParameters[0].isContextParameter = false
    }

    @Test
    fun testFromContextParameterCalledInAnonymousContext(): Unit = doTest {
        newParameters[0].isContextParameter = false
    }

    @Test
    fun testFromContextParameterPreserveAnnotations(): Unit = doTest {
        newParameters[0].isContextParameter = false
    }

    @Test
    fun testConvertToContextParameterInDeepHierarchy(): Unit = doTest {
        newParameters[1].isContextParameter = true
    }

    @Test
    fun testFromContextParameterNormalParameterConflict(): Unit = doTest {
        newParameters[0].isContextParameter = false
    }

    @Test
    fun testFromPropertyContextParameterToReceiver(): Unit = doTest {
        val parameterInfo = newParameters[0]
        parameterInfo.isContextParameter = false
        receiverParameterInfo = parameterInfo
    }

    @Test
    fun testContextParameterAndNewParameter(): Unit = doTest {
        addParameter(createKotlinIntParameter())
    }

    //-------------------- callable references --------------------
    private fun KotlinChangeInfo.receiver(): KotlinParameterInfo =
        requireNotNull(receiverParameterInfo) { "Test data must declare an extension receiver" }

    @Test
    fun testCallableReferenceAddParameter(): Unit = doTestConflict {
        addParameter(createKotlinIntParameter(defaultValueForCall = kotlinDefaultIntValue))
    }

    @Test
    fun testCallableReferenceRemoveParameter(): Unit = doTestConflict {
        removeParameter(0)
    }

    @Test
    fun testCallableReferenceReorderParameters(): Unit = doTestConflict {
        swapParameters(0, 1)
    }

    @Test
    fun testCallableReferenceRetypeParameter(): Unit = doTestConflict {
        newParameters[0].setType("String")
    }

    @Test
    fun testCallableReferenceChangeReturnType(): Unit = doTestConflict {
        setType("Any")
    }

    @Test
    fun testCallableReferenceRewriteAndRetypeParameter(): Unit = doTestConflict {
        receiverParameterInfo = newParameters[0]
        newParameters[1].setType("String")
    }

    @Test
    fun testCallableReferenceRetypeObjectBoundReceiver(): Unit = doTestConflict {
        receiver().setType("CharSequence")
    }

    @Test
    fun testCallableReferenceRetypeUnboundReceiver(): Unit = doTest {
        receiver().setType("CharSequence")
    }

    @Test
    fun testCallableReferenceRenameParameter(): Unit = doTest {
        newParameters[0].name = "renamed"
    }

    @Test
    fun testCallableReferenceRenameFunction(): Unit = doTest {
        newName = "renamed"
    }

    @Test
    fun testCallableReferenceRenameFunctionQualified(): Unit = doTest {
        newName = "renamed"
    }

    @Test
    fun testCallableReferenceRenameFunctionBoundReceiver(): Unit = doTest {
        newName = "renamed"
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
