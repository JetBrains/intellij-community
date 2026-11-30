// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.actions

import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CustomizedDataContext
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.vcs.FileStatus
import com.intellij.openapi.vcs.VcsDataKeys
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.vcs.test.refresh
import com.intellij.vcs.test.updateChangeListManager
import git4idea.test.GitSingleRepoContext
import git4idea.test.cd
import git4idea.test.createSubRepository
import git4idea.test.file
import git4idea.test.git
import git4idea.test.gitSingleRepoContextFixture
import git4idea.test.updateUntrackedFiles
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import kotlin.io.path.writeText

@TestApplication
class GitRemoveFromVcsActionTest {
  private val fixture = gitSingleRepoContextFixture()
  private val context: GitSingleRepoContext get() = fixture.get()

  @Test
  fun `action is visible for tracked and staged files`(): Unit = with(context) {
    file("tracked.txt").create("tracked content\n")
    git("add tracked.txt")
    git("commit -m initial")
    file("staged.txt").create("staged content\n")
    git("add staged.txt")
    refreshStatuses()

    assertThat(isActionVisible(findFile("tracked.txt"), findFile("staged.txt"))).isTrue()
  }

  @Test
  fun `action is hidden when the selection has an unversioned file`(): Unit = with(context) {
    file("tracked.txt").create("tracked content\n")
    git("add tracked.txt")
    git("commit -m initial")
    file("unversioned.txt").create("unversioned content\n")
    refreshStatuses()

    assertThat(isActionVisible(findFile("tracked.txt"), findFile("unversioned.txt"))).isFalse()
  }

  @Test
  fun `action is hidden for an ignored file`(): Unit = with(context) {
    file(".gitignore").create("ignored.txt\n")
    git("add .gitignore")
    git("commit -m initial")
    file("ignored.txt").create("ignored content\n")
    refreshStatuses()

    assertThat(isActionVisible(findFile("ignored.txt"))).isFalse()
  }

  @Test
  fun `action is hidden for a file outside Git`(): Unit = with(context) {
    val path = testNioRoot.resolve("outside.txt")
    path.writeText("outside content\n")
    val outsideFile = checkNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(path))

