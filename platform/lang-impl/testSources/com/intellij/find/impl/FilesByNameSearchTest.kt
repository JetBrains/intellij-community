// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.find.impl

import com.intellij.find.DirectorySearchEngine
import com.intellij.find.DirectorySearchEngine.FileSearchCandidate
import com.intellij.find.FindModel
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.nio.file.Path
import java.util.function.Consumer

/**
 * The order of the sources of [FilesByNameSearch.findFiles]: a name search engine that serves each root, then the
 * filename index, then null. Each engine answer below is smaller than the disk, as the answer of minima is without the
 * files that Git ignores, so a test can tell which source answered.
 */
@TestApplication
@Timeout(30)
internal class FilesByNameSearchTest {
  private val firstPath by tempPathFixture(prefix = "first")
  private val secondPath by tempPathFixture(prefix = "second")

  @TestDisposable
  private lateinit var disposable: Disposable

  @Test
  fun `without an engine and without an index, the search gives null`(): Unit = timeoutRunBlocking {
    createFiles(firstPath, NAME)
    withEngines()

    assertThat(findFiles(firstPath, hasFileBasedIndex = false)).isNull()
  }

  @Test
  fun `without an engine, the filename index answers with each file of the name that the VFS holds`(): Unit = timeoutRunBlocking {
    val root = createFiles(firstPath, NAME, "ignored/$NAME", "other.toml")
    withEngines()

    assertThat(findFiles(firstPath).orEmpty().pathsBelow(firstPath, secondPath))
      .containsExactlyInAnyOrder("${root.path}/$NAME", "${root.path}/ignored/$NAME")
  }

  @Test
  fun `an engine that serves each root answers, also without an index`(): Unit = timeoutRunBlocking {
    val first = createFiles(firstPath, NAME, "ignored/$NAME")
    val second = createFiles(secondPath, "pkg/$NAME")
    withEngines(TestEngine(weight = 1, answer = listOf(NAME, "pkg/$NAME")))

    for (hasFileBasedIndex in listOf(true, false)) {
      assertThat(findFiles(firstPath, secondPath, hasFileBasedIndex = hasFileBasedIndex).orEmpty().pathsBelow(firstPath, secondPath))
        .describedAs("hasFileBasedIndex=$hasFileBasedIndex")
        .containsExactlyInAnyOrder("${first.path}/$NAME", "${second.path}/pkg/$NAME")
    }
  }

  @Test
  fun `an engine answer keeps only the exact name below the root`(): Unit = timeoutRunBlocking {
    val root = createFiles(firstPath, NAME, "sub/x$NAME", "sub/$NAME.bak", "dir/$NAME/inner.txt")
    // A fuzzy match of the engine sends folders and files of other names, as `goto_file` does.
    withEngines(TestEngine(weight = 1, answer = listOf("", NAME, "sub", "sub/x$NAME", "sub/$NAME.bak", "dir/$NAME", "../$NAME")))

    // A folder of the name stays, as in the filename index. The caller filters the folders.
    assertThat(findFiles(firstPath).orEmpty().pathsBelow(firstPath, secondPath))
      .containsExactlyInAnyOrder("${root.path}/$NAME", "${root.path}/dir/$NAME")
  }

  @Test
  fun `an engine with its own exact name search answers through it, not through the fuzzy search`(): Unit = timeoutRunBlocking {
    val root = createFiles(firstPath, NAME, "pkg/$NAME")
    val engine = object : DirectorySearchEngine by TestEngine(weight = 1, answer = null) {
      override fun searchNames(directory: VirtualFile, pathPattern: String, consumer: Consumer<FileSearchCandidate>) {
        error("The search of an exact name must not use the fuzzy search.")
      }

      override fun searchExactName(directory: VirtualFile, name: String, consumer: Consumer<FileSearchCandidate>) {
        consumer.accept(FileSearchCandidate.fromPath(Path.of(directory.path, "pkg", name)))
      }
    }
    withEngines(engine)

    assertThat(findFiles(firstPath).orEmpty().pathsBelow(firstPath, secondPath)).containsExactly("${root.path}/pkg/$NAME")
  }

  @Test
  fun `a root that no engine serves sends every root to the filename index`(): Unit = timeoutRunBlocking {
    val first = createFiles(firstPath, NAME, "ignored/$NAME")
    val second = createFiles(secondPath, NAME)
    withEngines(TestEngine(weight = { if (it.path == first.path) 1 else -1 }, answer = listOf(NAME)))

    assertThat(findFiles(firstPath, secondPath).orEmpty().pathsBelow(firstPath, secondPath))
      .containsExactlyInAnyOrder("${first.path}/$NAME", "${first.path}/ignored/$NAME", "${second.path}/$NAME")
    assertThat(findFiles(firstPath, secondPath, hasFileBasedIndex = false)).isNull()
  }

