// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class AdditionalLibraryRootsProviderRegistrationTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val tempDirFixture = tempPathFixture()

  private val myProject: Project get() = projectFixture.get()

  @Test
  fun `test register and unregister provider`(): Unit = timeoutRunBlocking {
    val tempDir = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(tempDirFixture.get())!!
    val file = VfsTestUtil.createFile(tempDir, "a.txt")
    val index = ProjectFileIndex.getInstance(myProject)
    assertFalse(readAction { index.isInLibrarySource(file) })
    val disposable = Disposer.newDisposable()
    try {
      withContext(Dispatchers.EDT) {
        registerProvider(file, disposable)
      }
      assertTrue(readAction { index.isInLibrarySource(file) })
    }
    finally {
      withContext(Dispatchers.EDT) {
        Disposer.dispose(disposable)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      }
    }
    assertFalse(readAction { index.isInLibrarySource(file) })
  }

  private fun registerProvider(sourceRoot: VirtualFile, disposable: Disposable) {
    AdditionalLibraryRootsProvider.EP_NAME.point.registerExtension(object : AdditionalLibraryRootsProvider() {
      override fun getAdditionalProjectLibraries(project: Project): Collection<SyntheticLibrary> {
        return listOf(SyntheticLibrary.newImmutableLibrary(listOf(sourceRoot)))
      }
    }, disposable)
    UIUtil.dispatchAllInvocationEvents()
  }
}
