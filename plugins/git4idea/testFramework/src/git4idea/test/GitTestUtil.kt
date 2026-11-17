// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("GitTestUtil")

package git4idea.test

import com.intellij.dvcs.push.PushSpec
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.vcs.Executor
import com.intellij.openapi.vcs.Executor.append
import com.intellij.openapi.vcs.Executor.cd
import com.intellij.openapi.vcs.Executor.touch
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.impl.ProjectLevelVcsManagerImpl
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.io.write
import com.intellij.vcs.log.VcsFullCommitDetails
import com.intellij.vcs.log.VcsLogObjectsFactory
import com.intellij.vcs.log.VcsLogProvider
import com.intellij.vcs.log.VcsRef
import com.intellij.vcs.log.VcsUser
import com.intellij.vcs.test.VcsPlatformTestContext
import git4idea.GitRemoteBranch
import git4idea.GitStandardRemoteBranch
import git4idea.GitUtil
import git4idea.GitVcs
import git4idea.config.GitVersionSpecialty
import git4idea.log.GitLogProvider
import git4idea.push.GitPushSource
import git4idea.push.GitPushTarget
import git4idea.repo.GitObjectFormat
import git4idea.repo.GitRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

const val USER_NAME = "John Doe"
const val USER_EMAIL = "John.Doe@example.com"

/**
 * Runs [action] under a thread-bound [ProgressIndicator] so that synchronous bridges that use
 * `runBlockingCancellable` (e.g. [git4idea.isCommitPublishedBlocking]) find an enclosing job/indicator
 * and don't trip the "no ProgressIndicator or Job in this thread" error.
 *
 * In production these code paths always run under an indicator; the helper makes tests behave
 * the same way
 */
@RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
fun <T> runUnderProgress(action: (ProgressIndicator) -> T): T =
  runBlocking { coroutineToIndicator { indicator -> action(indicator) } }

/**
 *
 * Creates file structure for given paths. Path element should be a relative (from project root)
 * path to a file or a directory. All intermediate paths will be created if needed.
 * To create a dir without creating a file pass "dir/" as a parameter.
 *
 * Usage example:
 * `createFileStructure("a.txt", "b.txt", "dir/c.txt", "dir/subdir/d.txt", "anotherdir/");`
 *
 * This will create files a.txt and b.txt in the project dir, create directories dir, dir/subdir and anotherdir,
 * and create file c.txt in dir and d.txt in dir/subdir.
 *
 * Note: use forward slash to denote directories, even if it is backslash that separates dirs in your system.
 *
 * All files are populated with "initial content" string.
 */
fun createFileStructure(rootDir: VirtualFile, vararg paths: String) {
  val parent = rootDir.toNioPath()
  for (path in paths) {
    val file = parent.resolve(path)
    if (path.endsWith('/')) {
      Files.createDirectories(file)
    }
    else {
      file.write("initial_content_in_{$path}")
    }
  }
  rootDir.refresh(false, true)
}

/**
 * Creates a Git repository in [repoRoot] with the hash algorithm [objectFormat].
 * When [objectFormat] is `null`, Git uses its default: `GIT_DEFAULT_HASH`, then `init.defaultObjectFormat`, then SHA-1.
 */
fun initRepo(project: Project?, repoRoot: Path, makeInitialCommit: Boolean, objectFormat: GitObjectFormat? = null) {
  Files.createDirectories(repoRoot)
  cd(repoRoot.toString())
  if (objectFormat == null) {
    gitInit(project)
  }
  else {
    gitInit(project, "--object-format=${objectFormat.value}")
  }
  setupDefaultUsername(project)
  setupLocalIgnore(repoRoot)
  if (makeInitialCommit) {
    touch("initial.txt")
    git(project, "add initial.txt")
    git(project, "commit -m initial")
  }
}

fun setupLocalIgnore(repoRoot: Path) {
  repoRoot.resolve(".git/info/exclude").write(".shelf")
}

fun GitPlatformTest.cloneRepo(source: String, destination: String, bare: Boolean) {
  cloneRepo(project, source, destination, bare)
}

fun cloneRepo(project: Project?, source: String, destination: String, bare: Boolean) {
  cd(source)
  // `clone -c` writes the user into the configuration of the clone, so no Git command runs in a bare clone.
  val userConfig = "-c 'user.name=$USER_NAME' -c 'user.email=$USER_EMAIL'"
  val destPath = if (destination.startsWith("/") ||
                     destination.startsWith("\\\\") ||
                     (destination.length > 1 && destination[1] == ':')) {
    Paths.get(destination)
  }
  else {
    Executor.ourCurrentDir().resolve(destination)
  }
  val targetDestination = destPath.asEelPath().toString()
  if (bare) {
    git(project, "clone --bare $userConfig -- . '$targetDestination'")
  }
  else {
    git(project, "clone $userConfig -- . '$targetDestination'")
  }
  cd(destPath)
}

