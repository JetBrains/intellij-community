// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.testFramework.junit5.codeInsight.indexing

import com.intellij.testFramework.TestIndexingModeSupporter.IndexingMode
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly

/**
 * Gives the indexing mode of the current run of an [IndexingModeTemplate] class, or [IndexingMode.SMART] outside such a run.
 * A test reads the mode from it when its logic depends on the mode, as a JUnit 3 test reads `getIndexingMode()`.
 * Declare the result as an instance field.
 */
@TestOnly
fun indexingModeFixture(): TestFixture<IndexingMode> = testFixture("indexingModeFixture") { context ->
  initialized(IndexingModeTemplateProvider.getIndexingMode(context.extensionContext)) {}
}
