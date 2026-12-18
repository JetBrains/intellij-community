// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.repo

import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.vcsUtil.VcsUtil
import git4idea.config.GitVersion
import git4idea.config.GitVersionSpecialty
import git4idea.index.getFileStatus
import git4idea.test.git
import git4idea.test.gitPlatformContextFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.io.path.writeText

@TestApplication
internal class GitUntrackedBatchTest {
  private val context = gitPlatformContextFixture()

  @Test
  fun `require support for nested ignored files and their ignored ancestors`() {
    val support = GitVersionSpecialty.LS_FILES_REPORTS_NESTED_IGNORED_FILES
    assertThat(support.existsIn(GitVersion.NULL)).isFalse()
    assertThat(support.existsIn(GitVersion(2, 23, 4, 0))).isFalse()
    assertThat(support.existsIn(GitVersion(2, 24, 0, 0))).isFalse()
    assertThat(support.existsIn(GitVersion(2, 26, 0, 0))).isFalse()
    assertThat(support.existsIn(GitVersion(2, 27, 0, 0))).isTrue()
  }

  @Test
  fun `batch paths that fit alone but overflow the status command`(): Unit = with(context.get()) {
    val repo = initRepositoryWithRefFormat(usingReftable = false)
    val paths = (10..99).map { i ->
      val file = projectNioRoot.resolve("file $i-" + "x".repeat(75))
      VcsUtil.getFilePath(file, false)
    }
    assertThat(paths.sumOf { it.path.length - repo.root.path.length }).isEqualTo(7560)
    assertThat(untrackedStatusHandler(repo, paths.take(78), withIgnored = false).isLargeCommandLine).isFalse()
    assertThat(untrackedStatusHandler(repo, paths, withIgnored = false).isLargeCommandLine).isTrue()
    paths.first().ioFile.writeText("new")
    val result = checkNotNull(readUntrackedBatch(repo, paths, withIgnored = false))
    assertThat(result.untracked).containsExactly(paths.first())
  }

  @Test
  fun `check conflicts between the two reads with the case sensitivity of the root`(): Unit = with(context.get()) {
    val child = VcsUtil.getFilePath(projectNioRoot.resolve("build/file.txt"), false)
    val sibling = VcsUtil.getFilePath(projectNioRoot.resolve("Build/other.txt"), false)
    val directory = VcsUtil.getFilePath(projectNioRoot.resolve("Build"), true)
    val requested = listOf(child, sibling)
    val conflict = GitUntrackedRefreshResult(untracked = setOf(child), ignored = setOf(directory))
    assertThat(conflict.isConsistentWith(requested, caseSensitive = false)).isFalse()
    assertThat(conflict.isConsistentWith(requested, caseSensitive = true)).isTrue()

    val ignoredOnly = GitUntrackedRefreshResult(ignored = setOf(directory))
    assertThat(ignoredOnly.isConsistentWith(listOf(child), caseSensitive = false)).isTrue()
    assertThat(ignoredOnly.isConsistentWith(listOf(child), caseSensitive = true)).isFalse()
  }

  @Test
  fun `preserve an ignored ancestor above the common directory of every requested file`(): Unit = with(context.get()) {
    val repo = initRepositoryWithRefFormat(usingReftable = false)
    projectNioRoot.resolve(".gitignore").writeText("build/\n.*\n")
    val build = projectNioRoot.resolve("build")
    val nested = Files.createDirectories(build.resolve("deep"))
    val files = (1..100).map { nested.resolve("file-$it-" + "a".repeat(80)) }
    val paths = files.map { VcsUtil.getFilePath(it, false) }
    if (!GitVersionSpecialty.LS_FILES_REPORTS_NESTED_IGNORED_FILES.existsIn(repo)) {
      assertThat(readUntrackedBatch(repo, paths, withIgnored = true)).isNull()
      return@with
    }
    fun checkBatch() {
      val result = checkNotNull(readUntrackedBatch(repo, paths, withIgnored = true))
      assertThat(result.untracked).isEmpty()
      assertThat(result.ignored).containsExactly(VcsUtil.getFilePath(build, true))
    }
    files.first().writeText("ignored")
    checkBatch()
    Files.delete(files.first())
    checkBatch()
  }

