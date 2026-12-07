// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.ide.highlighter.ProjectFileType
import com.intellij.openapi.project.Project
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly

/**
 * Creates an opened project with an `.ipr` file in a temporary directory, as the heavy JUnit 3 tests did.
 * Its project file and its workspace file exist after a save.
 * A directory-based project writes no `.idea/misc.xml` when it has no state to save, and then its project file is `null`.
 */
@TestOnly
internal fun fileBasedProjectFixture(): TestFixture<Project> {
  val directoryFixture = tempPathFixture()
  val projectFilePathFixture = testFixture("projectFilePathFixture") {
    initialized(directoryFixture.init().resolve("project" + ProjectFileType.DOT_DEFAULT_EXTENSION)) {}
  }
  return projectFixture(projectFilePathFixture, openAfterCreation = true)
}
