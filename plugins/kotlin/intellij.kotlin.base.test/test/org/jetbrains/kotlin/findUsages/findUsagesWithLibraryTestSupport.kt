// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("FindUsagesWithLibraryTestSupport")

package org.jetbrains.kotlin.findUsages

import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.MockLibraryFacility
import java.io.File

/**
 * Creates the mock library of the find usages tests with a library for [testClass].
 *
 * With [isWithSourcesTestData], the library is the `_library` directory of the test data directory of [testClass].
 * A test data directory that ends with `javaLibrary` or `kotlinLibrary`, and a test without [isWithSourcesTestData],
 * get the `findUsages/libraryUsages/_library` directory.
 */
@TestOnly
fun findUsagesMockLibraryFacility(testClass: Class<*>, isWithSourcesTestData: Boolean = true): MockLibraryFacility {
    val root: String? = if (isWithSourcesTestData) KotlinTestUtils.getTestsRoot(testClass) else null

    return when {
        root == null -> MockLibraryFacility(source = IDEA_TEST_DATA_DIR.resolve("findUsages/libraryUsages/_library"))
        root.matches(".*(java|kotlin)Library".toRegex()) -> MockLibraryFacility(source = IDEA_TEST_DATA_DIR.resolve("findUsages/libraryUsages/_library"))
        else -> MockLibraryFacility(source = File("$root/_library"))
    }
}
