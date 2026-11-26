// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.repo

import com.intellij.openapi.vfs.VirtualFileManager
import git4idea.GitUtil
import git4idea.config.GitExecutableManager
import git4idea.config.GitVersionSpecialty
import git4idea.test.GitPlatformTestContext
import git4idea.test.gitInit
import git4idea.test.registerRepo
import git4idea.test.setupDefaultUsername
import git4idea.test.setupLocalIgnore
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.nio.file.Files

/**
 * Creates and registers a repository in the project root with the `reftable` or the `files` ref format.
 *
 * The format does not depend on `GIT_DEFAULT_REF_FORMAT` when Git supports `--ref-format`.
 * The test is skipped for [usingReftable] when Git does not support reftable.
 */
internal fun GitPlatformTestContext.initRepositoryWithRefFormat(usingReftable: Boolean): GitRepository {
  Files.createDirectories(projectNioRoot)
  cd(projectNioRoot)

  val version = GitExecutableManager.getInstance().tryGetVersion(project)
  val supportsReftable = version != null && GitVersionSpecialty.INIT_SUPPORTS_REFTABLE_FORMAT.existsIn(version)

  when {
    usingReftable -> {
      assumeTrue(supportsReftable, "Unsupported git version: $version")
      gitInit(project, "--ref-format=reftable")
    }
    supportsReftable -> gitInit(project, "--ref-format=files")
    else -> gitInit(project)
  }
  setupDefaultUsername()
  setupLocalIgnore(projectNioRoot)

  checkNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(projectNioRoot.resolve(GitUtil.DOT_GIT))) {
    "${GitUtil.DOT_GIT} was not created in $projectPath"
  }
  return registerRepo(project, projectNioRoot)
}
