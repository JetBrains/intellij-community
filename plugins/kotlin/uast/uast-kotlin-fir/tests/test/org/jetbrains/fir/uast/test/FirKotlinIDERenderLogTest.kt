// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.fir.uast.test

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.io.URLUtil
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UFile
import org.jetbrains.uast.UastFacade
import org.jetbrains.uast.test.kotlin.AbstractKotlinRenderLogTest
import org.jetbrains.uast.test.kotlin.TEST_KOTLIN_MODEL_DIR
import org.junit.jupiter.api.Test
import java.io.File

@TestApplication
internal class FirKotlinIDERenderLogTest : AbstractKotlinRenderLogTest {
    companion object {
        private val descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceFullJdk()
        private val projectFixture = kotlinProjectFixture(descriptor)
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = descriptor)

    override fun checkLeak(node: UElement) {}

    override fun getTestFile(testName: String, ext: String): File {
        if (ext.endsWith(".txt")) {
            val testFile = super.getTestFile(testName, ext.removeSuffix(".txt") + "-ide.txt")
            if (testFile.exists()) return testFile
        }
        return super.getTestFile(testName, ext)
    }

    override fun getRenderFile(testName: String): File {
        val firFile = getTestFile(testName, "render.fir.txt")
        if (firFile.exists()) return firFile
        return super.getRenderFile(testName)
    }

    override fun getLogFile(testName: String): File {
        val logFile = getTestFile(testName, "log.fir.txt")
        if (logFile.exists()) return logFile
        return super.getLogFile(testName)
    }

    /**
     * Configures the file [testName] of [TEST_KOTLIN_MODEL_DIR] in the fixture.
     * Then it calls [checkCallback] with the UAST file in a read action.
     */
    private fun doTest(testName: String, checkCallback: (String, UFile) -> Unit = { testName, file -> check(testName, file) }) {
        val testFile = TEST_KOTLIN_MODEL_DIR.listFiles { pathname -> pathname.nameWithoutExtension == testName }.first()
        val vfs = VirtualFileManager.getInstance().getFileSystem(URLUtil.FILE_PROTOCOL)
        val virtualFile = vfs.findFileByPath(testFile.canonicalPath)!!

        val psiFile = myFixture.configureByText(virtualFile.name, File(virtualFile.canonicalPath!!).readText())
        runReadAction {
            val uFile = UastFacade.convertElementWithParent(psiFile, null) ?: error("Can't get UFile for $testName")
            checkCallback(testName, uFile as UFile)
        }
    }

    @Test
    fun testLocalDeclarations(): Unit = doTest("LocalDeclarations")

    @Test
    fun testSimple(): Unit = doTest("Simple")

    @Test
    fun testWhenIs(): Unit = doTest("WhenIs")

    @Test
    fun testWhenElse(): Unit = doTest("WhenElse")

    @Test
    fun testDefaultImpls(): Unit = doTest("DefaultImpls")

    @Test
    fun testBitwise(): Unit = doTest("Bitwise")

    @Test
    fun testElvis(): Unit = doTest("Elvis")

    @Test
    fun testPropertyAccessors(): Unit = doTest("PropertyAccessors")

    @Test
    fun testPropertyInitializer(): Unit = doTest("PropertyInitializer")

    @Test
    fun testPropertyInitializerWithoutSetter(): Unit = doTest("PropertyInitializerWithoutSetter")

    @Test
    fun testAnnotationParameters(): Unit = doTest("AnnotationParameters")

    @Test
    fun testEnumValueMembers(): Unit = doTest("EnumValueMembers")

    @Test
    fun testEnumValuesConstructors(): Unit = doTest("EnumValuesConstructors")

    @Test
    fun testStringTemplate(): Unit = doTest("StringTemplate")

    @Test
    fun testStringTemplateComplex(): Unit = doTest("StringTemplateComplex")

    @Test
    fun testStringTemplateComplexForUInjectionHost(): Unit = doTest("StringTemplateComplexForUInjectionHost")

    @Test
    fun testQualifiedConstructorCall(): Unit = doTest("QualifiedConstructorCall")

    @Test
    fun testLocalVariableWithAnnotation(): Unit = doTest("LocalVariableWithAnnotation")

    @Test
    fun testPropertyWithAnnotation(): Unit = doTest("PropertyWithAnnotation")

    @Test
    fun testIfStatement(): Unit = doTest("IfStatement")

    @Test
    fun testInnerClasses(): Unit = doTest("InnerClasses")

    @Test
    fun testDestructuringDeclaration(): Unit = doTest("DestructuringDeclaration")

    @Test
    fun testDefaultParameterValues(): Unit = doTest("DefaultParameterValues")

    @Test
    fun testParameterPropertyWithAnnotation(): Unit = doTest("ParameterPropertyWithAnnotation")

    @Test
    fun testParametersWithDefaultValues(): Unit = doTest("ParametersWithDefaultValues")

    @Test
    fun testUnexpectedContainer(): Unit = doTest("UnexpectedContainerException")

    @Test
    fun testWhenStringLiteral(): Unit = doTest("WhenStringLiteral")

    @Test
    fun testWhenAndDestructing(): Unit = doTest("WhenAndDestructing") { testName, file -> check(testName, file, false) }

    @Test
    fun testSuperCalls(): Unit = doTest("SuperCalls")

    @Test
    fun testConstructors(): Unit = doTest("Constructors")

    @Test
    fun testReceiverFun(): Unit = doTest("ReceiverFun")

    @Test
    fun testAnonymous(): Unit = doTest("Anonymous")

    @Test
    fun testAnnotationComplex(): Unit = doTest("AnnotationComplex")

    @Test
    fun testParametersDisorder(): Unit = doTest("ParametersDisorder") { testName, file ->
        // disabled due to inconsistent parents for 2-receivers call (KT-22344)
        check(testName, file, false)
    }

    @Test
    fun testLambdas(): Unit = doTest("Lambdas")

    @Test
    fun testTypeReferences(): Unit = doTest("TypeReferences")

    @Test
    fun testDelegate(): Unit = doTest("Delegate")

    @Test
    fun testConstructorDelegate(): Unit = doTest("ConstructorDelegate") { testName, file ->
        // Igor Yakovlev told that delegation is a little bit broken in ULC and not expected to be fixed
        check(testName, file, false)
    }

    @Test
    fun testLambdaReturn(): Unit = doTest("LambdaReturn")

    @Test
    fun testReified(): Unit = doTest("Reified")

    @Test
    fun testReifiedReturnType(): Unit = doTest("ReifiedReturnType")

    @Test
    fun testReifiedParameters(): Unit = doTest("ReifiedParameters")

    @Test
    fun testSuspend(): Unit = doTest("Suspend")

    @Test
    fun testDeprecatedHidden(): Unit = doTest("DeprecatedHidden")

    @Test
    fun testTryCatch(): Unit = doTest("TryCatch")

    @Test
    fun testComments(): Unit = doTest("Comments")
}
