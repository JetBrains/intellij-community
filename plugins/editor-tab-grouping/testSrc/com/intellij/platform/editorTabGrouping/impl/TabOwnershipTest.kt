// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Path

/** The rules that give a tab its project: the files behind the tab, the folders of the frame, and the source of the tab. */
@TestApplication
class TabOwnershipTest {
  @TestDisposable
  private lateinit var disposable: Disposable
  private lateinit var a: TestMember
  private lateinit var b: TestMember
  private lateinit var frame: FrameRootLookup

  @BeforeEach
  fun setUp() {
    a = TestMember("A", "/a/project", disposable)
    b = TestMember("B", "/b/project", disposable)
    frame = frameOf("/a" to a, "/b" to b)
  }

  @Test
  fun `a file belongs to the deepest member that holds it`() {
    val nested = TestMember("Nested", "/a/nested/project", disposable)
    val frame = frameOf("/a" to a, "/a/nested" to nested)
    assertOwner(a, file("/a/src/File.kt"), frame = frame)
    assertOwner(nested, file("/a/nested/File.kt"), frame = frame)
    assertOwner(a, file("/a/nested2/File.kt"), frame = frame)
    assertUngrouped(file("/ab/File.kt"), frame = frame)
    assertUngrouped(file("/File.kt"), frame = frame)
    assertUngrouped(file("/a/File.kt"), frame = frameOf())
  }

  @Test
  fun `a folder with two projects names no owner`() {
    val frame = frameOf("/a" to a, "/a" to b)
    assertUngrouped(file("/a/File.kt"), frame = frame)
    assertUngrouped(file("/a/File.kt"), known(files = setOf("/a/Other.kt")), frame)
  }

  @Test
  fun `a scratch file has no owner also below a member`() {
    val frame = FrameRootLookup.of(listOf(FrameRoot(path("/a"), a), FrameRoot(path("/a/config/scratches/inner"), b)),
                                   excluded = setOf(path("/a/config/scratches")))
    assertUngrouped(file("/a/config/scratches/scratch.txt"), frame = frame)
    assertUngrouped(file("/a/config/scratches/inner/scratch.txt"), frame = frame)
    assertUngrouped(file("/a/config/scratches/scratch.txt"), known(scope = "/a"), frame)
    assertOwner(a, synthetic(), known(files = setOf("/a/File.kt", "/a/config/scratches/scratch.txt")), frame)
  }

  @Test
  fun `a generated file with the path of a member has no owner`() {
    val file = object : LightVirtualFile("File.kt") {
      override fun getPath(): String = localPath("/a/File.kt")
    }
    assertUngrouped(file)
  }

  @Test
  fun `a wrapper follows its links to a valid file`() {
    val target = file("/a/File.kt")
    assertOwner(a, wrapper(wrapper(target)))
    assertUngrouped(wrapper(synthetic()))

    val first = LightVirtualFile("first")
    first.originalFile = wrapper(first)
    assertUngrouped(first)

    var chain: VirtualFile = target
    repeat(8) { chain = wrapper(chain) }
    assertOwner(a, chain)
    assertUngrouped(wrapper(chain))

    target.isValid = false
    assertUngrouped(target)
    assertUngrouped(wrapper(target))
    assertUngrouped(file("/a/Other.kt"), TabSource.Known(files = setOf(target)))
  }

  @Test
  fun `the sides of a comparison name one member or none`() {
    assertOwner(a, synthetic(), known(files = setOf("/a/Old.kt", "/a/New.kt")))
    assertOwner(a, synthetic(), known(files = setOf("/a/File.kt", "/outside/File.kt")))
    assertUngrouped(synthetic(), known(files = setOf("/a/File.kt", "/b/File.kt")))
    assertUngrouped(synthetic(), known(files = setOf("/outside/A.kt", "/outside/B.kt")))
    assertUngrouped(synthetic(), known())
    assertOwner(a, synthetic(), TabSource.Known(files = setOf(file("/a/File.kt"), LightVirtualFile("Clipboard"))))
  }

  @Test
  fun `the paths of a combined diff name one member or none`() {
    fun paths(vararg paths: String) = TabSource.Known(paths = paths.mapTo(HashSet(), ::path))
    assertOwner(a, synthetic(), paths("/a/Deleted.kt", "/a/src/../New.kt", "/outside/File.kt"))
    assertUngrouped(synthetic(), paths("/a/1.kt", "/a/2.kt", "/a/3.kt", "/b/4.kt"))
    assertUngrouped(synthetic(), paths("/outside/File.kt"))
  }

  @Test
  fun `a side that loads keeps the tab pending`() {
    assertEquals(TabMembership.Pending, membership(file("/a/File.kt"), TabSource.Loading))
  }

  @Test
  fun `a scope names a member by its exact folder`() {
    assertOwner(a, synthetic(), known(scope = "/a"))
    assertUngrouped(synthetic(), known(scope = "/a/src"))
    assertUngrouped(synthetic(), known(scope = "/outside"))
    assertUngrouped(synthetic(), known(scope = "/outside", files = setOf("/a/File.kt")))
    assertOwner(a, synthetic(), known(scope = "/a", files = setOf("/worktrees/a/File.kt")))
    assertUngrouped(synthetic(), known(scope = "/a", files = setOf("/b/File.kt")))
  }

  @Test
  fun `a missing source leaves a member file without a group`() {
    assertUngrouped(file("/a/File.kt"), TabSource.Unavailable)
  }

  @Test
  fun `a reopened member at the same folder is another owner of the frame`() {
    val reopened = TestMember("A", "/a/project", disposable)
    assertNotEquals(frameOf("/a" to a), frameOf("/a" to reopened))
  }

  private fun path(path: String): Path = Path.of(localPath(path))

  private fun file(path: String): LocalTestFile = LocalTestFile(path)

  private fun synthetic(): VirtualFile = LightVirtualFile("View")

  private fun wrapper(original: VirtualFile): VirtualFile = LightVirtualFile("Wrapper").also { it.originalFile = original }

  private fun known(files: Set<String> = emptySet(), scope: String? = null): TabSource =
    TabSource.Known(files = files.mapTo(HashSet(), ::file), scope = scope?.let(::path))

  /** The project [b] owns the editor of each tab, and that never decides. */
  private fun membership(file: VirtualFile, source: TabSource? = null, frame: FrameRootLookup = this.frame): TabMembership =
    frame.membershipOf(TabFile(file, b, source = source).sourcePaths())

  private fun assertOwner(project: TestMember, file: VirtualFile, source: TabSource? = null, frame: FrameRootLookup = this.frame) {
    assertEquals(EditorTabGroupingProvider.projectGroup(project), membership(file, source, frame))
  }

  private fun assertUngrouped(file: VirtualFile, source: TabSource? = null, frame: FrameRootLookup = this.frame) {
    assertEquals(TabMembership.Ungrouped, membership(file, source, frame))
  }
}