  @Test
  fun `an engine of the weight 0 does not count`(): Unit = timeoutRunBlocking {
    val root = createFiles(firstPath, NAME, "ignored/$NAME")
    withEngines(TestEngine(weight = 0, answer = listOf(NAME)))

    assertThat(findFiles(firstPath).orEmpty().pathsBelow(firstPath, secondPath))
      .containsExactlyInAnyOrder("${root.path}/$NAME", "${root.path}/ignored/$NAME")
  }

  @Test
  fun `the engine of the highest weight answers`(): Unit = timeoutRunBlocking {
    val root = createFiles(firstPath, NAME, "pkg/$NAME")
    withEngines(TestEngine(weight = 1, answer = listOf(NAME)), TestEngine(weight = 2, answer = listOf("pkg/$NAME")))

    assertThat(findFiles(firstPath).orEmpty().pathsBelow(firstPath, secondPath)).containsExactly("${root.path}/pkg/$NAME")
  }

  @Test
  fun `an engine that steps aside sends the search to the filename index, or gives null without one`(): Unit = timeoutRunBlocking {
    val root = createFiles(firstPath, NAME, "ignored/$NAME")
    withEngines(TestEngine(weight = 1, answer = null))

    assertThat(findFiles(firstPath).orEmpty().pathsBelow(firstPath, secondPath))
      .containsExactlyInAnyOrder("${root.path}/$NAME", "${root.path}/ignored/$NAME")
    assertThat(findFiles(firstPath, hasFileBasedIndex = false)).isNull()
  }

  /**
   * The engine of minima has the weight `-1` until it has a ready executable. So the answer of one root can move from
   * the filename index to the engine in one session, and a file that only the index holds then leaves it.
   */
  @Test
  fun `the answer moves from the filename index to the engine when the engine becomes ready`(): Unit = timeoutRunBlocking {
    val root = createFiles(firstPath, NAME, "ignored/$NAME")
    var ready = false
    withEngines(TestEngine(weight = { if (ready) 1 else -1 }, answer = listOf(NAME)))

    assertThat(findFiles(firstPath).orEmpty().pathsBelow(firstPath, secondPath))
      .containsExactlyInAnyOrder("${root.path}/$NAME", "${root.path}/ignored/$NAME")
    ready = true
    assertThat(findFiles(firstPath).orEmpty().pathsBelow(firstPath, secondPath)).containsExactly("${root.path}/$NAME")
  }

  private suspend fun findFiles(vararg roots: Path, hasFileBasedIndex: Boolean = true): List<VirtualFile>? =
    FilesByNameSearch.findFiles(NAME, roots.toList(), EVERY_FILE, null, hasFileBasedIndex)

  /**
   * The paths of [this] below the roots of the test. The filename index is application-wide, so its answer also holds
   * the files of other tests, which the search does not filter by the roots.
   */
  private fun List<VirtualFile>.pathsBelow(vararg roots: Path): List<String> {
    val prefixes = roots.mapNotNull { LocalFileSystem.getInstance().findFileByNioFile(it)?.path?.plus("/") }
    return map { it.path }.filter { path -> prefixes.any { path.startsWith(it) } }
  }

  private fun withEngines(vararg engines: DirectorySearchEngine) {
    ExtensionTestUtil.maskExtensions(DirectorySearchEngine.EP_NAME, engines.toList(), disposable)
  }

  private suspend fun createFiles(directory: Path, vararg paths: String): VirtualFile = edtWriteAction {
    val root = VfsUtil.createDirectories(directory.toString())
    for (path in paths) {
      val parent = VfsUtil.createDirectories("${root.path}/${path.substringBeforeLast('/', "")}")
      VfsUtil.saveText(parent.createChildData(this, path.substringAfterLast('/')), "[project]")
    }
    root
  }

  /** Answers each root that [weight] serves with [answer], relative to the root, or steps aside when [answer] is null. */
  private class TestEngine(private val weight: (VirtualFile) -> Int, private val answer: List<String>?) : DirectorySearchEngine {
    constructor(weight: Int, answer: List<String>?) : this({ weight }, answer)

    override fun canSearch(findModel: FindModel): Boolean = false

    override fun canSearchNames(): Boolean = true

    override fun getWeight(directory: VirtualFile): Int = weight(directory)

    override fun searchDirectory(directory: VirtualFile, findModel: FindModel, consumer: Consumer<in Collection<VirtualFile>>) {
      error("The directory search is not part of this test.")
    }

    override fun searchNames(directory: VirtualFile, pathPattern: String, consumer: Consumer<FileSearchCandidate>) {
      val paths = answer ?: throw IllegalStateException("the engine steps aside")
      for (path in paths) {
        consumer.accept(FileSearchCandidate.fromPath(Path.of(directory.path).resolve(path).normalize()))
      }
    }
  }
}

private const val NAME = "pyproject.toml"

/** The filename index holds each file of the VFS, so the test asks without the filters of a project. */
private val EVERY_FILE = object : GlobalSearchScope() {
  override fun contains(file: VirtualFile): Boolean = true

  override fun isSearchInModuleContent(aModule: Module): Boolean = true

  override fun isSearchInLibraries(): Boolean = true

  override fun getProject(): Project? = null
}
