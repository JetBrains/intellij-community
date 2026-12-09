// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package hg4idea.test

import com.intellij.openapi.application.PluginPathManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vcs.Executor.cd
import com.intellij.openapi.vcs.Executor.debug
import com.intellij.openapi.vcs.Executor.touch
import com.intellij.openapi.vcs.VcsDirectoryMapping
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.vcs.test.VcsPlatformTestContext
import com.intellij.vcs.test.vcsPlatformContextFixture
import hg4idea.test.HgExecutor.hg
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.zmlx.hg4idea.HgGlobalSettings
import org.zmlx.hg4idea.HgVcs
import org.zmlx.hg4idea.util.HgUtil
import java.io.File

/**
 * The state and the helpers of an hg test on a heavy project.
 *
 * Create it with [hgPlatformContextFixture] as an instance field, and put `@TestApplication` on the test class.
 * The project root is an hg repository with one commit, and the VCS mapping of the project points to it.
 * The current directory of [com.intellij.openapi.vcs.Executor] is the `.hg` directory of the repository after the setup.
 * Each test gets a new project, because the tests write repositories and files into the project directory.
 */
class HgPlatformTestContext internal constructor(
  vcsContext: VcsPlatformTestContext,
  val vcs: HgVcs,
) : VcsPlatformTestContext by vcsContext {

  /**
   * The repository in the project root.
   */
  val repository: VirtualFile
    get() = projectRoot

  /**
   * The clone of [repository] that [prepareSecondRepository] creates, or `null` before the call.
   */
  var childRepo: VirtualFile? = null
    private set

  /**
   * Clones [repository] into its subdirectory `childRepo`, maps both repositories to hg, and sets [childRepo].
   */
  fun prepareSecondRepository(): VirtualFile {
    val repository = repository
    cd(repository)
    hg("clone " + repository.canonicalPath + " childRepo")
    repository.refresh(false, true)
    val childRepo = requireNotNull(repository.findChild("childRepo"))
    this.childRepo = childRepo
    cd(childRepo)
    hg("pull")
    hg("update")
    setUpHgrc(childRepo)
    HgTestUtil.updateDirectoryMappings(project, repository)
    HgTestUtil.updateDirectoryMappings(project, childRepo)
    return childRepo
  }

  companion object {
    const val COMMIT_MESSAGE: String = "text"

    /**
     * Creates a new project in a test root with an hg repository in the project root.
     */
    @JvmStatic
    fun hgPlatformContextFixture(): TestFixture<HgPlatformTestContext> = vcsPlatformContextFixture().hgPlatformFixture()

    /**
     * Creates an hg repository in [repoRoot] with one committed file `file.txt`.
     */
    @JvmStatic
    fun initRepo(repoRoot: String) {
      cd(repoRoot)
      hg("init")
      touch("file.txt")
      hg("add file.txt")
      hg("commit -m initial -u asd")
    }

    @JvmStatic
    fun appendToHgrc(repositoryRoot: VirtualFile, text: String) {
      cd(".hg")
      val hgrc = File(File(repositoryRoot.path, ".hg"), "hgrc")
      FileUtil.appendToFile(hgrc, text)
      assertTrue(hgrc.exists())
      repositoryRoot.refresh(false, true)
      cd(repositoryRoot)
    }

    @JvmStatic
    fun updateRepoConfig(project: Project, repo: VirtualFile?) {
      val hgRepository = HgUtil.getRepositoryManager(project).getRepositoryForRoot(repo)
      assertNotNull(hgRepository)
      hgRepository!!.updateConfig()
    }

    internal fun setUpHgrc(repositoryRoot: VirtualFile) {
      cd(".hg")
      val pluginRoot = File(PluginPathManager.getPluginHomePath("hg4idea"))
      val pathToHgrc = "testData\\repo\\dot_hg"
      val hgrcFile = File(File(pluginRoot, FileUtil.toSystemIndependentName(pathToHgrc)), "hgrc")
      val hgrc = File(File(repositoryRoot.path, ".hg"), "hgrc")
      FileUtil.appendToFile(hgrc, FileUtil.loadFile(hgrcFile))
      assertTrue(hgrc.exists())
      repositoryRoot.refresh(false, true)
    }
  }
}

/**
 * Sets up hg on the project of the receiver: the hg executable, an hg repository in the project root, and the VCS mapping.
 */
fun TestFixture<VcsPlatformTestContext>.hgPlatformFixture(): TestFixture<HgPlatformTestContext> = testFixture {
  val vcsContext = init()
  val projectRoot = vcsContext.projectRoot
  cd(projectRoot)
  val vcs = requireNotNull(HgVcs.getInstance(vcsContext.project))
  HgGlobalSettings.getInstance().setHgExecutable(HgExecutor.getHgExecutable())
  debug(HgExecutor.getHgExecutable())
  vcs.projectSettings.setCheckIncomingOutgoing(false)
  vcs.checkVersion()
  debug(hg("version"))
  HgPlatformTestContext.initRepo(projectRoot.path)
  val context = HgPlatformTestContext(vcsContext, vcs)
  HgPlatformTestContext.setUpHgrc(projectRoot)
  vcsContext.vcsManager.setDirectoryMappings(listOf(VcsDirectoryMapping(projectRoot.path, HgVcs.VCS_NAME)))
  initialized(context) {
    HgGlobalSettings.getInstance().setHgExecutable(null)
  }
}
