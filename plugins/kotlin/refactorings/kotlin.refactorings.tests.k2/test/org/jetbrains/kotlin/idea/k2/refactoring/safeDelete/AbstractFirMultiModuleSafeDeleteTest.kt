// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.safeDelete

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.isFile
import org.jetbrains.kotlin.idea.refactoring.safeDelete.SafeDeleteAction
import org.jetbrains.kotlin.idea.refactoring.safeDelete.doMultiModuleSafeDeleteTest
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleFixture
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleProjectFixture

/**
 * Runs the safe delete test data in several modules with the interactive safe delete. See [doFirMultiModuleSafeDeleteTest].
 * The tests of a class share one project.
 */
abstract class AbstractFirMultiModuleSafeDeleteTest {
    private val fixture by kotlinMultiModuleFixture(projectFixture)

    /**
     * Runs the test for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doFirMultiModuleSafeDeleteTest(fixture, it, SafeDeleteAction()) }, javaClass, testDataFilePath)
    }

    companion object {
        private val projectFixture = kotlinMultiModuleProjectFixture()
    }
}

/**
 * Runs [doMultiModuleSafeDeleteTest] with the K2 expected files and the conflicts file `conflicts.k2.txt`.
 * An expected file `<name>.k2.kt` replaces the expected file `<name>.kt`.
 */
internal fun doFirMultiModuleSafeDeleteTest(fixture: KotlinMultiModuleFixture, path: String, action: SafeDeleteAction) {
    doMultiModuleSafeDeleteTest(fixture, path, ::isK2SafeDeleteExpectedFile, "conflicts.k2.txt", action)
}

private fun isK2SafeDeleteExpectedFile(file: VirtualFile): Boolean {
    if (file.isFile && file.extension == "kt") {
        if (file.name.endsWith(".k2.kt")) return true
        val k2CounterPart = file.parent.findChild("${file.nameWithoutExtension}.k2.kt")
        if (k2CounterPart?.isFile == true) return false
    }
    return !KotlinTestUtils.isMultiExtensionName(file.name)
}
