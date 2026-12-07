// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.safeDelete

import com.intellij.psi.PsiElement
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanOption
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.testFramework.SafeDeleteTestSupport
import com.intellij.testFramework.SafeDeleteTestSupport.withAll
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.k2.refactoring.safeDelete.K2SafeDeleteTestKind.CLASS
import org.jetbrains.kotlin.idea.k2.refactoring.safeDelete.K2SafeDeleteTestKind.CLASS_WITH_JAVA
import org.jetbrains.kotlin.idea.k2.refactoring.safeDelete.K2SafeDeleteTestKind.FUNCTION
import org.jetbrains.kotlin.idea.k2.refactoring.safeDelete.K2SafeDeleteTestKind.FUNCTION_WITH_JAVA
import org.jetbrains.kotlin.idea.k2.refactoring.safeDelete.K2SafeDeleteTestKind.JAVA_CLASS
import org.jetbrains.kotlin.idea.k2.refactoring.safeDelete.K2SafeDeleteTestKind.JAVA_METHOD
import org.jetbrains.kotlin.idea.k2.refactoring.safeDelete.K2SafeDeleteTestKind.JAVA_PARAMETER
import org.jetbrains.kotlin.idea.k2.refactoring.safeDelete.K2SafeDeleteTestKind.JAVA_PROPERTY
import org.jetbrains.kotlin.idea.k2.refactoring.safeDelete.K2SafeDeleteTestKind.JAVA_TYPE_PARAMETER
import org.jetbrains.kotlin.idea.k2.refactoring.safeDelete.K2SafeDeleteTestKind.OBJECT
import org.jetbrains.kotlin.idea.k2.refactoring.safeDelete.K2SafeDeleteTestKind.PROPERTY
import org.jetbrains.kotlin.idea.k2.refactoring.safeDelete.K2SafeDeleteTestKind.PROPERTY_WITH_JAVA
import org.jetbrains.kotlin.idea.k2.refactoring.safeDelete.K2SafeDeleteTestKind.TYPE_ALIAS
import org.jetbrains.kotlin.idea.k2.refactoring.safeDelete.K2SafeDeleteTestKind.TYPE_PARAMETER
import org.jetbrains.kotlin.idea.k2.refactoring.safeDelete.K2SafeDeleteTestKind.TYPE_PARAMETER_WITH_JAVA
import org.jetbrains.kotlin.idea.k2.refactoring.safeDelete.K2SafeDeleteTestKind.VALUE_PARAMETER
import org.jetbrains.kotlin.idea.k2.refactoring.safeDelete.K2SafeDeleteTestKind.VALUE_PARAMETER_WITH_JAVA
import org.jetbrains.kotlin.idea.refactoring.safeDelete.SafeDeleteFlow
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals

/**
 * Runs the data of [AbstractK2SafeDeleteTest] through [SafeDeleteTestSupport.headlessSafeDelete], as the MCP tool runs it, with the same
 * directives: non-code usages never change the code, so the interactive expectations hold.
 */
abstract class AbstractK2HeadlessSafeDeleteTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs [test] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it with a `doXTest` method.
     */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        KotlinTestUtils.runTest({ test(it) }, javaClass, testDataFilePath)
    }

    protected fun doClassTest(path: String) = doK2SafeDeleteTest(fixture, path, CLASS, HeadlessFlow)
    protected fun doClassTestWithJava(path: String) = doK2SafeDeleteTest(fixture, path, CLASS_WITH_JAVA, HeadlessFlow)
    protected fun doJavaClassTest(path: String) = doK2SafeDeleteTest(fixture, path, JAVA_CLASS, HeadlessFlow)
    protected fun doJavaTypeParameterTest(path: String) = doK2SafeDeleteTest(fixture, path, JAVA_TYPE_PARAMETER, HeadlessFlow)
    protected fun doObjectTest(path: String) = doK2SafeDeleteTest(fixture, path, OBJECT, HeadlessFlow)
    protected fun doFunctionTest(path: String) = doK2SafeDeleteTest(fixture, path, FUNCTION, HeadlessFlow)
    protected fun doFunctionTestWithJava(path: String) = doK2SafeDeleteTest(fixture, path, FUNCTION_WITH_JAVA, HeadlessFlow)
    protected fun doJavaMethodTest(path: String) = doK2SafeDeleteTest(fixture, path, JAVA_METHOD, HeadlessFlow)
    protected fun doJavaParameterTest(path: String) = doK2SafeDeleteTest(fixture, path, JAVA_PARAMETER, HeadlessFlow)
    protected fun doPropertyTest(path: String) = doK2SafeDeleteTest(fixture, path, PROPERTY, HeadlessFlow)
    protected fun doPropertyTestWithJava(path: String) = doK2SafeDeleteTest(fixture, path, PROPERTY_WITH_JAVA, HeadlessFlow)
    protected fun doJavaPropertyTest(path: String) = doK2SafeDeleteTest(fixture, path, JAVA_PROPERTY, HeadlessFlow)
    protected fun doTypeAliasTest(path: String) = doK2SafeDeleteTest(fixture, path, TYPE_ALIAS, HeadlessFlow)
    protected fun doTypeParameterTest(path: String) = doK2SafeDeleteTest(fixture, path, TYPE_PARAMETER, HeadlessFlow)
    protected fun doTypeParameterTestWithJava(path: String) = doK2SafeDeleteTest(fixture, path, TYPE_PARAMETER_WITH_JAVA, HeadlessFlow)
    protected fun doValueParameterTest(path: String) = doK2SafeDeleteTest(fixture, path, VALUE_PARAMETER, HeadlessFlow)
    protected fun doValueParameterTestWithJava(path: String) = doK2SafeDeleteTest(fixture, path, VALUE_PARAMETER_WITH_JAVA, HeadlessFlow)

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

private object HeadlessFlow : SafeDeleteFlow {
    override fun performSafeDelete(
        fixture: JavaCodeInsightTestFixture,
        elements: List<PsiElement>,
        answers: Map<ModPlanOption<*>, Any>,
        ignoreConflicts: Boolean,
        nonCodeUsagesRecorder: SafeDeleteTestSupport.NonCodeUsageRecorder,
    ) {
        runInEdtAndWait {
            SafeDeleteTestSupport.headlessSafeDelete(
                fixture.project, elements, ModPlanOptionValues.EMPTY.withAll(answers), ignoreConflicts, nonCodeUsagesRecorder
            )
        }
    }

    override fun performRefusedSafeDelete(
        fixture: JavaCodeInsightTestFixture,
        elements: List<PsiElement>,
        answers: Map<ModPlanOption<*>, Any>,
        expectedReason: String,
    ) {
        val plan = SafeDeleteTestSupport.headlessSafeDelete(fixture.project, elements, ModPlanOptionValues.EMPTY.withAll(answers))
        assertEquals(expectedReason, (plan as? ModPlan.RefusedPlan)?.reason?.name)
    }
}
