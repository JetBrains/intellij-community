// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.changes

import com.intellij.openapi.diff.impl.patch.BinaryFilePatch
import com.intellij.openapi.vcs.changes.patch.PatchWriter
import com.intellij.testFramework.junit5.TestApplication
import git4idea.repo.GitObjectFormat
import git4idea.test.GitSingleRepoContext
import git4idea.test.addCommit
import git4idea.test.createRepository
import git4idea.test.git
import git4idea.test.gitSingleRepoContextFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.nio.file.Path
import kotlin.io.path.deleteExisting
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeBytes

@TestApplication
@ParameterizedClass(name = "git object format = {0}")
@EnumSource(GitObjectFormat::class)
internal class GitBinaryPatchCompatibilityTest(private val objectFormat: GitObjectFormat) {
  private val fixture = gitSingleRepoContextFixture(objectFormat = objectFormat)
  private val context: GitSingleRepoContext get() = fixture.get()
  private val fileName = "binary.dat"
  private val beforeBytes = byteArrayOf(0, 1, 2, 3, 4, 5, -1, -128)
  private val afterBytes = byteArrayOf(0, 1, 42, 3, 4, 5, -1, -128, 6, 7)

  enum class ChangeKind { ADD, MODIFY, DELETE }

  @ParameterizedTest
  @EnumSource(ChangeKind::class)
  fun `apply the patch from the IDE`(kind: ChangeKind, @TempDir patchDirectory: Path): Unit = with(context) {
    val change = prepareChange(kind)
    val patchFile = writePatch(listOf(change), patchDirectory)
    checkAndApply(patchFile, change)
  }

  @Test
  fun `apply the patch with a different base directory`(@TempDir patchDirectory: Path): Unit = with(context) {
    val change = prepareChange(ChangeKind.MODIFY)
    val name = "${projectNioRoot.fileName}/$fileName"
    change.beforeName = name
    change.afterName = name
    val patchFile = writePatch(listOf(change), patchDirectory, projectNioRoot.parent)
    checkAndApply(patchFile, change, strip = 2)
  }

  @Test
  fun `use the format of each repository in one patch`(@TempDir patchDirectory: Path): Unit = with(context) {
    val change = prepareChange(ChangeKind.MODIFY)
    val expectedIndex = "index ${git("rev-parse HEAD:$fileName")}..${git("hash-object $fileName")}"

    val nestedFormat = GitObjectFormat.entries.single { it != objectFormat }
    val nestedRoot = projectNioRoot.resolve("nested")
    val nestedRepo = createRepository(project, nestedRoot, makeInitialCommit = true, objectFormat = nestedFormat)
    val nestedFile = nestedRoot.resolve(fileName)
    nestedFile.writeBytes(beforeBytes)
    nestedRepo.git("add -- $fileName")
    nestedRepo.git("commit -m 'Add the binary file'")
    val nestedBefore = nestedRepo.git("hash-object $fileName")
    nestedFile.writeBytes(afterBytes)
    val nestedAfter = nestedRepo.git("hash-object $fileName")

    val nestedChange = binaryPatch(beforeBytes, afterBytes, "nested/$fileName")
    val patchFile = writePatch(listOf(change, nestedChange), patchDirectory)
    val indexLines = patchFile.readText().lineSequence().filter { it.startsWith("index ") }.toList()
    assertThat(indexLines).containsExactly(expectedIndex, "index $nestedBefore..$nestedAfter")
  }

  private fun GitSingleRepoContext.prepareChange(kind: ChangeKind): BinaryFilePatch {
    assertThat(git("rev-parse --show-object-format")).isEqualTo(objectFormat.value)
    val before = if (kind == ChangeKind.ADD) null else beforeBytes
    val after = if (kind == ChangeKind.DELETE) null else afterBytes
    val file = projectNioRoot.resolve(fileName)
    if (before != null) {
      file.writeBytes(before)
      addCommit("Add the binary file")
    }
    if (after != null) file.writeBytes(after) else file.deleteExisting()
    if (before == null) git("add -N -- $fileName")
    return binaryPatch(before, after)
  }

  private fun binaryPatch(before: ByteArray?, after: ByteArray?, name: String = fileName): BinaryFilePatch =
    BinaryFilePatch(before, after).also {
      it.beforeName = name
      it.afterName = name
    }

  private fun GitSingleRepoContext.writePatch(
    patches: List<BinaryFilePatch>,
    patchDirectory: Path,
    basePath: Path = projectNioRoot,
  ): Path {
    val patchFile = patchDirectory.resolve("ide.patch")
    PatchWriter.writePatches(project, patchFile, basePath, patches, null)
    return patchFile
  }

  private fun GitSingleRepoContext.checkAndApply(patchFile: Path, change: BinaryFilePatch, strip: Int = 1) {
    val patchText = patchFile.readText()
    assertThat(patchText).contains("GIT binary patch")

    git("reset --hard HEAD")
    val file = projectNioRoot.resolve(fileName)
    assertContent(file, change.beforeContent)

    val patchPath = patchFile.invariantSeparatorsPathString
    git("apply -p$strip --check '$patchPath'")
    git("apply -p$strip '$patchPath'")
    assertContent(file, change.afterContent)
  }

  private fun assertContent(file: Path, expected: ByteArray?) {
    if (expected == null) assertThat(file).doesNotExist()
    else assertThat(file.readBytes()).isEqualTo(expected)
  }
}