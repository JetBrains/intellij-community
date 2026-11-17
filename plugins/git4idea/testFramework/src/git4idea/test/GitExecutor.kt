// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("GitExecutor")
package git4idea.test

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vcs.Executor.append
import com.intellij.openapi.vcs.Executor.cd
import com.intellij.openapi.vcs.Executor.childNio
import com.intellij.openapi.vcs.Executor.ourCurrentDir
import com.intellij.openapi.vcs.Executor.overwrite
import com.intellij.openapi.vcs.Executor.splitCommandInParameters
import com.intellij.openapi.vcs.Executor.touch
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.testFramework.vcs.ExecutableHelper
import com.intellij.util.io.delete
import com.intellij.vcs.log.util.VcsLogUtil
import git4idea.commands.Git
import git4idea.commands.GitBinaryHandler
import git4idea.commands.GitLineHandler
import git4idea.commands.getGitCommandInstance
import git4idea.config.GitExecutableDetector
import git4idea.repo.GitRepository
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.readText
import kotlin.test.assertNotNull

fun gitExecutable() = gitExecutable(eelApi = null)
fun gitExecutable(eelApi: EelApi?): String {
  if (GitExecutorHolder.PathHolder.CACHED_TARGET != eelApi || GitExecutorHolder.PathHolder.GIT_EXECUTABLE == null) {
    val pathToGit = if (eelApi != null) {
      GitExecutableDetector().getExecutable(null, eelApi.userInfo.home.asNioPath(), true)
    }
    else ExecutableHelper.findGitExecutable()
    GitExecutorHolder.PathHolder.GIT_EXECUTABLE = assertNotNull(pathToGit)
    GitExecutorHolder.PathHolder.CACHED_TARGET = eelApi
  }
  return assertNotNull(GitExecutorHolder.PathHolder.GIT_EXECUTABLE)
}

@JvmOverloads
fun GitRepository.git(command: String, ignoreNonZeroExitCode: Boolean = false) = cd { git(project, command, ignoreNonZeroExitCode) }

fun GitPlatformTest.git(command: String, ignoreNonZeroExitCode: Boolean = false) = git(project, command, ignoreNonZeroExitCode)

@JvmOverloads
fun git(project: Project?, command: String, ignoreNonZeroExitCode: Boolean = false): String {
  val workingDir = ourCurrentDir()
  val split = splitCommandInParameters(command)
  val handler = GitLineHandler(project, workingDir, getGitCommandInstance(split[0]))
  handler.addParameters(split.subList(1, split.size))

  val result = Git.getInstance().runCommand(handler)
  if (result.exitCode != 0 && !ignoreNonZeroExitCode) {
    throw IllegalStateException("Command [$command] failed with exit code ${result.exitCode}\n${result.output}\n${result.errorOutput}")
  }
  return result.errorOutputAsJoinedString + result.outputAsJoinedString
}

fun GitRepository.gitAsBytes(command: String): ByteArray {
  cd(this)
  return gitAsBytes(project, command)
}
fun gitAsBytes(project: Project, command: String): ByteArray {
  val workingDir = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(ourCurrentDir())!!
  val split = splitCommandInParameters(command)
  val handler = GitBinaryHandler(project, workingDir, getGitCommandInstance(split[0]))
  handler.addParameters(split.subList(1, split.size))
  return handler.run()
}

fun cd(repository: GitRepository) = cd(repository.root.toNioPath())

@JvmOverloads
fun GitRepository.add(path: String = ".") = cd { add(project, path) }

fun GitPlatformTest.add(path: String = ".") = add(project, path)

fun GitPlatformTestContext.add(path: String = ".") = add(project, path)

private fun add(project: Project, path: String = ".") = git(project, "add --verbose $path")

fun GitRepository.addCommit(message: String) = cd { addCommit(project, message) }
fun GitPlatformTest.addCommit(message: String) = addCommit(project, message)
fun GitPlatformTestContext.addCommit(message: String) = addCommit(project, message)
private fun addCommit(project: Project, message: String): String {
  add(project)
  return commit(project, message)
}

