// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.test

import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.Executor.cd
import com.intellij.platform.eel.fs.EelFiles
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.vcs.test.VcsPlatformTestContext
import git4idea.repo.GitRepository
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions


data class ReposTrinity(val projectRepo: GitRepository, val parent: Path, val bro: Path)

/**
 * Writes an executable Git hook into `<gitDir>/hooks/<hookName>`.
 */
fun installHook(gitDir: Path, hookName: String, hookContent: String) {
  val hookFile = gitDir.resolve("hooks/$hookName")
  Files.createDirectories(hookFile.parent)
  EelFiles.writeString(hookFile, hookContent)
  if ("posix" in hookFile.fileSystem.supportedFileAttributeViews()) {
    Files.setPosixFilePermissions(hookFile, PosixFilePermissions.fromString("rwxr-xr-x"))
  }
}

/**
 * Clones the given source repository into a bare parent.git and adds the remote origin.
 */
fun prepareRemoteRepo(
  project: Project,
  testRoot: Path,
  source: GitRepository,
  target: Path = testRoot.resolve("parent.git"),
  remoteName: String = "origin",
): Path {
  val sourceTargetPath = source.root.toNioPath().asEelPath().toString().replace('\\', '/')
  val remoteTargetPath = target.asEelPath().toString().replace('\\', '/')
  cd(testRoot)
  git(project, "clone --bare '$sourceTargetPath' '$remoteTargetPath'")
  cd(source)
  git(project, "remote add $remoteName '$remoteTargetPath'")
  return target
}

/**
 * Creates 3 repositories: a bare "parent" repository, and two clones of it.
 *
 * One of the clones - "bro" - is outside of the project.
 * Another one is inside the project, is registered as a Git root, and is represented by [GitRepository].
 *
 * Parent and bro are created just inside the [testRoot].
 * The main clone is created at [repoRoot], which is assumed to be inside the project.
 */
fun setupRepositories(
  project: Project,
  testRoot: Path,
  repoRoot: String,
  parentName: String,
  broName: String,
): ReposTrinity {
  val parentRepo = createParentRepo(project, testRoot, parentName)
  val broRepo = createBroRepo(project, testRoot, broName, parentRepo)

  val repository = createRepository(project, repoRoot)
  cd(repository)
  val parentTargetPath = parentRepo.asEelPath().toString().replace('\\', '/')
  git(project, "remote add origin '$parentTargetPath'")
  git(project, "push --set-upstream origin master:master")

  cd(broRepo)
  git(project, "pull")

  return ReposTrinity(repository, parentRepo, broRepo)
}

private fun createParentRepo(project: Project, testRoot: Path, parentName: String): Path {
  cd(testRoot)
  gitInit(project, "--bare", "$parentName.git")
  return testRoot.resolve("$parentName.git")
}

fun createBroRepo(project: Project, testRoot: Path, broName: String, parentRepo: Path): Path {
  cd(testRoot)
  git(project, "clone ${parentRepo.fileName} $broName")
  cd(broName)
  setupDefaultUsername(project)
  return testRoot.resolve(broName)
}

fun VcsPlatformTestContext.prepareRemoteRepo(
  source: GitRepository,
  target: Path = testNioRoot.resolve("parent.git"),
  remoteName: String = "origin",
): Path = prepareRemoteRepo(project, testNioRoot, source, target, remoteName)

fun VcsPlatformTestContext.setupRepositories(repoRoot: String, parentName: String, broName: String): ReposTrinity =
  setupRepositories(project, testNioRoot, repoRoot, parentName, broName)

fun VcsPlatformTestContext.createBroRepo(broName: String, parentRepo: Path): Path =
  createBroRepo(project, testNioRoot, broName, parentRepo)
