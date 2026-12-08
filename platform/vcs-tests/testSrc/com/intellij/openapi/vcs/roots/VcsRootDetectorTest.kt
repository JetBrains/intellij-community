// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.roots

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.service
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.impl.DefaultVcsRootPolicy
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.platform.testFramework.junit5.eel.params.api.TestApplicationWithEel
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.utils.io.createDirectory
import com.intellij.testFramework.utils.io.createFile
import com.intellij.vcs.test.EelsForVcs
import com.intellij.vcs.test.testRoot
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.jps.model.serialization.PathMacroUtil
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.params.ParameterizedClass
import kotlin.io.path.createSymbolicLinkPointingTo

@TestApplicationWithEel(osesMayNotHaveRemoteEels = [OS.WINDOWS, OS.LINUX, OS.MAC])
@ParameterizedClass
@EelsForVcs
class VcsRootDetectorTest(private val eelHolder: EelHolder) {
  private val fixture = vcsRootContextFixture()
  private val context: VcsRootTestContext get() = fixture.get()

  @Test
  fun `test no roots`(): Unit = with(context) {
    expect(emptyList())
  }

  @Test
  fun `test project dir is the only root`(): Unit = with(context) {
    initRepository(projectRoot)
    expect(projectRoot)
  }

  @Test
  fun `test root under project`(): Unit = with(context) {
    val roots = createVcsRoots(listOf("src"))
    expect(roots)
  }

  @Test
  fun `test root policy restricts repository scanning`(@TestDisposable disposable: Disposable): Unit = with(context) {
    val roots = createVcsRoots("src", "generated/nested", registerContentRoot = false)
    PsiTestUtil.addContentRoot(rootModule, projectRoot)
    val originalPolicy = DefaultVcsRootPolicy.getInstance(project)
    project.replaceService(DefaultVcsRootPolicy::class.java, object : DefaultVcsRootPolicy(project) {
      override fun getDefaultVcsRoots(): Collection<VirtualFile> = originalPolicy.getDefaultVcsRoots()

      override fun shouldScanDirectory(directory: VirtualFile): Boolean {
        return super.shouldScanDirectory(directory) && directory.name != "generated"
      }
    }, disposable)

    expect(roots[0])
  }

  @Test
  fun `test root policy permits scanning outside module content`(@TestDisposable disposable: Disposable): Unit = with(context) {
    val roots = createVcsRoots("src", registerContentRoot = false)
    project.replaceService(DefaultVcsRootPolicy::class.java, object : DefaultVcsRootPolicy(project) {
      override fun getDefaultVcsRoots(): Collection<VirtualFile> = listOf(projectRoot)

      override fun shouldScanDirectory(directory: VirtualFile): Boolean = true
    }, disposable)

    expect(roots)
  }

  @Test
  fun `test 3 roots under project`(): Unit = with(context) {
    val vcsRoots = createVcsRoots(listOf(PathMacroUtil.DIRECTORY_STORE_NAME, "src", "community", "test"))
    expect(vcsRoots.subList(1, 4))
  }

  @Test
  fun `test vcs root above project`(): Unit = with(context) {
    initRepository(testRoot)
    expect(testRoot)
  }

  @Test
  fun `test one main and two nested sibling roots`(): Unit = with(context) {
    initRepository(projectRoot)
    val roots = createVcsRoots("community", "contrib")
    expect(roots + projectRoot)
  }

  @Test
  fun `test one above and one under`(): Unit = with(context) {
    VfsTestUtil.createDir(testRoot, DOT_MOCK)
    val roots = createVcsRoots("subroot")
    expect(roots + testRoot)
  }

  @Test
  fun `test one above and one for project should show only project root`(): Unit = with(context) {
    initRepository(testRoot)
    initRepository(projectRoot)
    expect(projectRoot)
  }

  @Test
  fun `test dont detect above if project is ignored there`(): Unit = with(context) {
    rootChecker.setIgnored(projectRoot)
    initRepository(testRoot)
    expect(emptyList())
  }

  @Test
  fun `test one above and several under project`(): Unit = with(context) {
    initRepository(testRoot)
    initRepository(projectRoot)
    val roots = createVcsRoots("community", "contrib")
    expect(roots + projectRoot)
  }

  @Test
  fun `test unrelated root should not be detected`(): Unit = with(context) {
    initRepository(VfsTestUtil.createDir(testRoot, "another"))
    expect(emptyList())
  }

  @Test
  fun `test linked source root alone should be detected`(): Unit = with(context) {
    val linkedRoot = VfsTestUtil.createDir(testRoot, "linked_root")
    initRepository(linkedRoot)
    PsiTestUtil.addContentRoot(rootModule, linkedRoot)
    expect(linkedRoot)
  }

