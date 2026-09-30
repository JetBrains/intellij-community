// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import com.intellij.TestCaseLoader
import com.intellij.util.text.nullize
import org.jetbrains.intellij.build.impl.TestSearchScope

private val OLD_PLATFORM_PREFIX = System.getProperty("idea.platform.prefix")

/**
 * Options available for tests running on TeamCity.
 * If you want to run it locally, see `CommunityRunTestsBuildTarget` or `IdeaUltimateRunTestsBuildTarget`.
 *
 * When running tests locally, specify the necessary options as VM arguments, e.g. `-Dintellij.build.test.groups=COMMUNITY_JAVA_TESTS`
 */
open class TestingOptions {
  companion object {
    const val PERFORMANCE_TESTS_ONLY_FLAG: String = "idea.performance.tests"
    const val TEST_JRE_PROPERTY: String = "intellij.build.test.jre"
    const val REDIRECT_STDOUT_TO_FILE: String = "intellij.build.test.redirectStdoutToFile"
    const val USE_ARCHIVED_COMPILED_CLASSES: String = "intellij.build.test.use.compiled.classes.archives"
    const val JCEF_NATIVE_BUNDLE_PROPERTY: String = "intellij.build.test.jcef.native.bundle"

    /**
     * The system property that marks a test JVM that the build scripts start, for example from `tests.cmd`.
     *
     * The value is `true`. The JVM has the outputs of every module, so the IDE Starter build server keeps the legacy
     * engine there. A nested `bazel build` can also delete the temporary directory, which holds the config, the system
     * and the log directories of the test.
     */
    const val TEST_JVM_OF_BUILD_SCRIPTS_PROPERTY: String = "intellij.build.test.jvm.of.build.scripts"
  }

  /**
   * Semicolon-separated names of test groups tests from which should be executed, by default, all tests will be executed.
   *
   * Test groups are defined in 'testGroups.properties' files, and there is an implicit [ALL_EXCLUDE_DEFINED_GROUP] group
   * for tests which aren't included in any group, and 'ALL' group for all tests.
   */
  var testGroups: String? = System.getProperty("intellij.build.test.groups").nullize(nullizeSpaces = true)

  /**
   * Semicolon-separated patterns for test class names which need to be executed. Wildcard '*' is supported. If this option is specified,
   * [testGroups] will be ignored.
   */
  var testPatterns: String? = System.getProperty("intellij.build.test.patterns").nullize(nullizeSpaces = true)

  /**
   * Semicolon-separated JUnit 5 tag expressions to include; only tests tagged with at least one of these are executed.
   * Supports JUnit Platform tag expressions (e.g. `"slow"`, `"slow;integration"`).
   * If not specified, no tag filtering is applied.
   */
  var testTags: String? = System.getProperty("intellij.build.test.tags").nullize(nullizeSpaces = true)

  /**
   * Semicolon-separated JUnit 5 tag expressions to exclude; tests tagged with any of these are skipped.
   * Supports JUnit Platform tag expressions (e.g. `"slow"`, `"slow;flaky"`).
   * If not specified, no tag exclusion is applied.
   */
  var testExcludedTags: String? = System.getProperty("intellij.build.test.excluded.tags").nullize(nullizeSpaces = true)

  /**
   * Semicolon-separated exact test simple patterns, wildcards are not allowed.
   * Each entry is `FullyQualifiedClassName` or `FullyQualifiedClassName#methodName`.
   * If specified, [testGroups] and [testPatterns] will be ignored.
   */
  var testSimplePatterns: String? = System.getProperty("intellij.build.test.simple.patterns").nullize(nullizeSpaces = true)

  /**
   * Specifies components from which product will be used to run tests, by default, IDEA Ultimate will be used.
   */
  var platformPrefix: String? = System.getProperty("intellij.build.test.platform.prefix", OLD_PLATFORM_PREFIX)

  /**
   * Enables debug for a testing process
   */
  var isDebugEnabled: Boolean = getBooleanProperty("intellij.build.test.debug.enabled")

  /**
   * Specifies the address at which the testing process will listen for connections, by default, 'localhost' will be used.
   */
  var debugHost: String = System.getProperty("intellij.build.test.debug.host", "localhost")

  /**
   * Specifies the port on which the testing process will listen for connections, by default, a random port will be used.
   */
  var debugPort: Int = System.getProperty("intellij.build.test.debug.port")?.toIntOrNull() ?: 0

  /**
   * If `true` to suspend the testing process until a debugger connects to it.
   */
  var isSuspendDebugProcess: Boolean = getBooleanProperty("intellij.build.test.debug.suspend")

  /**
   * Custom JVM memory options (e.g. -Xmx) for the testing process.
   */
  var jvmMemoryOptions: String? = System.getProperty("intellij.build.test.jvm.memory.options")

  /**
   * Specifies a module which classpath will be used to search the test classes by default.
   *
   * If [searchScope] is set to `singleModule`, only tests from the main module are searched.
   */
  var mainModule: String? = System.getProperty("intellij.build.test.main.module").nullize(nullizeSpaces = true)

  /**
   * Abort tests execution if [mainModule] is not specified.
   */
  var validateMainModule: Boolean = System.getProperty("intellij.build.test.main.module.validate")?.toBooleanStrict() ?: false

  /**
   * Specifies the path to a runtime which will be used to run tests.
   * By default `runtimeBuild` from [org.jetbrains.intellij.build.dependencies.DependenciesProperties] will be used.
   * If it is missing, then tests will run under the same runtime which is used to run the build scripts.
   */
  var customRuntimePath: String? = System.getProperty(TEST_JRE_PROPERTY)

