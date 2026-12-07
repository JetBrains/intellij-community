// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.safeDelete

import com.intellij.openapi.util.registry.Registry
import com.intellij.refactoring.modplan.safeDelete.impl.ModPlanSafeDeleteFlow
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
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.BeforeEach

/**
 * The data of [AbstractK2SafeDeleteTest], run with the interactive flow on the ModPlan engine. A test that fails here is a difference of the
 * ModPlan flow from the legacy one.
 */
abstract class AbstractK2SafeDeleteOnModPlanTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @BeforeEach
    fun enableModPlanSafeDeleteFlow() {
        Registry.get("refactoring.safeDelete.modPlan").setValue(true, fixture.testRootDisposable)
        ModPlanSafeDeleteFlow.failOnLegacyInTests(fixture.testRootDisposable)
    }

    /**
     * Runs [test] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it with a `doXTest` method.
     */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        KotlinTestUtils.runTest({ test(it) }, javaClass, testDataFilePath)
    }

    protected fun doClassTest(path: String) = doK2SafeDeleteTest(fixture, path, CLASS)
    protected fun doClassTestWithJava(path: String) = doK2SafeDeleteTest(fixture, path, CLASS_WITH_JAVA)
    protected fun doJavaClassTest(path: String) = doK2SafeDeleteTest(fixture, path, JAVA_CLASS)
    protected fun doJavaTypeParameterTest(path: String) = doK2SafeDeleteTest(fixture, path, JAVA_TYPE_PARAMETER)
    protected fun doObjectTest(path: String) = doK2SafeDeleteTest(fixture, path, OBJECT)
    protected fun doFunctionTest(path: String) = doK2SafeDeleteTest(fixture, path, FUNCTION)
    protected fun doFunctionTestWithJava(path: String) = doK2SafeDeleteTest(fixture, path, FUNCTION_WITH_JAVA)
    protected fun doJavaMethodTest(path: String) = doK2SafeDeleteTest(fixture, path, JAVA_METHOD)
    protected fun doJavaParameterTest(path: String) = doK2SafeDeleteTest(fixture, path, JAVA_PARAMETER)
    protected fun doPropertyTest(path: String) = doK2SafeDeleteTest(fixture, path, PROPERTY)
    protected fun doPropertyTestWithJava(path: String) = doK2SafeDeleteTest(fixture, path, PROPERTY_WITH_JAVA)
    protected fun doJavaPropertyTest(path: String) = doK2SafeDeleteTest(fixture, path, JAVA_PROPERTY)
    protected fun doTypeAliasTest(path: String) = doK2SafeDeleteTest(fixture, path, TYPE_ALIAS)
    protected fun doTypeParameterTest(path: String) = doK2SafeDeleteTest(fixture, path, TYPE_PARAMETER)
    protected fun doTypeParameterTestWithJava(path: String) = doK2SafeDeleteTest(fixture, path, TYPE_PARAMETER_WITH_JAVA)
    protected fun doValueParameterTest(path: String) = doK2SafeDeleteTest(fixture, path, VALUE_PARAMETER)
    protected fun doValueParameterTestWithJava(path: String) = doK2SafeDeleteTest(fixture, path, VALUE_PARAMETER_WITH_JAVA)

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