  @Test
  fun `test linked source root and project root should be detected`(): Unit = with(context) {
    val linkedRoot = VfsTestUtil.createDir(testRoot, "linked_root")
    initRepository(linkedRoot)
    PsiTestUtil.addContentRoot(rootModule, linkedRoot)

    initRepository(projectRoot)

    expect(listOf(linkedRoot, projectRoot))
  }

  @Test
  fun `test two nested roots`(): Unit = with(context) {
    val roots = createVcsRoots("community", "content_root/subroot")
    PsiTestUtil.addContentRoot(rootModule, projectRoot.findChild("content_root")!!)

    expect(roots)
  }

  @Test
  fun `test dont scan deeper than2LevelsBelowAContentRoot`(@TestDisposable disposable: Disposable): Unit = with(context) {
    Registry.get("vcs.root.detector.folder.depth").setValue(2, disposable)

    val roots = createVcsRoots("community", "content_root/lev1", "content_root2/lev1/lev2/lev3", registerContentRoot = false)
    PsiTestUtil.addContentRoot(rootModule, projectRoot.findChild("community")!!)
    PsiTestUtil.addContentRoot(rootModule, projectRoot.findChild("content_root")!!)
    PsiTestUtil.addContentRoot(rootModule, projectRoot.findChild("content_root2")!!)

    expect(roots.subList(0, 2))
  }

  @Test
  fun `test dont scan excluded dirs 1`(): Unit = with(context) {
    val roots = createVcsRoots("community", "excluded/lev1", registerContentRoot = false)
    PsiTestUtil.addContentRoot(rootModule, projectRoot)
    expect(roots)
  }

  @Test
  fun `test dont scan excluded dirs 2`(): Unit = with(context) {
    val roots = createVcsRoots("community", "excluded/lev1", registerContentRoot = false)

    PsiTestUtil.addContentRoot(rootModule, projectRoot)
    val excludedFolder = projectRoot.findChild("excluded")!!
    ModuleRootModificationUtil.updateExcludedFolders(rootModule, projectRoot,
                                                     emptyList(), listOf(excludedFolder.url))

    expect(roots[0])
  }

  @Test
  fun `test dont scan excluded dirs 3`(): Unit = with(context) {
    val roots = createVcsRoots("community", "excluded/lev1")

    PsiTestUtil.addContentRoot(rootModule, projectRoot)
    val excludedFolder = projectRoot.findChild("excluded")!!
    ModuleRootModificationUtil.updateExcludedFolders(rootModule, projectRoot,
                                                     emptyList(), listOf(excludedFolder.url))

    expect(roots)
  }

  @Test
  fun `test scan inner content roots 1`(): Unit = with(context) {
    val roots = createVcsRoots("excluded/lev1", "excluded/lev2")
    expect(roots)
  }

  @Test
  fun `test scan inner content roots 2`(): Unit = with(context) {
    val roots = createVcsRoots("excluded/lev1", "excluded/lev2")
    PsiTestUtil.addContentRoot(rootModule, projectRoot)
    expect(roots)
  }

  @Test
  fun `test scan inner content roots 3`(): Unit = with(context) {
    val roots = createVcsRoots("excluded/lev1", "excluded/lev2", "excluded/lev2/innter/root")
    expect(roots)
  }

  @Test
  fun `test scan inner content roots 4`(): Unit = with(context) {
    val roots = createVcsRoots("excluded/lev1", "excluded/lev2", "excluded/lev2/innter/root", registerContentRoot = false)
    PsiTestUtil.addContentRoot(rootModule, projectRoot)
    expect(roots)
  }

  @Test
  fun `test dont scan inside vendor folder`(): Unit = with(context) {
    initRepository(projectRoot)
    createVcsRoots("vendor", "vendor/child/child")

    expect(projectRoot)
  }

  // IJPL-172487
  @Test
  fun `test root referenced via child symlink should not be duplicated`(): Unit = with(context) {
    initRepository(projectRoot)

    // Created layout:
    // project/
    // -child/
    // --test
    // --root-symlink -> project
    val targetDir = projectNioRoot.createDirectory("child")
    targetDir.createFile("test")
    targetDir.resolve("root-symlink").createSymbolicLinkPointingTo(projectNioRoot)

    VfsTestUtil.syncRefresh()

    PsiTestUtil.addContentRoot(rootModule, projectRoot)

    expect(projectRoot)
  }

