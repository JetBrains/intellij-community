// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.config

import com.intellij.openapi.project.ProjectManager
import com.intellij.platform.eel.fs.getPath
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.testFramework.junit5.eel.params.api.DockerTest
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.platform.testFramework.junit5.eel.params.api.EelType
import com.intellij.platform.testFramework.junit5.eel.params.api.TestApplicationWithEel
import com.intellij.vcs.test.EELS_FOR_VCS_TAG
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedClass
import java.nio.file.Path
import kotlin.io.path.pathString

@TestApplicationWithEel(osesMayNotHaveRemoteEels = [OS.WINDOWS, OS.LINUX, OS.MAC])
@ParameterizedClass
@Tag(EELS_FOR_VCS_TAG)
@DockerTest(mandatory = false)
internal class GitExecutableManagerEelDockerTest(private val eelHolder: EelHolder) {

  private fun assumeRemoteEel() {
    val isRemote = when (eelHolder.type) {
      EelType.Local -> false
      EelType.Docker, EelType.Wsl, EelType.Ssh -> true
    }
    assumeTrue(isRemote)
  }

  @Test
  fun `a missing git executable on a remote Eel target is reported as not installed`() {
    assumeRemoteEel()

    val executable = GitExecutable.Eel(eelHolder.eel, eelHolder.eel.fs.getPath("/usr/bin/nonexistent-git"))

    assertThrows(GitNotInstalledException::class.java) {
      GitExecutableManager.getInstance().identifyVersion(null, executable)
    }
  }

  @Test
  fun `a git executable with no resolved path on a remote Eel target is reported as not installed`() {
    assumeRemoteEel()

    val executable = GitExecutable.Eel(eelHolder.eel, "git")

    assertThrows(GitNotInstalledException::class.java) {
      GitExecutableManager.getInstance().identifyVersion(null, executable)
    }
  }

  @Test
  fun `executable resolution for the default project still detects the Eel target from the directory`() {
    assumeRemoteEel()

    val defaultProject = ProjectManager.getInstance().defaultProject
    val gitDirectory = eelHolder.eel.fs.getPath("/").asNioPath()

    val executable = GitExecutableManager.getInstance().getExecutableForDirectory(defaultProject, gitDirectory)

    assertInstanceOf(GitExecutable.Eel::class.java, executable)
  }

  /**
   * IJPL-263875: a clone resolves Git for the default project and the parent directory of the clone.
   * Git on a remote Eel target cannot start through Eel in a directory of the IDE's own machine,
   * for example WSL Git and a directory on `C:\`.
   */
  @Test
  fun `a remote git executable does not run through Eel in a local directory of the default project`(@TempDir localDirectory: Path) {
    assumeRemoteEel()

    val defaultProject = ProjectManager.getInstance().defaultProject
    val remoteGit = eelHolder.eel.fs.getPath("/usr/bin/git").asNioPath().pathString
    val settings = GitVcsApplicationSettings.getInstance()
    val savedPathToGit = settings.savedPathToGit
    settings.setPathToGit(remoteGit)
    try {
      val executable = GitExecutableManager.getInstance().getExecutable(defaultProject, localDirectory)

      assertFalse(executable is GitExecutable.Eel, "Git must not run through Eel of another machine: $executable")
    }
    finally {
      settings.setPathToGit(savedPathToGit)
    }
  }

  @Test
  fun `a remote git executable runs through Eel in a directory on the same target`() {
    assumeRemoteEel()

    val defaultProject = ProjectManager.getInstance().defaultProject
    val remoteGit = eelHolder.eel.fs.getPath("/usr/bin/git").asNioPath().pathString
    val remoteDirectory = eelHolder.eel.fs.getPath("/").asNioPath()

    val executable = GitExecutableDetector.getGitExecutable(defaultProject, remoteGit, remoteDirectory)

    assertInstanceOf(GitExecutable.Eel::class.java, executable)
  }
}
