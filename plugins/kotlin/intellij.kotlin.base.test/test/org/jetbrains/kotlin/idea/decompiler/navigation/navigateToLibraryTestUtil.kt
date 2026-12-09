// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.decompiler.navigation

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readActionBlocking
import com.intellij.openapi.module.Module
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.MockLibraryFacility
import org.jetbrains.kotlin.idea.test.navigation.NavigationChecker
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * The expected file extension of a test that navigates to the decompiled library.
 */
const val DECOMPILED_EXPECTED_FILE_EXTENSION: String = ".decompiled.expected"

/**
 * The expected file extension of a test that navigates to the library sources.
 */
const val SOURCE_EXPECTED_FILE_EXTENSION: String = ".source.expected"

/**
 * Returns the library of the tests that navigate from Kotlin code: the test data directory `decompiler/navigation/library`.
 * With [attachSources], the library has its sources.
 */
@TestOnly
fun navigateToLibraryFacility(attachSources: Boolean): MockLibraryFacility = MockLibraryFacility(
    source = IDEA_TEST_DATA_DIR.resolve("decompiler/navigation/library"),
    attachSources = attachSources,
)

/**
 * Returns the library of the tests that navigate from Java code: the test data directory [testDataPath],
 * compiled with context parameters. With [attachSources], the library has its sources.
 */
@TestOnly
fun navigateJavaToLibraryFacility(testDataPath: String, attachSources: Boolean): MockLibraryFacility = MockLibraryFacility(
    source = IDEA_TEST_DATA_DIR.resolve(testDataPath),
    attachSources = attachSources,
    options = listOf("-Xcontext-parameters"),
)

/**
 * Compiles [libraries] and adds them to [module], in this order. The library changes run on the EDT.
 */
@TestOnly
fun setUpMockLibraries(module: Module, vararg libraries: MockLibraryFacility) {
    timeoutRunBlocking(timeout = 2.minutes) {
        withContext(Dispatchers.EDT) {
            libraries.forEach { it.setUp(module) }
        }
    }
}

/**
 * Removes [libraries] from [module], in this order. The library changes run on the EDT.
 */
@TestOnly
fun tearDownMockLibraries(module: Module, vararg libraries: MockLibraryFacility) {
    timeoutRunBlocking(timeout = 2.minutes) {
        withContext(Dispatchers.EDT) {
            libraries.forEach { it.tearDown(module) }
        }
    }
}

/**
 * Opens the test file [path] in [fixture], and compares the library code at the targets of its references with the expected file.
 * The expected file is [path] with [expectedFileExt] in place of the `.kt` or `.java` extension, see [NavigationChecker].
 */
@TestOnly
fun doNavigateToLibraryTest(fixture: CodeInsightTestFixture, path: String, expectedFileExt: String) {
    val testDataDirectory = File(fixture.testDataPath).absoluteFile.normalize()
    fixture.configureByFile(File(path).absoluteFile.normalize().relativeTo(testDataDirectory).path)
    val pathOfExpect = path.replace(Regex("\\.kt|\\.java"), expectedFileExt)
    timeoutRunBlocking(timeout = 2.minutes) {
        readActionBlocking { NavigationChecker.checkAnnotatedCode(fixture.file, File(pathOfExpect)) }
    }
}