fun GitRepository.deleteBranch(name: String) = cd { deleteBranch(project, name) }
private fun deleteBranch(project: Project, name: String) = git(project, "branch -D $name")

fun GitRepository.branch(name: String) = cd { branch(project, name) }
fun GitPlatformTest.branch(name: String) = branch(project, name)
private fun branch(project: Project, name: String) = git(project, "branch $name")

fun GitRepository.checkout(vararg params: String) = cd { checkout(project, *params) }
fun GitPlatformTest.checkout(vararg params: String) = checkout(project, *params)
fun GitPlatformTestContext.checkout(vararg params: String) = checkout(project, *params)
private fun checkout(project: Project, vararg params: String) = git(project, "checkout ${params.joinToString(" ")}")

fun GitRepository.checkoutNew(branchName: String, startPoint: String = "") = cd { checkoutNew(project, branchName, startPoint) }

private fun checkoutNew(project: Project, branchName: String, startPoint: String): String {
  return git(project, "checkout -b $branchName $startPoint")
}

fun GitRepository.commit(message: String) = cd { commit(project, message) }
fun GitPlatformTest.commit(message: String) = commit(project, message)
fun GitPlatformTestContext.commit(message: String) = commit(project, message)
private fun commit(project: Project, message: String): String {
  git(project, "commit -m '$message'")
  return last(project)
}

@JvmOverloads
fun GitRepository.tac(file: String, content: String = "content" + Math.random()) = cd { tac(project, file, content) }

fun GitPlatformTest.tac(file: String, content: String = "content" + Math.random()) = tac(project, file, content)
fun GitPlatformTestContext.tac(file: String, content: String = "content" + Math.random()): String {
  touch(file, content)
  return addCommit(project, "Touched $file")
}
fun tac(project: Project, file: String, content: String): String {
  touch(file, content)
  return addCommit(project, "Touched $file")
}

fun GitRepository.tacp(file: String) = cd { tacp(project, file) }
fun GitPlatformTest.tacp(file: String) = tacp(project, file)
fun GitPlatformTestContext.tacp(file: String) = tacp(project, file)
private fun tacp(project: Project, file: String): String {
  touch(file)
  addCommit(project, "Touched $file")
  return git(project, "push")
}

fun GitRepository.appendAndCommit(file: String, additionalContent: String) = cd { appendAndCommit(project, file, additionalContent) }
private fun appendAndCommit(project: Project, file: String, additionalContent: String): String {
  append(file, additionalContent)
  add(project, file)
  return commit(project, "Add more content")
}

fun GitRepository.modify(file: String): String = cd { modify(project, file) }
fun GitPlatformTest.modify(file: String): String = modify(project, file)
fun GitPlatformTestContext.modify(file: String): String = modify(project, file)
fun modify(project: Project, file: String): String {
  overwrite(file, "content" + Math.random())
  return addCommit(project, "modified $file")
}

fun GitRepository.last() = cd { last(project) }
fun GitPlatformTest.last() = last(project)
fun GitPlatformTestContext.last() = last(project)
fun last(project: Project) = git(project, "log -1 --pretty=%H")

fun GitRepository.getHash(depth: Int) = cd { getHash(project, depth) }
fun GitPlatformTest.getHash(depth: Int) = getHash(project, depth)
fun GitPlatformTestContext.getHash(depth: Int) = getHash(project, depth)
private fun getHash(project: Project, depth: Int) = git(project, "log -1 --skip=$depth --pretty=%H")

fun GitRepository.lastMessage() = cd { lastMessage(project) }
fun GitPlatformTest.lastMessage() = lastMessage(project)
fun GitPlatformTestContext.lastMessage() = lastMessage(project)
private fun lastMessage(project: Project) = message(project, "HEAD")

fun GitRepository.lastAuthorTime() = cd { lastAuthorTime(project) }
fun GitPlatformTest.lastAuthorTime() = lastAuthorTime(project)
private fun lastAuthorTime(project: Project) = git(project, "log -1 --pretty=%at")

