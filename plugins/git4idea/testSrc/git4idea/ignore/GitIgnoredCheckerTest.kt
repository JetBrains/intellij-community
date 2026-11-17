// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package git4idea.ignore

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.vcs.Ignored
import com.intellij.openapi.vcs.NotIgnored
import com.intellij.openapi.vcs.VcsIgnoreChecker
import com.intellij.openapi.vcs.changes.VcsIgnoreManagerImpl
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.newvfs.RefreshQueue
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.platform.testFramework.junit5.eel.params.api.TestApplicationWithEel
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.vcs.test.EelsForVcs
import git4idea.GitVcs
import git4idea.repo.GitRepositoryFiles
import git4idea.test.GitPlatformTestContext
import git4idea.test.createRepository
import git4idea.test.gitPlatformContextFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.params.ParameterizedClass
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.createFile
import kotlin.io.path.writeText

private const val folderName = "new_folder"

@TestApplicationWithEel(osesMayNotHaveRemoteEels = [OS.WINDOWS, OS.LINUX, OS.MAC])
@ParameterizedClass
@EelsForVcs
internal class GitIgnoredCheckerTest(private val eelHolder: EelHolder) {
  private val fixture = gitPlatformContextFixture()
  private val context: GitPlatformTestContext get() = fixture.get()

  @TestDisposable
  lateinit var testDisposable: Disposable

  private lateinit var gitIgnoreChecker: VcsIgnoreChecker
  private lateinit var gitIgnore: Path

  @BeforeEach
  fun setUp(): Unit = with(context) {
    createRepository(project, projectPath)
    gitIgnoreChecker = VcsIgnoreManagerImpl.EP_NAME.extensionList.find { it.supportedVcs == GitVcs.getKey() }
                       ?: throw IllegalStateException("Cannot find registered GitRootChecker")
    gitIgnore = projectNioRoot.resolve(GitRepositoryFiles.GITIGNORE).apply {
      createFile()
      RefreshQueue.getInstance().refreshPaths(false, false, null, setOf(this))
    }
  }

  @Test
  fun `test ignored in gitignore`(): Unit = with(context) {
    val dir = WriteAction.computeAndWait<Path, IOException> {
      VfsUtil.createDirectoryIfMissing(projectRoot, folderName).toNioPath()
    }

    gitIgnore.writeText("$folderName/")
    assertThat(gitIgnoreChecker.isIgnored(projectRoot, dir)).isInstanceOf(Ignored::class.java)

    gitIgnore.writeText(folderName)
    assertThat(gitIgnoreChecker.isIgnored(projectRoot, dir)).isInstanceOf(Ignored::class.java)

    gitIgnore.writeText("*")
    assertThat(gitIgnoreChecker.isIgnored(projectRoot, dir)).isInstanceOf(Ignored::class.java)
  }

  @Test
  fun `test not ignored in gitignore`(): Unit = with(context) {
    val dir = WriteAction.computeAndWait<Path, IOException> {
      VfsUtil.createDirectoryIfMissing(projectRoot, folderName).toNioPath()
    }

    assertThat(gitIgnoreChecker.isIgnored(projectRoot, dir)).isInstanceOf(NotIgnored::class.java)

    gitIgnore.writeText("!$folderName/")
    assertThat(gitIgnoreChecker.isIgnored(projectRoot, dir)).isInstanceOf(NotIgnored::class.java)

    gitIgnore.writeText("!$folderName")
    assertThat(gitIgnoreChecker.isIgnored(projectRoot, dir)).isInstanceOf(NotIgnored::class.java)

    gitIgnore.writeText("*\n!$folderName\n!$folderName/**")
    assertThat(gitIgnoreChecker.isIgnored(projectRoot, dir)).isInstanceOf(NotIgnored::class.java)
  }
}