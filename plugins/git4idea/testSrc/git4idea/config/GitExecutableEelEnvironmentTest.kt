// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.config

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.channels.EelDelicateApi
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.setEelDescriptor
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * The environment where Git runs for a directory and for a project.
 *
 * The test gives a fake environment to the first and the second project. The local project keeps the local environment.
 * The test has no second path root, so it uses fake environments.
 */
@TestApplication
@OptIn(EelDelicateApi::class)
internal class GitExecutableEelEnvironmentTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  @TempDir
  private lateinit var tempDir: Path

  private val firstFixture = projectFixture()
  private val localFixture = projectFixture()
  private val secondFixture = projectFixture()

  private val firstEnvironment = fakeEnvironment("first")
  private val secondEnvironment = fakeEnvironment("second")

  @Test
  fun `the environment of a directory and of a project come from the directory and from the project`() {
    enableEelForAllEnvironments()
    val (first, local, second) = projects()

    assertSame(LocalEelDescriptor, GitEelExecutableDetectionHelper.tryGetEelDescriptorForDirectory(tempDir))
    assertSame(LocalEelDescriptor, GitEelExecutableDetectionHelper.tryGetEelDescriptorForProject(local))
    assertSame(firstEnvironment, GitEelExecutableDetectionHelper.tryGetEelDescriptorForProject(first))
    assertSame(secondEnvironment, GitEelExecutableDetectionHelper.tryGetEelDescriptorForProject(second))
  }

  @Test
  fun `the registry gates apply to the environment of a directory and of a project`() {
    val (_, _, second) = projects()
    setRegistry("git.use.eel.for.local.projects", false)
    setRegistry("git.use.eel.for.wsl.projects", false)
    setRegistry("git.use.eel.for.container.projects", false)

    assertNull(GitEelExecutableDetectionHelper.tryGetEelDescriptorForDirectory(tempDir))
    assertNull(GitEelExecutableDetectionHelper.tryGetEelDescriptorForProject(second))

    setRegistry("git.use.eel.for.container.projects", true)

    assertNull(GitEelExecutableDetectionHelper.tryGetEelDescriptorForDirectory(tempDir))
    assertSame(secondEnvironment, GitEelExecutableDetectionHelper.tryGetEelDescriptorForProject(second))
  }

  @Test
  fun `a directory wins over the project when the executable is chosen`() {
    enableEelForAllEnvironments()
    val (_, _, second) = projects()
    val manager = GitExecutableManager.getInstance()

    val forDirectory = manager.getExecutableForDirectory(second, tempDir)
    val forObsoletePair = manager.getExecutable(second, tempDir)

    assertSame(secondEnvironment, GitEelExecutableDetectionHelper.tryGetEelDescriptorForProject(second))
    assertSame(LocalEelDescriptor, (forDirectory as GitExecutable.Eel).eel.descriptor)
    assertSame(LocalEelDescriptor, (forObsoletePair as GitExecutable.Eel).eel.descriptor)
  }

  @Test
  fun `an absolute Git path names the environment when there is no directory and no real project`() {
    enableEelForAllEnvironments()
    val absolutePath = tempDir.resolve("git").toString()

    val executable = GitExecutableDetector.getGitExecutable(null, absolutePath)

    assertSame(LocalEelDescriptor, (executable as GitExecutable.Eel).eel.descriptor)
    assertEquals(executable, GitExecutableDetector.getGitExecutable(ProjectManager.getInstance().defaultProject, absolutePath))
  }

  @Test
  fun `no project and no directory give equal executables through every entry point`() {
    val defaultProject = ProjectManager.getInstance().defaultProject
    val manager = GitExecutableManager.getInstance()
    for (enabled in listOf(false, true)) {
      setRegistry("git.use.eel.for.local.projects", enabled)
      setRegistry("git.use.eel.for.wsl.projects", enabled)
      setRegistry("git.use.eel.for.container.projects", enabled)
      for (pathToGit in listOf("git", tempDir.resolve("git").toString(), manager.getPathToGit())) {
        val forNull = GitExecutableDetector.getGitExecutable(null, pathToGit)
        assertEquals(forNull, manager.getExecutable(null, pathToGit), "enabled=$enabled, $pathToGit")
        assertEquals(forNull, GitExecutableDetector.getGitExecutable(defaultProject, pathToGit), "enabled=$enabled, $pathToGit")
        assertEquals(forNull, manager.getExecutable(defaultProject, pathToGit), "enabled=$enabled, $pathToGit")
      }
      val local = manager.getLocalExecutable()
      assertEquals(local, manager.getExecutable(null, manager.getPathToGit()), "enabled=$enabled")
      assertEquals(local, manager.getExecutable(defaultProject, manager.getPathToGit()), "enabled=$enabled")
      assertEquals(local, manager.getExecutableForProject(defaultProject), "enabled=$enabled")
      assertEquals(manager.getDetectedLocalExecutable(true), manager.getDetectedExecutableForProject(defaultProject, true),
                   "enabled=$enabled")
    }
  }

  @Test
  fun `the Git path of a project applies only to a directory in the environment of that project`() {
    setRegistry("git.use.eel.for.local.projects", false)
    setRegistry("git.use.eel.for.wsl.projects", false)
    setRegistry("git.use.eel.for.container.projects", false)
    val (_, local, second) = projects()
    val manager = GitExecutableManager.getInstance()
    val projectPath = tempDir.resolve("project-git").toString()
    GitVcsSettings.getInstance(local).pathToGit = projectPath
    GitVcsSettings.getInstance(second).pathToGit = projectPath

    assertEquals(projectPath, manager.getExecutableForDirectory(local, tempDir).exePath)
    assertNotEquals(projectPath, manager.getExecutableForDirectory(second, tempDir).exePath)
  }


  private fun enableEelForAllEnvironments() {
    setRegistry("git.use.eel.for.local.projects", true)
    setRegistry("git.use.eel.for.wsl.projects", true)
    setRegistry("git.use.eel.for.container.projects", true)
  }

  private fun setRegistry(key: String, value: Boolean) {
    Registry.get(key).setValue(value, disposable)
  }

  private fun projects(): Triple<Project, Project, Project> {
    val first = firstFixture.get()
    val local = localFixture.get()
    val second = secondFixture.get()
    first.setEelDescriptor(firstEnvironment)
    second.setEelDescriptor(secondEnvironment)
    return Triple(first, local, second)
  }

  private fun fakeEnvironment(id: String): EelDescriptor = object : EelDescriptor {
    override val name: String = "git-test-environment-$id"
    override val osFamily = LocalEelDescriptor.osFamily
  }
}