  @Test
  fun `publish the first and last file together after multiple batches`(): Unit = timeoutRunBlocking {
    with(context.get()) {
      val repo = initRepositoryWithRefFormat(usingReftable = false)
      val holder = repo.untrackedFilesHolder
      holder.invalidate()
      holder.awaitNotBusy()
      val first = projectNioRoot.resolve("first.txt")
      val last = projectNioRoot.resolve("last.txt")
      first.writeText("first")
      last.writeText("last")
      val count = if (SystemInfo.isMac || SystemInfo.isLinux) 1600 else 100
      val removed = (1..count).map { projectNioRoot.resolve("removed-$it-" + "x".repeat(80)) }
      val paths = (listOf(first) + removed + listOf(last)).map { VcsUtil.getFilePath(it, false) }
      holder.markPossiblyUntracked(paths)
      holder.awaitNotBusy()
      assertThat(holder.untrackedFilePaths).contains(paths.first(), paths.last())
      Files.delete(first)
      Files.delete(last)
      holder.markPossiblyUntracked(paths)
      holder.awaitNotBusy()
      assertThat(holder.untrackedFilePaths).doesNotContain(paths.first(), paths.last())
    }
  }

  @Test
  fun `keep ignored parents and exclude unrelated files when paths exceed the command line limit`(): Unit = with(context.get()) {
    val repo = initRepositoryWithRefFormat(usingReftable = false)
    projectNioRoot.resolve(".gitignore").writeText("build/\n*.tmp\n")
    projectNioRoot.resolve("tracked.tmp").writeText("tracked")
    git("add -f .gitignore tracked.tmp")
    projectNioRoot.resolve("unrelated").writeText("outside")
    projectNioRoot.resolve("unrelated.tmp").writeText("outside")
    val build = Files.createDirectory(projectNioRoot.resolve("build"))
    val child = build.resolve("child")
    child.writeText("ignored")
    val files = (1..100).map { i ->
      val dir = Files.createDirectory(projectNioRoot.resolve("dir-$i-" + "a".repeat(70)))
      dir.resolve(if (i % 2 == 0) "новый файл.tmp" else "new file").also { it.writeText("new") }
    }
    val paths = (files + listOf(child, projectNioRoot.resolve("tracked.tmp"))).map { VcsUtil.getFilePath(it.toFile(), false) }
    if (!GitVersionSpecialty.LS_FILES_REPORTS_NESTED_IGNORED_FILES.existsIn(repo)) {
      assertThat(readUntrackedBatch(repo, paths, withIgnored = true)).isNull()
      assertThat(readUntrackedBatch(repo, paths, withIgnored = false)).isNotNull()
      return@with
    }
    val result = checkNotNull(readUntrackedBatch(repo, paths, withIgnored = true))
    val status = paths.chunked(25).flatMap {
      getFileStatus(project, repo.root, it, withRenames = false, withUntracked = true, withIgnored = true)
    }
    val ignoredPaths = status.filter { it.index == '!' }.map { projectNioRoot.resolve(it.path) }
    assertThat(result.ignored.map { it.ioFile.toPath() }).containsExactlyInAnyOrderElementsOf(ignoredPaths)
    val expected = files.partition { it.fileName.toString().endsWith(".tmp") }
    assertThat(result.untracked.map { it.ioFile.toPath() }).containsExactlyInAnyOrderElementsOf(expected.second)
    assertThat(result.ignored.map { it.ioFile.toPath() }).containsExactlyInAnyOrderElementsOf(expected.first + listOf(build))
    assertThat(result.ignored.single { it.ioFile.toPath() == build }.isDirectory).isTrue()
    val withoutIgnored = checkNotNull(readUntrackedBatch(repo, paths, withIgnored = false))
    assertThat(withoutIgnored.untracked).isEqualTo(result.untracked)
    assertThat(withoutIgnored.ignored).isEmpty()

    files.forEach { Files.delete(it) }
    Files.delete(child)
    val deleted = checkNotNull(readUntrackedBatch(repo, paths, withIgnored = true))
    assertThat(deleted.untracked).isEmpty()
    assertThat(deleted.ignored.map { it.ioFile.toPath() }).containsExactly(build)
  }

  @Test
  fun `treat file names as literal paths in both passes`(): Unit = with(context.get()) {
    val repo = initRepositoryWithRefFormat(usingReftable = false)
    projectNioRoot.resolve(".gitignore").writeText("*.tmp\n")
    fun create(name: String) = VcsUtil.getFilePath(projectNioRoot.resolve(name).also { it.writeText("new") }, false)
    val file = create("[ab]")
    val ignored = create("[ab].tmp")
    create("a")
    create("b.tmp")
    val paths = (1..100).map { VcsUtil.getFilePath(projectNioRoot.resolve("file-$it-" + "x".repeat(80)), false) } + file + ignored
    val withIgnored = GitVersionSpecialty.LS_FILES_REPORTS_NESTED_IGNORED_FILES.existsIn(repo)
    val result = checkNotNull(readUntrackedBatch(repo, paths, withIgnored))
    assertThat(result.untracked).containsExactly(file)
    if (withIgnored) assertThat(result.ignored).containsExactly(ignored)
  }

