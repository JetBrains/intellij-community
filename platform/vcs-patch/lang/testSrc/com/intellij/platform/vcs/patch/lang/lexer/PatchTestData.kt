// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.lexer

import com.intellij.testFramework.PlatformTestUtil
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension

/** The directory of the patch test data, relative to the community root. */
internal const val PATCH_TEST_DATA: String = "platform/vcs-patch/lang/testData/psi"

/** Returns the `.patch` files of [PATCH_TEST_DATA], sorted by name. */
internal fun patchTestDataFiles(): List<Path> =
  Path(PlatformTestUtil.getCommunityPath(), PATCH_TEST_DATA).listDirectoryEntries("*.patch").sortedBy { it.fileName.toString() }

/**
 * Fails when a `.patch` file of [PATCH_TEST_DATA] has no test method in [testClass].
 * The test method of `<name>.patch` is `test<Name>`, because the fixtures get the file name from the method name.
 * A test method without a data file fails by itself, so this check does not look for it.
 */
internal fun assertEachPatchFileHasTest(testClass: Class<*>) {
  val testNames = testClass.declaredMethods
    .filter { it.isAnnotationPresent(Test::class.java) && it.name.startsWith("test") }
    .mapTo(HashSet()) { it.name.removePrefix("test").replaceFirstChar(Char::lowercaseChar) }
  val untested = patchTestDataFiles().map { it.nameWithoutExtension }.filter { it !in testNames }
  assertTrue(untested.isEmpty()) {
    "${testClass.simpleName} has no test method for these files of $PATCH_TEST_DATA: " +
    untested.joinToString { "$it.patch (add test${it.replaceFirstChar(Char::uppercaseChar)})" }
  }
}