fun setupDefaultUsername(project: Project?) {
  setupUsername(project, USER_NAME, USER_EMAIL)
}

fun GitPlatformTest.setupDefaultUsername() {
  setupDefaultUsername(project)
}

fun VcsPlatformTestContext.setupDefaultUsername() {
  setupDefaultUsername(project)
}

fun setupUsername(project: Project?, name: String, email: String) {
  assertFalse("Can not set empty user name ", name.isEmpty())
  assertFalse("Can not set empty user email ", email.isEmpty())
  git(project, "config user.name '$name'")
  git(project, "config user.email '$email'")
}

private fun disableGitGc(project: Project) {
  git(project, "config gc.auto 0")
}

/**
 * Makes Git ignore the system, the global and the environment configuration of the machine which runs the test.
 * Git then reads the configuration of the repository only.
 *
 * Call it before the test creates a repository, because [gitInit] also reads the configuration.
 * The test infrastructure restores the normal behaviour during tear down.
 */
fun GitPlatformTestContext.isolateGitConfig() {
  // Git reads the global configuration from $HOME/.gitconfig and from $XDG_CONFIG_HOME/git/config.
  // An empty directory for both makes the global configuration empty.
  val configHome = Files.createDirectories(testNioRoot.resolve("gitConfigHome"))
  val emptyConfigHome = configHome.asEelPath().toString()
  // $GIT_CONFIG_GLOBAL overrides $HOME, so the test must set it too. The file does not exist, which makes the global
  // configuration empty. It also keeps a `git config --global` call of the test away from the real home directory.
  val absentGlobalConfig = configHome.resolve("absent-global-config").asEelPath().toString()
  git.customEnvironment = mapOf(
    "GIT_CONFIG_NOSYSTEM" to "1",
    "HOME" to emptyConfigHome,
    "XDG_CONFIG_HOME" to emptyConfigHome,
    "GIT_CONFIG_GLOBAL" to absentGlobalConfig,
    // $GIT_CONFIG_COUNT and $GIT_CONFIG_PARAMETERS hold the environment configuration. Git applies it after the
    // configuration of the repository, and neither $GIT_CONFIG_NOSYSTEM nor $HOME hides it.
    "GIT_CONFIG_COUNT" to "0",
    "GIT_CONFIG_PARAMETERS" to "",
  )
}

/**
 * Creates a Git repository in the given root directory;
 * registers it in the Settings;
 * return the [GitRepository] object for this newly created repository.
 */
@JvmOverloads
fun createRepository(project: Project, root: String, makeInitialCommit: Boolean = true) = createRepository(project, Paths.get(root), makeInitialCommit)

fun createRepository(project: Project, root: Path, makeInitialCommit: Boolean, objectFormat: GitObjectFormat? = null): GitRepository {
  initRepo(project, root, makeInitialCommit, objectFormat)
  VirtualFileManager.getInstance().refreshAndFindFileByNioPath(root.resolve(GitUtil.DOT_GIT))!!
  return registerRepo(project, root)
}

fun VcsPlatformTestContext.createRepository(project: Project, root: Path, makeInitialCommit: Boolean): GitRepository {
  initRepo(project, root, makeInitialCommit)
  VirtualFileManager.getInstance().refreshAndFindFileByNioPath(root.resolve(GitUtil.DOT_GIT))!!
  return registerRepo(project, root)
}

fun GitRepository.createSubRepository(name: String, addToGitIgnore: Boolean = true): GitRepository {
  val childRoot = this.root.toNioPath().resolve(name)
  Files.createDirectories(childRoot)
  val repo = createRepository(this.project, childRoot, true)
  if (addToGitIgnore) {
    this.tac(".gitignore", name)
  }
  return repo
}

@Suppress("SplitModeApiUsage")
fun registerRepo(project: Project, root: Path): GitRepository {
  Files.createDirectories(root)
  val file = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(root)!!
  VirtualFileManager.getInstance().refreshAndFindFileByNioPath(root.resolve(GitUtil.DOT_GIT))
  val vcsManager = ProjectLevelVcsManager.getInstance(project) as ProjectLevelVcsManagerImpl
  vcsManager.setDirectoryMapping(file.path, GitVcs.NAME)
  assertFalse("There are no VCS roots. Active VCSs: ${vcsManager.allActiveVcss}", vcsManager.allVcsRoots.isEmpty())
  val repository = GitUtil.getRepositoryManager(project).getRepositoryForRoot(file)
  assertThat(repository).describedAs("Couldn't find repository for root $root").isNotNull()
  cd(root)
  disableGitGc(project)
  return repository!!
}