  @Test
  fun `keep more than 1024 scattered paths when they fit the command budget`(): Unit = with(context.get()) {
    val repo = initRepositoryWithRefFormat(usingReftable = false)
    val paths = (1..1025).map { VcsUtil.getFilePath(projectNioRoot.resolve("d$it/file.txt"), false) }
    val last = paths.last()
    last.ioFile.parentFile.mkdirs()
    last.ioFile.writeText("new")
    assertThat(untrackedStatusHandler(repo, paths, withIgnored = false).isLargeCommandLine).isTrue()
    val result = checkNotNull(readUntrackedBatch(repo, paths, withIgnored = false))
    assertThat(result.untracked).containsExactly(last)
  }

  @Test
  fun `leave full refreshes directories and oversized lists to status`(): Unit = with(context.get()) {
    val repo = initRepositoryWithRefFormat(usingReftable = false)
    fun path(name: String) = VcsUtil.getFilePath(projectNioRoot.resolve(name).toFile(), false)
    val paths = (1..100).map { path("file-$it-" + "a".repeat(80)) }
    val folder = VcsUtil.getFilePath(projectNioRoot.resolve("folder").toFile(), true)
    assertThat(readUntrackedBatch(repo, emptyList(), withIgnored = true)).isNull()
    assertThat(untrackedStatusHandler(repo, paths.take(2), withIgnored = true).isLargeCommandLine).isFalse()
    assertThat(readUntrackedBatch(repo, paths + folder, withIgnored = true)).isNull()
    val sibling = VcsUtil.getFilePath(projectNioRoot.resolveSibling(projectNioRoot.fileName.toString() + "-other").resolve("a"), false)
    assertThat(readUntrackedBatch(repo, paths + sibling, withIgnored = false)).isNull()
    // Fits four Unix batches by character count but overflows in UTF-8.
    val multibyte = List(3_000) { path("file-$it-" + "я".repeat(90)) }
    assertThat(readUntrackedBatch(repo, multibyte, withIgnored = false)).isNull()
    assertThat(readUntrackedBatch(repo, List(10_000) { path("file-$it-" + "x".repeat(60)) }, withIgnored = false)).isNull()
  }

  @Test
  fun `refresh the common directory when the file list exceeds the batch budget`(): Unit = timeoutRunBlocking {
    with(context.get()) {
      val repo = initRepositoryWithRefFormat(usingReftable = false)
      val holder = repo.untrackedFilesHolder
      holder.awaitNotBusy()
      projectNioRoot.resolve(".gitignore").writeText("*.tmp\n")
      val folder = Files.createDirectories(projectNioRoot.resolve("src/generated"))
      val paths = (1..1025).map { VcsUtil.getFilePath(folder.resolve("file-$it.txt"), false) }
      assertThat(untrackedStatusFolder(repo, paths)).isEqualTo(VcsUtil.getFilePath(folder, true))
      assertThat(untrackedStatusHandler(repo, paths.take(100), withIgnored = true).isLargeCommandLine).isFalse()
      assertThat(untrackedStatusFolder(repo, paths + VcsUtil.getFilePath(projectNioRoot.resolve("src/other"), false))).isNull()

      val extra = folder.resolve("extra.txt")
      val extraPath = VcsUtil.getFilePath(extra, false)
      val ignored = folder.resolve("extra.tmp")
      val ignoredPath = VcsUtil.getFilePath(ignored, false)
      ignored.writeText("ignored")
      extra.writeText("new")
      holder.markPossiblyUntracked(paths)
      holder.awaitNotBusy()
      assertThat(holder.untrackedFilePaths).contains(extraPath)
      assertThat(holder.ignoredFilesHolder.ignoredFilePaths).contains(ignoredPath)
      Files.delete(ignored)
      Files.delete(extra)
      holder.markPossiblyUntracked(paths)
      holder.awaitNotBusy()
      assertThat(holder.untrackedFilePaths).doesNotContain(extraPath)
      assertThat(holder.ignoredFilesHolder.ignoredFilePaths).doesNotContain(ignoredPath)

      Files.createDirectory(folder.resolve(".git"))
      assertThat(untrackedStatusFolder(repo, paths)).isNull()
    }
  }
}
