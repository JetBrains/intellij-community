// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.ide.highlighter.ProjectFileType
import com.intellij.openapi.project.Project
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture

/**
 * Creates an opened file-based project, as `ProjectRule` did: the project file is `test.ipr` in a temporary directory.
 * The post start-up activities do not run.
 */
internal fun iprProjectFixture(): TestFixture<Project> {
  val pathFixture = testFixture("iprPathFixture") {
    initialized(tempPathFixture().init().resolve("test${ProjectFileType.DOT_DEFAULT_EXTENSION}")) {}
  }
  return projectFixture(pathFixture, createTestOpenProjectOptions(runPostStartUpActivities = false), openAfterCreation = true)
}
