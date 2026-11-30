// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.test

import com.intellij.openapi.util.io.NioFiles
import com.intellij.testFramework.vcs.ExecutableHelper
import org.junit.jupiter.api.extension.ConditionEvaluationResult
import org.junit.jupiter.api.extension.ExecutionCondition
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.ExtensionContext
import java.nio.file.Files

/**
 * Runs a JUnit 5 test only when Git creates new repositories in the `reftable` ref format.
 * Otherwise, JUnit skips the test.
 *
 * Use it for a test that needs reftable repositories and creates them with the default ref format of Git.
 * Such a test does not migrate a repository and does not pass `--ref-format`.
 *
 * The condition runs `git init` in a temporary directory once per test process.
 * It uses the Git of the tests and the environment of the test process, for example `GIT_DEFAULT_REF_FORMAT`.
 * It does not see [TestGitImpl.customEnvironment].
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@ExtendWith(GitDefaultsToReftableCondition::class)
annotation class EnabledIfGitDefaultsToReftable

internal class GitDefaultsToReftableCondition : ExecutionCondition {
  override fun evaluateExecutionCondition(context: ExtensionContext): ConditionEvaluationResult {
    val refFormat = defaultRefFormat
    return if (refFormat == REFTABLE) {
      ConditionEvaluationResult.enabled("Git creates new repositories in the '$REFTABLE' ref format")
    }
    else {
      ConditionEvaluationResult.disabled("Git creates new repositories in the '$refFormat' ref format, not '$REFTABLE'")
    }
  }
}

private const val REFTABLE = "reftable"

private val defaultRefFormat: String by lazy { detectDefaultRefFormat() }

private fun detectDefaultRefFormat(): String {
  val git = ExecutableHelper.findGitExecutable()
  val repository = Files.createTempDirectory("git-default-ref-format")
  try {
    runGit(git, "init", "--quiet", repository.toString())
    return runGit(git, "-C", repository.toString(), "rev-parse", "--show-ref-format")
  }
  finally {
    NioFiles.deleteRecursively(repository)
  }
}

private fun runGit(git: String, vararg args: String): String {
  val process = ProcessBuilder(git, *args).redirectErrorStream(true).start()
  val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
  val exitCode = process.waitFor()
  check(exitCode == 0) { "git ${args.joinToString(" ")} failed with exit code $exitCode: $output" }
  return output
}
