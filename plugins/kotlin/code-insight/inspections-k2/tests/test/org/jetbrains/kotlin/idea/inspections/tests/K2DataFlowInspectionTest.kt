// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections.tests

import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.codeInsight.inspections.dfa.KotlinConstantConditionsInspection
import org.jetbrains.kotlin.idea.inspections.KotlinInspectionTester
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
@TestRoot("idea/tests")
@TestMetadata("testData/inspections/dfa")
class K2DataFlowInspectionTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, defaultDescriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())

    @BeforeEach
    fun addEntryPointAnnotation() {
        KotlinInspectionTester.addEntryPointAnnotation(fixture.project)
    }

    @AfterEach
    fun invalidateK2CachesAndRemoveEntryPointAnnotation() {
        runInEdtAndWait { fixture.project.invalidateCaches() }
        KotlinInspectionTester.removeEntryPointAnnotation(fixture.project)
    }

    @Test
    fun testAlwaysZero(): Unit = doTest()
    @Test
    @Suppress("ClassExplicitlyAnnotation")
    fun testAnnotationInJava() {
        fixture.addClass("""
            import java.lang.annotation.Annotation;

            @interface Storage {}

            public class FileStorageAnnotation implements Storage {
                @Override
                public Class<? extends Annotation> annotationType() {
                    throw new UnsupportedOperationException("Method annotationType not implemented in " + getClass());
                }
            }
        """.trimIndent())
        doTest()
    }
    @Test
    fun testAnyType(): Unit = doTest()
    @Test
    fun testArrays(): Unit = doTest()
    @Test
    fun testAssertApply(): Unit = doTest()
    @Test
    fun testBoolean(): Unit = doTest()
    @Test
    fun testBooleanConst(): Unit = doTest()
    @Test
    fun testBooleanConstFlag(): Unit = doTest()
    @Test
    fun testBoxedInt(): Unit = doTest()
    @Test
    fun testBrokenCodeK2(): Unit = doTest()
    @Test
    fun testCallWithSideEffect(): Unit = doTest()
    @Test
    fun testCastArray(): Unit = doTest()
    @Test
    fun testCastGenericMethodReturn(): Unit = doTest()
    @Test
    fun testCharExtension(): Unit = doTest()
    @Test
    fun testClassRef(): Unit = doTest()
    @Test
    fun testCollectionConstructors(): Unit = doTest()
    @Test
    fun testCompareInLoop(): Unit = doTest()
    @Test
    fun testComparison(): Unit = doTest()
    @Test
    fun testComparisonNoValues(): Unit = doTest(false)
    @Test
    fun testConstantDivisionByZero(): Unit = doTest()
    @Test
    fun testConstantWithDifferentType(): Unit = doTest()
    @Test
    fun testContextParameter(): Unit = doTest()
    @Test
    fun testContractForNumber(): Unit = doTest()
    @Test
    fun testCustomObjectComparisonK2(): Unit = doTest()
    @Test
    fun testCustomOperator(): Unit = doTest()
    @Test
    fun testDestructuringInLoop(): Unit = doTest()
    @Test
    fun testDoubleComparison(): Unit = doTest()
    @Test
    fun testEnumComparison(): Unit = doTest()
    @Test
    fun testEnumOrdinal(): Unit = doTest()
    @Test
    fun testExclamationK2(): Unit = doTest()
    @Test
    fun testExtensionImplicitThis(): Unit = doTest()
    @Test
    fun testFieldAliasing(): Unit = doTest()
    @Test
    fun testForLoop(): Unit = doTest()
    @Test
    fun testGenericAgainstNumber(): Unit = doTest()
    @Test
    fun testGenericIntersectionWithPrimitive(): Unit = doTest()
    @Test
    fun testInRange(): Unit = doTest()
    @Test
    fun testInIterable(): Unit = doTest()
    @Test
    fun testIncompleteCode1K2(): Unit = doTest()
    @Test
    fun testInlineClass(): Unit = doTest()
    @Test
    fun testInlineLambda(): Unit = doTest()
    @Test
    fun testInlineLambdaParameterNonLocalReturn(): Unit = doTest()
    @Test
    fun testInlineStandardCalls(): Unit = doTest()
    @Test
    fun testIndices(): Unit = doTest()
    @Test
    fun testErrorTypes(): Unit = doTest()
    @Test
    fun testJavaFields() {
        fixture.addClass("""
            public class Point {
                public int x, y;
            }""".trimIndent()
        )
        doTest()
    }
    @Test
    fun testJavaMethods(): Unit = doTest()
    @Test
    fun testJavaConstant(): Unit = doTest()
    @Test
    fun testJavaTypeK2(): Unit = doTest()
    @Test
    fun testJavaClassGetSimpleName(): Unit = doTest()
    @Test
    fun testLambda(): Unit = doTest()
    @Test
    fun testLanguageConstructs(): Unit = doTest()
    @Test
    fun testLastIndex(): Unit = doTest()
    @Test
    fun testLetNonLocalReturn(): Unit = doTest()
    @Test
    fun testList(): Unit = doTest()
    @Test
    fun testListApply(): Unit = doTest()
    @Test
    fun testLocalFunctionDeconstruction(): Unit = doTest()
    @Test
    fun testMapEmpty(): Unit = doTest()
    @Test
    fun testMath(): Unit = doTest()
    @Test
    fun testMembers(): Unit = doTest()
    @Test
    fun testNestedLoopLabel(): Unit = doTest()
    @Test
    fun testNestedThis(): Unit = doTest()
    @Test
    fun testNothingType(): Unit = doTest()
    @Test
    fun testNullableBooleanWrapper(): Unit = doTest()
    @Test
    fun testPlatformType() {
        // KTIJ-22430
        fixture.addClass("""
            public class SomeJavaUtil {
                public static Boolean b() {
                    return false;
                }
            }""".trimIndent()
        )
        doTest()
    }
    @Test
    fun testPrimitiveAndNullK2(): Unit = doTest()
    @Test
    fun testPrimitiveBound(): Unit = doTest()
    @Test
    fun testProperty(): Unit = doTest()
    @Test
    fun testQualifierK2(): Unit = doTest()
    @Test
    fun testRangeAnnotation(): Unit = doTest()
    @Test
    fun testReifiedGenericK2(): Unit = doTest()
    @Test
    fun testReifiedGenericContractK2(): Unit = doTest()
    @Test
    fun testReturnContractK2(): Unit = doTest()
    @Test
    fun testSingleton(): Unit = doTest()
    @Test
    fun testSmartCastConflictK2(): Unit = doTest()
    @Test
    fun testSmartCastExtensionCondition(): Unit = doTest()
    @Test
    fun testSmartCastWhenK2(): Unit = doTest()
    @Test
    fun testStaticAnalysisVsHumanBrain(): Unit = doTest()
    @Test
    fun testStringComparison(): Unit = doTest()
    @Test
    fun testStringTemplate(): Unit = doTest()
    @Test
    fun testStrings(): Unit = doTest()
    @Test
    fun testSuppressionsK2(): Unit = doTest()
    @Test
    fun testTopLevelDeclaration(): Unit = doTest()
    @Test
    fun testTryCatch(): Unit = doTest()
    @Test
    fun testTryCatchReturnValue(): Unit = doTest()
    @Test
    fun testTryCatchInsideFinally(): Unit = doTest()
    @Test
    fun testTryFinally(): Unit = doTest()
    @Test
    fun testTypeCastK2(): Unit = doTest()
    @Test
    fun testTypeTestK2(): Unit = doTest()
    @Test
    fun testUInt(): Unit = doTest()
    @Test
    fun testUsefulNullK2(): Unit = doTest()
    @Test
    fun testWhenToDo(): Unit = doTest()
    @Test
    fun testWhenK2(): Unit = doTest()
    @Test
    fun testWhenInLambdaK2(): Unit = doTest()
    @Test
    fun testWhenIsObject(): Unit = doTest()
    @Test
    fun testWhenGuarded(): Unit = doTest()
    @Test
    fun testWhenGuardedElse(): Unit = doTest()
    @Test
    fun testWhenImpliesSmartCast(): Unit = doTest()
    @Test
    fun testWhileLoop(): Unit = doTest()

    private fun doTest(warnOnConstantRefs: Boolean = true) {
        val fileName = "${fixture.getTestName(false)}.kt"
        (fixture as CodeInsightTestFixtureImpl).setVirtualFileFilter { vFile ->
            if (vFile == fixture.file.virtualFile) return@setVirtualFileFilter false
            // LightClassUtil.toLightMethods triggers loading of some annotation classes from Kotlin standard library, including
            // kotlin.SinceKotlin, or kotlin.annotation.Target.
            // It goes through it.navigationElement inside org.jetbrains.kotlin.asJava.LightClassUtil.getPsiMethodWrappers
            // then hundreds of frames and eventually ends up in PsiRawFirBuilder.Visitor.toFirConstructor where getConstructorKeyword
            // is called, which in turn causes tree loading.
            // See KT-66400 for details.
            val fromLightClassUtil = StackWalker.getInstance().walk { stream -> stream.anyMatch { ste ->
                ste.className == "org.jetbrains.kotlin.asJava.LightClassUtilsKt" &&
                ste.methodName == "toLightMethods"
            } }
            !fromLightClassUtil
        }
        fixture.configureByFile(fileName)
        withCustomCompilerOptions(runReadAction { fixture.file.text }, fixture.project, fixture.module) {
            fixture.enableInspections(KotlinConstantConditionsInspection().also { it.warnOnConstantRefs = warnOnConstantRefs })
            fixture.testHighlighting(true, false, true, fileName)
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())
    }
}