    assertThat(isActionVisible(outsideFile)).isFalse()
  }

  @Test
  fun `removing tracked and newly staged files keeps them on disk`(): Unit = with(context) {
    file("tracked.txt").create("tracked content\n")
    file("unselected.txt").create("unselected content\n")
    git("add .")
    git("commit -m initial")
    file("tracked.txt").write("local changes\n")
    file("staged.txt").create("staged content\n")
    git("add staged.txt")
    val trackedFile = findFile("tracked.txt")
    val stagedFile = findFile("staged.txt")

    removeFilesFromVersionControl(project, listOf(trackedFile, stagedFile))
    timeoutRunBlocking { repo.untrackedFilesHolder.awaitNotBusy() }
    changeListManager.waitUntilRefreshed()

    assertThat(git("ls-files")).contains("unselected.txt").doesNotContain("tracked.txt", "staged.txt")
    assertThat(changeListManager.getChange(trackedFile)?.fileStatus).isEqualTo(FileStatus.DELETED)
    assertThat(changeListManager.isUnversioned(trackedFile)).isTrue()
    assertThat(changeListManager.isUnversioned(stagedFile)).isTrue()
    assertThat(file("tracked.txt").read()).isEqualTo("local changes\n")
    assertThat(file("staged.txt").read()).isEqualTo("staged content\n")
  }

  @Test
  fun `removing directory selection removes tracked descendants and keeps local files`(): Unit = with(context) {
    file("directory/tracked.txt").create("tracked content\n")
    file("directory/nested/child.txt").create("nested content\n")
    file("selected.txt").create("selected content\n")
    file("outside.txt").create("outside content\n")
    git("add .")
    git("commit -m initial")
    file("directory/tracked.txt").write("local changes\n")
    file("directory/staged.txt").create("staged content\n")
    git("add directory/staged.txt")
    val trackedFile = findFile("directory/tracked.txt")

    removeFilesFromVersionControl(project, listOf(findFile("directory"), trackedFile, findFile("selected.txt")))
    timeoutRunBlocking { repo.untrackedFilesHolder.awaitNotBusy() }
    changeListManager.waitUntilRefreshed()

    assertThat(git("ls-files")).contains("outside.txt").doesNotContain(
      "directory/tracked.txt", "directory/nested/child.txt", "directory/staged.txt", "selected.txt",
    )
    assertThat(file("directory/tracked.txt").read()).isEqualTo("local changes\n")
    assertThat(file("directory/nested/child.txt").read()).isEqualTo("nested content\n")
    assertThat(changeListManager.getChange(trackedFile)?.fileStatus).isEqualTo(FileStatus.DELETED)
    assertThat(changeListManager.isUnversioned(trackedFile)).isTrue()
  }

  @Test
  fun `removing directory without tracked files succeeds`(): Unit = with(context) {
    file("directory/unversioned.txt").create("unversioned content\n")
    refresh()

    assertThatCode {
      removeFilesFromVersionControl(project, listOf(findFile("directory")))
    }.doesNotThrowAnyException()
  }

  @Test
  fun `removing repository root keeps files on disk`(): Unit = with(context) {
    file("tracked.txt").create("file content\n")
    git("add tracked.txt")
    git("commit -m initial")

    removeFilesFromVersionControl(project, listOf(repo.root))

    assertThat(git("ls-files")).isEmpty()
    assertThat(file("tracked.txt").read()).isEqualTo("file content\n")
  }

  @Test
  fun `removing directory with conflicting staged and working changes fails`(): Unit = with(context) {
    file("directory/conflict.txt").create("committed content\n")
    git("add directory/conflict.txt")
    git("commit -m initial")

    file("directory/conflict.txt").write("staged content\n")
    git("add directory/conflict.txt")
    file("directory/conflict.txt").write("working content\n")

    assertThatThrownBy {
      removeFilesFromVersionControl(project, listOf(findFile("directory")))
    }.isInstanceOf(VcsException::class.java)

    assertThat(git("ls-files")).contains("directory/conflict.txt")
    assertThat(file("directory/conflict.txt").read()).isEqualTo("working content\n")
  }

  @Test
  fun `failure in one repository does not stop other repositories`(): Unit = with(context) {
    val child = repo.createSubRepository("child")
    cd(child)
    child.file("tracked.txt").create("child content\n")
    child.git("add tracked.txt")
    child.git("commit -m initial")

    cd(repo)
    file("conflict.txt").create("committed content\n")
    git("add conflict.txt")
    git("commit -m initial")
    file("conflict.txt").write("staged content\n")
    git("add conflict.txt")
    file("conflict.txt").write("working content\n")

    assertThatThrownBy {
      removeFilesFromVersionControl(
        project,
        listOf(
          findFile("conflict.txt"),
          checkNotNull(child.root.findFileByRelativePath("tracked.txt")),
        ),
      )
    }.isInstanceOf(VcsException::class.java).hasMessageContaining("conflict.txt")

    assertThat(git("ls-files")).contains("conflict.txt")
    assertThat(child.git("ls-files")).doesNotContain("tracked.txt")
    assertThat(child.root.toNioPath().resolve("tracked.txt")).hasContent("child content\n")
  }

  private fun GitSingleRepoContext.findFile(path: String): VirtualFile = checkNotNull(repo.root.findFileByRelativePath(path))

  private fun GitSingleRepoContext.refreshStatuses() {
    refresh()
    updateChangeListManager()
    updateUntrackedFiles()
  }

  private fun GitSingleRepoContext.isActionVisible(vararg files: VirtualFile): Boolean {
    val dataContext = CustomizedDataContext.withSnapshot(DataContext.EMPTY_CONTEXT) { sink ->
      sink[CommonDataKeys.PROJECT] = project
      sink[VcsDataKeys.VIRTUAL_FILES] = files.toList()
    }
    val event = TestActionEvent.createTestEvent(dataContext)
    GitRemoveFromVcsAction().update(event)
    return event.presentation.isEnabledAndVisible
  }
}