fun GitRepository.message(revision: String) = cd { message(project, revision)}
private fun message(project: Project, revision: String) =
  git(project, "log $revision --no-walk --pretty=${getPrettyFormatTagForFullCommitMessage(project)}")

fun GitRepository.log(vararg params: String) = cd { log(project, *params) }
fun GitPlatformTest.log(vararg params: String) = log(project, *params)
private fun log(project: Project, vararg params: String) = git(project, "log " + StringUtil.join(params, " "))

fun GitRepository.mv(fromPath: String, toPath: String) = cd { mv(project, fromPath, toPath) }
fun GitPlatformTest.mv(fromPath: String, toPath: String) = mv(project, fromPath, toPath)
fun GitPlatformTestContext.mv(fromPath: String, toPath: String) = mv(project, fromPath, toPath)
private fun mv(project: Project, fromPath: String, toPath: String) = git(project, "mv $fromPath $toPath")

fun GitRepository.mv(from: Path, to: Path) {
  val rootPath = root.toNioPath()
  mv(rootPath.relativize(from).invariantSeparatorsPathString, rootPath.relativize(to).invariantSeparatorsPathString)
}

fun GitRepository.mv(from: File, to: File) {
  mv(from.toPath(), to.toPath())
}

private const val DefaultInitBranch = "master"
fun GitPlatformTest.gitInit(vararg params: String, initialBranch: String = DefaultInitBranch) =
  gitInit(project, *params, initialBranch =  initialBranch)
fun gitInit(project: Project?, vararg params: String, initialBranch: String = DefaultInitBranch) =
  git(project, "init --initial-branch=$initialBranch ${params.joinToString(" ")}")

fun GitRepository.prepareConflict(initialBranch: String = "master",
                                  featureBranch: String = "feature",
                                  conflictingFile: String = "c.txt"): String {
  checkout(initialBranch)
  val file = file(conflictingFile)
  file.create("initial\n").addCommit("initial")
  branch(featureBranch)
  val commit = file.append("master\n").addCommit("on_master").hash()
  checkout(featureBranch)
  file.append("feature\n").addCommit("on_feature")
  return commit
}

private fun GitRepository.cd(command: () -> String): String {
  cd(this)
  return command()
}

fun GitRepository.file(fileName: String): TestFile {
  val f = childNio(fileName)
  return TestFile(this, f)
}

private class GitExecutorHolder {
  //using inner class to avoid extra work during class loading of unrelated tests
  object PathHolder {
    var GIT_EXECUTABLE: String? = null
    var CACHED_TARGET: EelApi? = null
  }
}

class TestFile internal constructor(val repo: GitRepository, val file: Path) {
  fun append(content: String): TestFile {
    file.parent?.createDirectories()
    Files.write(file, content.toByteArray(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND)
    return this
  }

  fun write(content: String): TestFile {
    file.parent?.createDirectories()
    Files.write(file, content.toByteArray(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)
    return this
  }

  fun create(content: String = ""): TestFile {
    assertNotExists()
    write(content)
    return this
  }

  fun delete(): TestFile {
    assertTrue(file.exists())
    file.delete()
    return this
  }

  fun assertExists(): TestFile {
    assertTrue(file.exists())
    return this
  }

  fun assertNotExists(): TestFile {
    assertFalse(file.exists())
    return this
  }

  fun add(): TestFile {
    val relativePath = repo.root.toNioPath().toAbsolutePath().normalize()
      .relativize(file.toAbsolutePath().normalize())
      .invariantSeparatorsPathString
    repo.add(relativePath)
    return this
  }

  fun addCommit(message: String): TestFile {
    add()
    repo.commit(message)
    return this
  }

  fun hash() = repo.last()

  fun details() = VcsLogUtil.getDetails(findGitLogProvider(repo.project), repo.root, listOf(hash())).first()!!

  fun exists() = file.exists()

  fun read() = file.readText()

  private fun cat(): String = file.readText()

  fun prepend(content: String): TestFile {
    val previousContent = cat()
    write(content + previousContent)
    return this
  }

  override fun toString(): String {
    return file.toString()
  }
}