fun assumeSupportedGitVersion(vcs: GitVcs) {
  val version = vcs.version
  assumeTrue("Unsupported Git version: $version", version.isSupported)
}

fun GitPlatformTest.readAllRefs(root: VirtualFile, objectsFactory: VcsLogObjectsFactory): Set<VcsRef> =
  readAllRefs(root, objectsFactory) { git(it) }

fun VcsPlatformTestContext.readAllRefs(root: VirtualFile, objectsFactory: VcsLogObjectsFactory): Set<VcsRef> =
  readAllRefs(root, objectsFactory) { git(it) }

private fun readAllRefs(root: VirtualFile, objectsFactory: VcsLogObjectsFactory, git: (String) -> String): Set<VcsRef> {
  val refs = git("log --branches --tags --no-walk --format=%H%d --decorate=full").lines()
  val result = mutableSetOf<VcsRef>()
  for (ref in refs) {
    result.addAll(RefParser(objectsFactory).parseCommitRefs(ref, root))
  }
  return result
}

fun GitPlatformTest.makeCommit(file: String): String {
  append(file, "some content")
  addCommit("some message")
  return last()
}

fun GitPlatformTestContext.makeCommit(file: String): String {
  append(file, "some content")
  addCommit("some message")
  return last()
}

fun GitPlatformTest.makeCommit(author: VcsUser, file: String): String {
  setupUsername(project, author.name, author.email)
  val commit = modify(file)
  setupDefaultUsername(project)
  return commit
}

fun GitPlatformTestContext.makeCommit(author: VcsUser, file: String): String {
  setupUsername(project, author.name, author.email)
  val commit = modify(file)
  setupDefaultUsername(project)
  return commit
}

fun findGitLogProvider(project: Project): GitLogProvider {
  val providers = VcsLogProvider.LOG_PROVIDER_EP.getExtensionList(project)
    .filter { provider -> provider.supportedVcs == GitVcs.getKey() }
  assertEquals("Incorrect number of GitLogProviders", 1, providers.size)
  return providers[0] as GitLogProvider
}

fun makePushSpec(repository: GitRepository, from: String, to: String, canChangeUpstream: Boolean = false): PushSpec<GitPushSource, GitPushTarget> {
  val source = repository.branches.findLocalBranch(from)!!
  var target: GitRemoteBranch? = repository.branches.findBranchByName(to) as GitRemoteBranch?
  val newBranch: Boolean
  if (target == null) {
    val firstSlash = to.indexOf('/')
    val remote = GitUtil.findRemoteByName(repository, to.substring(0, firstSlash))!!
    target = GitStandardRemoteBranch(remote, to.substring(firstSlash + 1))
    newBranch = true
  }
  else {
    newBranch = false
  }
  val pushTarget = GitPushTarget(target, newBranch)
  if (canChangeUpstream) {
    pushTarget.shouldSetNewUpstream(true)
  }
  return PushSpec(GitPushSource.create(source), pushTarget)
}

fun GitRepository.resolveConflicts() {
  cd(this)
  this.git("add -u .")
}

fun getPrettyFormatTagForFullCommitMessage(project: Project): String {
  return if (GitVersionSpecialty.STARTED_USING_RAW_BODY_IN_FORMAT.existsIn(project)) "%B" else "%s%n%n%-b"
}

fun filterChangesByFileName(targetCommit: VcsFullCommitDetails, fileNames: Collection<String>): List<Change> {
  return targetCommit.changes.filter {
    val name = it.beforeRevision?.file?.name ?: it.afterRevision?.file?.name
    name in fileNames
  }
}

/**
 * Loads the project at [projectPath] without a frame, runs [action] on it, then disposes it without saving.
 *
 * This is how the welcome screen runs a version control action on a recent project that is not open: the project is loaded, never opened,
 * and has no frame. Use it to test code that runs on such a project.
 */
suspend fun <T> withLoadedProject(projectPath: Path, action: suspend (Project) -> T): T {
  val projectManager = ProjectManagerEx.getInstanceEx()
  val project = projectManager.loadProjectAsync(projectPath)
  try {
    return action(project)
  }
  finally {
    withContext(Dispatchers.EDT) {
      writeIntentReadAction { projectManager.forceCloseProject(project) }
    }
  }
}