  // IJPL-181017
  @Test
  fun `test root has symlink parent`(): Unit = with(context) {
    val symlink = projectNioRoot.resolve("symlink")
    val projectSibling = testNioRoot.createDirectory("project-sibling")
    symlink.createSymbolicLinkPointingTo(projectSibling)
    VfsTestUtil.syncRefresh()

    val vcsRoot = createVcsRoots("symlink/repo-root")
    // Expected `project/symlink/repo-root` which is not a canonical path `project-sibling/repo-root`
    expect(vcsRoot)
  }

  @Test
  fun `test multiple roots under symlink`(): Unit = with(context) {
    val symlink = projectNioRoot.resolve("symlink")
    val projectSibling = testNioRoot.createDirectory("project-sibling")
    symlink.createSymbolicLinkPointingTo(projectSibling)
    VfsTestUtil.syncRefresh()

    // Created layout:
    // project/
    // -symlink -> project-sibling
    // project-sibling/
    // -root1
    // -root2
    // -root3
    val roots = createVcsRoots("symlink/root1", "symlink/root2", "symlink/root3")
    expect(roots)
  }

  @Test
  fun `test multiple roots with symlink target outside project`(): Unit = with(context) {
    initRepository(projectRoot)

    val symlink = projectNioRoot.resolve("symlink")
    val projectSibling = testNioRoot.createDirectory("project-sibling")
    symlink.createSymbolicLinkPointingTo(projectSibling)
    VfsTestUtil.syncRefresh()

    val vcsRoot = createVcsRoots("symlink/repo-root")
    expect(vcsRoot + projectRoot)
  }

  // Combined scenario for IJPL-172487 and IJPL-181017
  @Test
  fun `test symlinks under symlinks`(): Unit = with(context) {
    val symlink = projectNioRoot.resolve("symlink")
    val projectSibling = testNioRoot.createDirectory("project-sibling")
    symlink.createSymbolicLinkPointingTo(projectSibling)
    VfsTestUtil.syncRefresh()

    val vcsRoot = createVcsRoots("symlink/repo-root")

    // Created layout:
    // project/
    // -symlink -> project-sibling/
    // project-sibling/
    // -repo-root
    // --test
    // --sublink -> repo-root
    val repoRoot = symlink.resolve("repo-root")
    repoRoot.createFile("test")
    val linkToRepo = repoRoot.resolve("sublink")
    linkToRepo.createSymbolicLinkPointingTo(repoRoot)

    VfsTestUtil.syncRefresh()

    // Expected only `project/symlink/repo-root`
    expect(vcsRoot)
  }

  @Test
  fun `test cached roots follow a change of the directory mappings`(): Unit = with(context) {
    // Both checkouts exist before the change, so no VCS directory appears or goes away, as when a Unity package moves.
    val oldCheckout = VfsTestUtil.createDir(testRoot, "old_checkout").also(::initRepository)
    val newCheckout = VfsTestUtil.createDir(testRoot, "new_checkout").also(::initRepository)
    PsiTestUtil.addContentRoot(rootModule, oldCheckout)
    val detector = project.service<VcsRootDetector>()
    assertThat(detector.detect().map { it.path }).containsExactly(oldCheckout)

    PsiTestUtil.removeContentEntry(rootModule, oldCheckout)
    PsiTestUtil.addContentRoot(rootModule, newCheckout)
    project.messageBus.syncPublisher(ProjectLevelVcsManager.VCS_CONFIGURATION_CHANGED).directoryMappingChanged()

    assertThat(detector.getOrDetect().map { it.path }).containsExactly(newCheckout)
  }

  private fun VcsRootTestContext.createVcsRoots(vararg relativePaths: String, registerContentRoot: Boolean = true): List<VirtualFile> {
    return createVcsRoots(listOf(*relativePaths), registerContentRoot)
  }

  private fun VcsRootTestContext.createVcsRoots(relativePaths: Collection<String>, registerContentRoot: Boolean = true): List<VirtualFile> {
    val projectDir = projectRoot
    return relativePaths.map {
      val childDir = VfsTestUtil.createDir(projectDir, it)
      initRepository(childDir)
      if (registerContentRoot) {
        PsiTestUtil.addContentRoot(rootModule, childDir)
      }
      childDir
    }
  }

  private fun VcsRootTestContext.expect(vararg expectedRoots: VirtualFile) = expect(listOf(*expectedRoots))

  private fun VcsRootTestContext.expect(expectedRoots: Collection<VirtualFile>) {
    val detectedRoots = project.service<VcsRootDetector>().detect().map { it.path }
    assertThat(detectedRoots).containsExactlyInAnyOrderElementsOf(expectedRoots)
  }
}

private fun initRepository(virtualFile: VirtualFile): VirtualFile {
  return VfsTestUtil.createDir(virtualFile, DOT_MOCK)
}
