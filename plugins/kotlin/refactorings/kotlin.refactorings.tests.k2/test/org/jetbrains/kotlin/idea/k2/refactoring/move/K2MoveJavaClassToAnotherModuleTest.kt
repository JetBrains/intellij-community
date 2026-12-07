// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.move

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.vfs.VFileProperty
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.JavaDirectoryService
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.refactoring.PackageWrapper
import com.intellij.refactoring.move.moveClassesOrPackages.MoveClassesOrPackagesProcessor
import com.intellij.refactoring.move.moveClassesOrPackages.SingleSourceRootMoveDestination
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Regression test for KTIJ-37556: Move Java class from one module to another doesn't update import statements in Kotlin files.
 *
 * The project has no project SDK, as the project of a Java multi-file test. Only the processor runs on the EDT.
 */
@TestApplication
class K2MoveJavaClassToAnotherModuleTest {
    private val fixture by kotlinMultiModuleFixture(projectFixture)

    @Test
    fun testJavaClassUpdateKotlinImports() {
        val project = fixture.project
        val testDirectory = KotlinRoot.DIR.resolve("refactorings/kotlin.refactorings.tests.k2/testData/moveClassToAnotherModule")
            .resolve(fixture.heavyFixture.getTestName(true)).path
        fixture.doTest(testDirectory, fileFilter = { file -> !file.isFileHidden() }, fileNameMapper = { it.name }) { _, _ ->
            val (fooClass, targetDir) = runReadAction {
                val fooClass =
                    requireNotNull(JavaPsiFacade.getInstance(project).findClass("foo.Foo", GlobalSearchScope.projectScope(project))) {
                        "Class foo.Foo not found"
                    }

                val barModule = requireNotNull(ModuleManager.getInstance(project).findModuleByName("bar")) {
                    "Module 'bar' not found"
                }

                val barPackage = requireNotNull(JavaPsiFacade.getInstance(project).findPackage("bar")) {
                    "Package bar not found"
                }
                val barDirs = barPackage.getDirectories(GlobalSearchScope.moduleScope(barModule))
                assertEquals(1, barDirs.size, "Expected exactly one 'bar' directory in bar module")
                fooClass to barDirs[0]
            }

            runInEdtAndWait {
                MoveClassesOrPackagesProcessor(
                    project,
                    arrayOf(fooClass),
                    SingleSourceRootMoveDestination(
                        PackageWrapper.create(JavaDirectoryService.getInstance().getPackage(targetDir)),
                        targetDir
                    ),
                    true, true, null
                ).run()
            }
        }
    }

    private fun VirtualFile.isFileHidden(): Boolean = name.startsWith(".") || `is`(VFileProperty.HIDDEN)

    companion object {
        private val projectFixture = kotlinMultiModuleProjectFixture(projectSdk = null)
    }
}
