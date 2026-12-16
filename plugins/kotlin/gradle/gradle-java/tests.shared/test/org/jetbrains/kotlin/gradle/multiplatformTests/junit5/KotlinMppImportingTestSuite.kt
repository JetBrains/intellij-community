// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.gradle.multiplatformTests.junit5

import org.jetbrains.kotlin.gradle.multiplatformTests.computeTestDataDirectory
import org.jetbrains.kotlin.gradle.multiplatformTests.getTestFolderName
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.runner.Description
import java.util.TreeSet

/**
 * Adds the check of the test data folders to a test class with [kotlinMppImportingFixture].
 *
 * Each folder in the test data directory of the class must have a test method of the same name.
 * Inherited test methods are not supported.
 */
interface KotlinMppImportingTestSuite {
    @Test
    fun testSuiteMethodsAndTestdataFoldersConsistency() {
        fun mutableCaseInsensitiveStringSet(): MutableSet<String> =
            TreeSet(Comparator { o1: String, o2: String -> o1.compareTo(o2, ignoreCase = true) })

        val testClass = this::class.java
        // Points to <testdata-folder of this class>/<methodsAndFoldersAreInOneToOneCorrespondence>, which does not exist
        val description = Description.createTestDescription(testClass, "testSuiteMethodsAndTestdataFoldersConsistency")
        val testDataFolderForThisSuite = computeTestDataDirectory(description, strict = false).parentFile

        val actualTestDataFoldersNames = testDataFolderForThisSuite.listFiles()!!
            .mapTo(mutableCaseInsensitiveStringSet()) { it.name }

        val expectedTestFolders = testClass.declaredMethods.asSequence()
            .filter { it.name.startsWith("test") }
            .mapTo(mutableCaseInsensitiveStringSet()) { getTestFolderName(it.name, it.getAnnotation(TestMetadata::class.java)) }

        val folderNamesPresentOnDiskButNoMethod = actualTestDataFoldersNames - expectedTestFolders
        if (folderNamesPresentOnDiskButNoMethod.isNotEmpty()) {
            fail<Unit>(
                "Error! Test methods in the test suite are not consistent with test data on disk\n" +
                "The following folders don't have corresponding test method in ${testClass.simpleName},\n" +
                "but are present in ${testDataFolderForThisSuite.absolutePath}\n" +
                "    ${folderNamesPresentOnDiskButNoMethod.joinToString()}\n"
            )
        }
    }
}