  /**
   * Collect tests coverage using [IntelliJ Coverage agent](https://github.com/jetbrains/intellij-coverage)
   */
  var enableCoverage: Boolean = getBooleanProperty("intellij.build.test.coverage.enabled", false)

  /**
   * Specifies a list of semicolon-separated include class patterns for [IntelliJ Coverage agent](https://github.com/jetbrains/intellij-coverage).
   * Required if [enableCoverage] is set to `true`.
   */
  var coveredClassesPatterns: String? = System.getProperty("intellij.build.test.coverage.include.class.patterns")

  /**
   * Specifies a list of semicolon-separated modules names which are used together with their transitive dependencies
   * to determine source and output paths for a Coverage report.
   *
   * If it isn't specified, then [mainModule] is used.
   *
   * Required if [enableCoverage] is set to `true`.
   */
  var coveredModuleNames: String? = System.getProperty("intellij.build.test.coverage.report.modules")

  /**
   * Enables capturing traces with IntelliJ test discovery agent.
   * This agent captures lightweight coverage during your testing session
   * and allows to rerun only corresponding tests for a desired method or class in your project.
   *
   * Also see [enableCoverage].
   */
  var isTestDiscoveryEnabled: Boolean = getBooleanProperty("intellij.build.test.discovery.enabled", false)

  /**
   * Specifies a path to the trace file for IntelliJ test discovery agent.
   */
  var testDiscoveryTraceFilePath: String? = System.getProperty("intellij.build.test.discovery.trace.file")

  /**
   * Specifies a list of semicolon-separated include class patterns for IntelliJ test discovery agent.
   */
  var testDiscoveryIncludePatterns: String? = System.getProperty("intellij.build.test.discovery.include.class.patterns")

  /**
   * Specifies a list of semicolon-separated exclude class patterns for IntelliJ test discovery agent.
   */
  var testDiscoveryExcludePatterns: String? = System.getProperty("intellij.build.test.discovery.exclude.class.patterns")

  /**
   * If `true` causal profiler agent will be attached to the testing process.
   */
  var isEnableCausalProfiling: Boolean = getBooleanProperty("intellij.build.test.enable.causal.profiling", false)

  /**
   * Run only whole classes/packages in forked Runtime
   * Allowed values:
   * * `false`
   * * `class`
   * * `package`
   */
  var isDedicatedTestRuntime: String = System.getProperty("intellij.build.test.dedicated.runtime", "false")

  var isPerformanceTestsOnly: Boolean = getBooleanProperty(PERFORMANCE_TESTS_ONLY_FLAG, false)

  /**
   * When running on TeamCity and this option is `true`, cancel the build (instead of failing it) in case
   * the build problem occurred while preparing for the test run (e.g., if we failed to download
   * the compilation cache for some reason).
   */
  var isCancelBuildOnTestPreparationFailure: Boolean = getBooleanProperty("intellij.build.test.cancel.build.on.preparation.failure", false)

  /**
   * Number of attempts to run tests. Starting from the 2nd attempt, only failed tests are re-run.
   */
  var attemptCount: Int = System.getProperty("intellij.build.test.attempt.count")?.toInt() ?: 1

  /**
   * Number of full test runs. Each run executes all selected tests from scratch.
   */
  var repeatCount: Int = System.getProperty("intellij.build.test.repeat.count")?.toInt() ?: 1

  /**
   * @see [com.intellij.TestCaseLoader.matchesCurrentBucket]
   */
  var bucketsCount: Int = System.getProperty(TestCaseLoader.TEST_RUNNERS_COUNT_FLAG)?.toInt() ?: 1

  /**
   * @see [com.intellij.TestCaseLoader.matchesCurrentBucket]
   */
  var bucketIndex: Int = System.getProperty(TestCaseLoader.TEST_RUNNER_INDEX_FLAG)?.toInt() ?: 0

  /**
   * Whether to use jars instead of directories with classes.
   * Better together with [BuildOptions.INTELLIJ_BUILD_COMPILER_CLASSES_ARCHIVES_UNPACK]
   */
  val useArchivedCompiledClasses: Boolean = getBooleanProperty(USE_ARCHIVED_COMPILED_CLASSES, false)

  /**
   * Test search scope.
   * Allowed values:
   * - `singleModule`
   * - `moduleWithDependencies`
   * By default, tests are searched across module dependencies.
   */
  var searchScope: String = System.getProperty("intellij.build.test.search.scope", TestSearchScope.MODULE_WITH_DEPENDENCIES.serialized)

  /**
   * If `true` then a test process's stdout is redirected to a file,
   * which is then [streamed](https://www.jetbrains.com/help/teamcity/service-messages.html#Writing+the+File+into+the+Build+Log) into the TeamCity build log.
   * The resulting file will be available as a build artifact also.
   * This may be required as a workaround for the blocked TeamCity agent stdout.
   */
  val redirectStdOutToFile: Boolean = getBooleanProperty(REDIRECT_STDOUT_TO_FILE, false)

  /**
   * Downloads the standalone JCEF bundle for the current OS and arch and passes its path to the tests as `jcef.native.bundle.path`.
   * The bundle version comes from `jcefBuild` in `community/build/dependencies/dependencies.properties`.
   * This makes the JCEF tests run on the vanilla JBR that the product ships.
   * An explicit `pass.jcef.native.bundle.path` property wins over the download.
   */
  var downloadJcefNativeBundle: Boolean = getBooleanProperty(JCEF_NATIVE_BUNDLE_PROPERTY, false)

  /**
   * If `true`, the class path of each test process goes to the build log.
   * Otherwise, on TeamCity it goes to a build artifact, and the build log names the artifact.
   */
  val printTestClasspath: Boolean = getBooleanProperty("intellij.build.test.print.classpath", false)
}
