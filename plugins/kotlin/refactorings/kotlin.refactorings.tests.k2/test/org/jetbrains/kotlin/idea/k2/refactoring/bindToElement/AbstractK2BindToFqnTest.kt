// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.bindToElement

import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndGet
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.references.KtSimpleNameReference
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtElement
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File

abstract class AbstractK2BindToFqnTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs [doK2BindToTest] with [bindToFqn] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path -> doK2BindToTest(fixture, path) { bindToFqn(fixture, path, it) } }, javaClass, testDataFilePath)
    }

    companion object {
        private val DESCRIPTOR = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

/**
 * Binds the main reference of [refElement] to the FQ name that the `BIND_TO` directive gives,
 * and compares the file with the `.after` file of [path].
 * Without the directive, the test does nothing.
 * The `BIND_RESULT` directive gives the expected text of the element that the binding returns.
 * Only the write command runs on the EDT.
 */
private fun bindToFqn(fixture: JavaCodeInsightTestFixture, path: String, refElement: KtElement) {
    val nameToBind = InTextDirectivesUtils.findStringWithPrefixes(runReadAction { fixture.file.text }, BIND_TO) ?: return

    val mainReference = runReadAction { refElement.mainReference } ?: error("Ref element doesn't have a main reference")
    val result = runInEdtAndGet {
        fixture.project.executeWriteCommand("bindToElement", groupId = null) {
            if (mainReference !is KtSimpleNameReference) error("Main reference should be simple name reference")
            mainReference.bindToFqName(FqName(nameToBind))
        }
    }

    fixture.checkResultByFile("${File(path).name}.after")
    val expectedResultElement = InTextDirectivesUtils.findStringWithPrefixes(runReadAction { fixture.file.text }, BIND_RESULT)
    if (expectedResultElement != null) {
        assertEquals(expectedResultElement, runReadAction { result.text }, "Unexpected return value from bindToFqName")
    }
}
