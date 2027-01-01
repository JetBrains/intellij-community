// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.branch

import com.intellij.openapi.application.EDT
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.ui.UIUtil
import git4idea.i18n.GitBundle
import git4idea.repo.GitRepository
import git4idea.test.GitPlatformTestContext
import git4idea.test.createRepository
import git4idea.test.git
import git4idea.test.gitPlatformContextFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import javax.swing.JCheckBox

@TestApplication
internal class GitNewBranchDialogTest {
  private val fixture = gitPlatformContextFixture()
  private val context: GitPlatformTestContext get() = fixture.get()

  private lateinit var first: GitRepository
  private lateinit var second: GitRepository

  @BeforeEach
  fun setUp(): Unit = with(context) {
    first = createRepository(project, testNioRoot.resolve("first").toString())
    second = createRepository(project, testNioRoot.resolve("second").toString())
  }

  @Test
  fun `test overwrite is enabled only when a selected repository has the branch`() {
    second.git("branch feature")
    second.update()

    val overwriteEnabled = withDialog(listOf(first), "feature") { panel ->
      listOf(first, second, ALL_REPOSITORIES, first).map { repository ->
        panel.select(repository)
        UIUtil.findComponentOfType(panel, JCheckBox::class.java)!!.isEnabled
      }
    }

    assertThat(overwriteEnabled).containsExactly(false, true, true, false)
  }

  @Test
  fun `test directory of a branch is a conflict only in the repository of the branch`() {
    second.git("branch feature/task")
    second.update()

    val errors = withDialog(listOf(first), "feature") { panel ->
      listOf(first, second, ALL_REPOSITORIES, first).map { repository ->
        panel.select(repository)
        panel.validateAll().map { it.message }
      }
    }

    val conflict = GitBundle.message("new.branch.dialog.error.branch.clashes.with.directory", "feature")
    assertThat(errors).containsExactly(emptyList(), listOf(conflict), listOf(conflict), emptyList())
  }

  @Test
  fun `test all given repositories are checked until another item is selected`(): Unit = with(context) {
    createRepository(project, testNioRoot.resolve("third").toString())
    second.git("branch feature")
    second.update()

    val (overwriteEnabled, errors) = withDialog(listOf(first, second), "feature") { panel ->
      UIUtil.findComponentOfType(panel, JCheckBox::class.java)!!.isEnabled to panel.validateAll().map { it.message }
    }

    assertThat(overwriteEnabled).isTrue()
    assertThat(errors.single()).contains(GitBundle.message("new.branch.dialog.error.branch.already.exists", "feature"))
  }

  private fun <T> withDialog(repositories: List<GitRepository>, branchName: String, action: (DialogPanel) -> T): T = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val dialog = GitNewBranchDialog(context.project, repositories, "New Branch", branchName,
                                      showCheckOutOption = false, showResetOption = true)
      try {
        action(UIUtil.getParentOfType(DialogPanel::class.java, dialog.preferredFocusedComponent)!!)
      }
      finally {
        dialog.close(DialogWrapper.CANCEL_EXIT_CODE)
      }
    }
  }

  private fun DialogPanel.select(repository: GitRepository?) {
    UIUtil.findComponentOfType(this, ComboBox::class.java)!!.selectedItem = repository
  }

  private companion object {
    val ALL_REPOSITORIES: GitRepository? = null
  }
}
