// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.wsl

import com.intellij.execution.wsl.ui.createFileChooserDescriptor
import com.intellij.execution.wsl.ui.findNearestExistingWindowsPath
import com.intellij.execution.wsl.ui.getBestWindowsPathFromLinuxPath
import com.intellij.platform.eel.impl.local.listWindowsLocalDriveRoots
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.fail

// This test doesn't use ijent, and 9p doesn't support symlinks. `etc` is not a symlink
private const val DIR_TO_CHECK = "etc"

/**
 * Test various logic for [com.intellij.execution.wsl.ui.WslPathBrowser]
 */
@TestApplication
@ExtendWith(ProgressJobExtension::class)
class WslPathBrowserTest {
  companion object {
    private val wslFixture = wslFixture()
  }

  private val wsl: WSLDistribution get() = wslFixture.get().wsl

  @Test
  fun correctPath() {
    assertEquals("${WSLUtil.getUncPrefix()}${wsl.msId}\\$DIR_TO_CHECK", getBestWindowsPathFromLinuxPath(wsl, "/$DIR_TO_CHECK")!!.presentableUrl)
  }

  @Test
  fun bestPath() {
    assertEquals("${WSLUtil.getUncPrefix()}${wsl.msId}\\$DIR_TO_CHECK", getBestWindowsPathFromLinuxPath(wsl, "/$DIR_TO_CHECK/foo/bur/buz")!!.presentableUrl)
  }

  @Test
  fun wrongPath() {
    assertEquals("${WSLUtil.getUncPrefix()}${wsl.msId}\\", getBestWindowsPathFromLinuxPath(wsl, "/something_that_simply_doesnt_exist")!!.presentableUrl)
  }

  @Test
  fun unparsablePath() {
    assertNull(getBestWindowsPathFromLinuxPath(wsl, "c:\\windows"))
  }

  @Test
  fun nearestCorrectPath(): Unit = runBlocking {
    assertEquals("${WSLUtil.getUncPrefix()}${wsl.msId}\\$DIR_TO_CHECK", findNearestExistingWindowsPath(wsl, "/$DIR_TO_CHECK").toString())
  }

  @Test
  fun nearestBestPath(): Unit = runBlocking {
    assertEquals("${WSLUtil.getUncPrefix()}${wsl.msId}\\$DIR_TO_CHECK", findNearestExistingWindowsPath(wsl, "/$DIR_TO_CHECK/foo/bur/buz").toString())
  }

  @Test
  fun nearestWrongPath(): Unit = runBlocking {
    assertEquals("${WSLUtil.getUncPrefix()}${wsl.msId}\\", findNearestExistingWindowsPath(wsl, "/something_that_simply_doesnt_exist").toString())
  }

  @Test
  fun nearestUnparsablePath(): Unit = runBlocking {
    assertNull(findNearestExistingWindowsPath(wsl, "c:\\windows"))
  }

  @Test
  fun fileDescriptorWithWindows() {
    val rootDrives = listWindowsLocalDriveRoots()
    wsl.executeOnWsl(20_000, "ls").exitCode // To reanimate wsl in case of failure
    val roots = createFileChooserDescriptor(wsl, true).roots.map { it.toNioPath() }
    assertEquals(rootDrives.count() + 1, roots.size, "Wrong number of roots: ${roots}, while root drives are: ${rootDrives}")
    for (root in roots) {
      if (root != wsl.getUNCRootPath() && root !in rootDrives) {
        fail("Unexpected root $root")
      }
    }
  }

  @Test
  fun fileDescriptorNoWindows() {
    val roots = createFileChooserDescriptor(wsl, false).roots.map { it.toNioPath() }
    assertEquals(roots.toList(), listOf(wsl.getUNCRootPath()))
  }
}
