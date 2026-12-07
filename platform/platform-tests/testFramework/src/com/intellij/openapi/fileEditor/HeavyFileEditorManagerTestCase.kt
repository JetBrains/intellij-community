// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.overrideFileEditorManagerImplementation
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.builders.ModuleFixtureBuilder
import com.intellij.testFramework.fixtures.CodeInsightFixtureTestCase

/**
 * The fixture of the editor manager gives the real [FileEditorManagerImpl], as this base did.
 */
@Deprecated("Use codeInsightFixture(codeInsightProjectFixture()) with projectFixture.fileEditorManagerFixture() in a JUnit 5 test")
abstract class HeavyFileEditorManagerTestCase : CodeInsightFixtureTestCase<ModuleFixtureBuilder<*>?>() {
  protected fun getFile(path: String): VirtualFile? {
    return StandardFileSystems.local()
      .refreshAndFindFileByPath("${PlatformTestUtil.getPlatformTestDataPath()}fileEditorManager$path")
  }

  override fun tuneFixture(moduleBuilder: ModuleFixtureBuilder<*>?) {
    overrideFileEditorManagerImplementation(FileEditorManagerImpl::class.java, testRootDisposable)
  }

  override fun getBasePath(): String {
    return "/platform/platform-tests/testData/fileEditorManager"
  }
}