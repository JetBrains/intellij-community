// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.move

import com.google.gson.JsonObject
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.kotlin.idea.base.util.getString
import org.jetbrains.kotlin.idea.refactoring.move.doMultiModuleMoveTest
import org.jetbrains.kotlin.idea.refactoring.runRefactoringTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleProjectFixture

/**
 * Runs the move test data in several modules with the K2 move action of the `type` value of the configuration.
 * See [doMultiModuleMoveTest]. The tests of a class share one project.
 */
abstract class AbstractK2MultiModuleMoveTest {
    private val fixture by kotlinMultiModuleFixture(projectFixture)

    /**
     * Runs the test for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doMultiModuleMoveTest(fixture, it, ::runRefactoring) }, javaClass, testDataFilePath)
    }

    private fun runRefactoring(path: String, config: JsonObject, rootDir: VirtualFile, project: Project) {
        val action = when (config.getString("type")) {
            "MOVE_PACKAGES" -> K2MovePackageRefactoringAction
            "MOVE_DIRECTORY_WITH_CLASSES" -> K2MoveDirectoryRefactoringAction
            "MOVE_FILES", "MOVE_FILES_WITH_DECLARATIONS" -> K2MoveFileOrDirectoriesRefactoringAction
            "MOVE_KOTLIN_TOP_LEVEL_DECLARATIONS" -> K2MoveTopLevelRefactoringAction
            else -> throw IllegalArgumentException("Unsupported move refactoring type")
        }
        runRefactoringTest(path, config, rootDir, project, action)
    }

    companion object {
        // Workaround for KTIJ-37556
        private val projectFixture = kotlinMultiModuleProjectFixture(registryKeys = mapOf("intellij.platform.shared.source.support" to "false"))
    }
}
