// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea

import com.intellij.ide.hierarchy.HierarchyTreeStructure
import com.intellij.openapi.application.readActionBlocking
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.PsiElement
import com.intellij.psi.impl.java.stubs.index.JavaFullClassNameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.refactoring.util.CommonRefactoringUtil.RefactoringErrorHintException
import com.intellij.testFramework.codeInsight.hierarchy.HierarchyViewTestFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndGet
import junit.framework.ComparisonFailure
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.psi.kotlinFqName
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.fail
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs a hierarchy view test on [fixture]: a type hierarchy, a call hierarchy, or a method hierarchy.
 *
 * The test data directory of a test holds the `.kt` and `.java` files of the test and the expected tree structure.
 * The expected structure is in `<test name>_k2_verification.xml`, or in `<test name>_verification.xml` when the first file does not exist.
 * The test name has no `test` prefix.
 * When the tree structure reports a [RefactoringErrorHintException], the message must be equal to `messages.txt`.
 *
 * Call a member from a background thread.
 */
@TestOnly
class KotlinHierarchyViewTester(private val fixture: CodeInsightTestFixture) {
    /**
     * Configures the `.kt` and `.java` files of the test data directory [testDataDirectory] in the order of their names.
     * Then it checks the structure of [treeStructure] with the expected structure of the test [testName].
     */
    fun doHierarchyTest(testDataDirectory: File, testName: String, treeStructure: () -> HierarchyTreeStructure) {
        doHierarchyTest(testDataDirectory, testName, treeStructure, *filesToConfigure(testDataDirectory))
    }

    /**
     * Configures [fileNames] of the test data directory [testDataDirectory].
     * Then it checks the structure of [treeStructure] with the expected structure of the test [testName].
     * The tester gets the structure on the EDT, because [treeStructure] can read the data context of the editor.
     * It checks the structure in a read action of a coroutine.
     */
    fun doHierarchyTest(testDataDirectory: File, testName: String, treeStructure: () -> HierarchyTreeStructure, vararg fileNames: String) {
        try {
            fixture.testDataPath = testDataDirectory.path
            fixture.configureByFiles(*fileNames)
            val expectedStructure = verificationFile(testDataDirectory, testName).readText()
            val structure = runInEdtAndGet { treeStructure() }
            timeoutRunBlocking(5.minutes) {
                readActionBlocking {
                    HierarchyViewTestFixture.doHierarchyTest(structure, expectedStructure)
                }
            }
        } catch (e: RefactoringErrorHintException) {
            val file = File(testDataDirectory, "messages.txt")
            if (file.exists()) {
                val expectedMessage = FileUtil.loadFile(file, true)
                assertEquals(expectedMessage, e.localizedMessage)
            } else {
                fail<Unit>("Unexpected error: " + e.localizedMessage)
            }
        } catch (failure: ComparisonFailure) {
            KotlinTestUtils.assertEqualsToFile(verificationFile(testDataDirectory, testName), failure.actual)
        }
    }

    /**
     * Returns the names of the `.kt` and `.java` files of [testDataDirectory] in the order of their names.
     */
    fun filesToConfigure(testDataDirectory: File): Array<String> {
        val files = ArrayList<String>(2)
        FileUtil.processFilesRecursively(testDataDirectory) { file ->
            val fileName = file.name
            if (fileName.endsWith(".kt") || fileName.endsWith(".java")) {
                files.add(fileName)
            }
            true
        }
        files.sort()
        return files.toTypedArray()
    }

    private fun verificationFile(testDataDirectory: File, testName: String): File {
        val k2File = File(testDataDirectory, testName + "_k2_verification.xml")
        return if (k2File.exists()) k2File else File(testDataDirectory, testName + "_verification.xml")
    }

    companion object {
        /**
         * Finds the Java or Kotlin class with the qualified name [targetClass] in all scopes of [project]. Call it in a read action.
         */
        @JvmStatic
        fun findTargetLibraryClass(project: Project, targetClass: String): PsiElement {
            return JavaFullClassNameIndex.getInstance().getClasses(targetClass, project, GlobalSearchScope.allScope(project))
                .find { it.qualifiedName == targetClass }
                ?: KotlinFullClassNameIndex.Helper.get(targetClass, project, GlobalSearchScope.allScope(project)).find { it.kotlinFqName?.asString() == targetClass }
                ?: error("Could not find java class: $targetClass")
        }
    }
}
