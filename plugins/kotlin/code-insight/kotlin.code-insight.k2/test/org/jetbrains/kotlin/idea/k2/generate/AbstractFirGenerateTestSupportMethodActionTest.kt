// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.generate

import com.intellij.openapi.projectRoots.Sdk
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.workspaceModel.ide.legacyBridge.impl.java.JAVA_MODULE_ENTITY_TYPE_ID_NAME
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.jetbrains.jps.model.module.JpsModuleSourceRootType
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.codeInsight.generate.KotlinCodeInsightActionTester
import org.jetbrains.kotlin.idea.k2.codeinsight.generate.KotlinGenerateTestSupportActionBase
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture

/**
 * Runs the "Generate test support method" tests of [KotlinCodeInsightActionTester].
 *
 * The `// K2_ACTION_CLASS: ` directive names the [KotlinGenerateTestSupportActionBase] subclass,
 * and the `// TEST_FRAMEWORK:` directive names the test framework of the action.
 * The source root of the module is a test source root.
 */
abstract class AbstractFirGenerateTestSupportMethodActionTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = TEST_ROOT_PROJECT_DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ KotlinCodeInsightActionTester(fixture, createAction = ::createAction).doTest(it) }, javaClass, testDataFilePath)
    }

    private fun createAction(fileText: String): KotlinGenerateTestSupportActionBase {
        val actionClassName = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// K2_ACTION_CLASS: ")
        val action = Class.forName(actionClassName).getDeclaredConstructor().newInstance() as KotlinGenerateTestSupportActionBase
        action.testFrameworkToUse = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// TEST_FRAMEWORK:")
        return action
    }

    companion object {
        private val TEST_ROOT_PROJECT_DESCRIPTOR = object : LightProjectDescriptor() {
            override fun getModuleTypeId(): String = JAVA_MODULE_ENTITY_TYPE_ID_NAME
            override fun getSdk(): Sdk = IdeaTestUtil.getMockJdk18()
            override fun getSourceRootType(): JpsModuleSourceRootType<*> = JavaSourceRootType.TEST_SOURCE
        }
        private val projectFixture = kotlinProjectFixture(TEST_ROOT_PROJECT_DESCRIPTOR)
    }
}
