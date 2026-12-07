// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tools.testsPlanRunner

import com.intellij.platform.bazel.runfiles.BazelRunfiles
import com.intellij.platform.bazel.runfiles.BazelRunfilesManifest
import com.intellij.tests.BazelTestRun
import com.intellij.tests.FailedTestRerun
import com.intellij.tests.JUnit5TeamCityRunner
import com.intellij.tests.ShardFilter
import org.junit.platform.engine.DiscoverySelector
import org.junit.platform.engine.Filter
import org.junit.platform.engine.TestEngine
import org.junit.platform.engine.discovery.ClassNameFilter
import org.junit.platform.engine.discovery.DiscoverySelectors
import org.junit.platform.engine.discovery.MethodSelector
import org.junit.platform.engine.discovery.PackageNameFilter
import org.junit.platform.engine.discovery.UniqueIdSelector
import org.junit.platform.launcher.LauncherDiscoveryRequest
import org.junit.platform.launcher.core.LauncherFactory
import java.nio.file.Path
import java.util.ServiceLoader
import kotlin.system.exitProcess

/**
 * The runner of a `jps_test` with a test plan. The plan names the jars to scan and the shard of each test unit, so
 * a shard loads only its own units.
 *
 * Without an explicit selector, the runner scans the jars of the plan, and the first class name filter lets through
 * only the units of the shard, also in a run without shards. After the discovery, it fails when a unit of the shard
 * cannot load: JUnit skips such a class without a sign. With `JB_TEST_FILTER`, `JB_TEST_UNIQUE_IDS` or `TESTBRIDGE_TEST_ONLY` of the form
 * `Class#method`, the runner resolves the selectors and keeps a test only in the shard of its top-level class.
 * With `JB_TEST_RERUN_FAILED=1`, the runner runs the failed tests once more, see [FailedTestRerun].
 */
object TestPlanRunner {
  /** The runfiles path of the plan file, as `$(rlocationpath)` gives it. */
  const val PLAN_ENV: String = "JB_TEST_PLAN"

  /**
   * The property that `JUnit5TestSessionListener` of the test framework reads. This module does not depend on the test
   * framework, so it repeats the name, and `JUnit5TestSessionListenerTest` checks that the names match. With `true`, the
   * listener does not run the calibration of `Timings` at the start.
   */
  const val LAZY_TIMINGS_CALIBRATION_PROPERTY: String = "intellij.build.test.lazyTimingsCalibration"

  private const val TEST_RUNNERS_COUNT_PROPERTY = "idea.test.runners.count"
  private const val TEST_GROUPS_PROPERTY = "intellij.build.test.groups"
  private const val TEST_JAR_ENV = "JB_TEST_JAR"
  private const val MACRO = "`jps_test` in community/build/tests-options.bzl"

  @JvmStatic
  fun main(args: Array<String>) {
    BazelTestRun.runMain(TestPlanRunner::class.java) { run() }
  }

  private fun run() {
    BazelTestRun.checkEnvironment()
    System.setProperty(LAZY_TIMINGS_CALIBRATION_PROPERTY, "true")
    val tempDir = BazelTestRun.getBazelTempDir()
    ShardFilter.writeShardStatus()

    val planPath = System.getenv(PLAN_ENV)?.takeIf { it.isNotBlank() }
                   ?: error("$PLAN_ENV is not set: this runner runs only a target with a test plan, see $MACRO")
    check(System.getenv(TEST_JAR_ENV) == null) {
      "$TEST_JAR_ENV is set, but the test plan chooses the jars of this runner. Give the jar to the `test_jar` attribute of $MACRO."
    }
    val plan = TestPlanFile.read(BazelRunfiles.resolveRunfilePath(planPath))
    val shard = PlanShard.of(plan, System.getenv("TEST_TOTAL_SHARDS"), System.getenv("TEST_SHARD_INDEX"))
    checkNoTeamCitySelection(System.getProperty(TEST_RUNNERS_COUNT_PROPERTY), System.getProperty(TEST_GROUPS_PROPERTY))

    System.err.println("Test plan $planPath: ${plan.shardOfUnit.size} units in ${plan.shardCount} shards, " +
                       (shard.index?.let { "this JVM runs shard $it" } ?: "this JVM runs every shard"))
    BazelTestRun.setUpPaths(tempDir)
    println("Number of test engines: " + ServiceLoader.load(TestEngine::class.java).stream().count())

    val classLoader = Thread.currentThread().contextClassLoader
    val explicitSelectors = explicitSelectors(classLoader)
    val classPath = BazelTestRun.classPathFiles(classLoader)
    val runfilesPaths = RunfilesPaths.fromEnvironment()
    if (System.getenv(PlanCheck.CHECK_ENV) == "1" && explicitSelectors.isEmpty() && PlanCheck.runsIn(shard)) {
      val checkStart = System.nanoTime()
      val roots = PlanSelection.roots(plan, classPath, runfilesPaths)
      PlanCheck.check(plan, planPath, DiscoverySelectors.selectClasspathRoots(roots), classLoader)
      System.err.println("The plan check took ${(System.nanoTime() - checkStart) / 1_000_000} ms")
    }
    val selection = PlanSelection.create(plan, shard, explicitSelectors, classPath, runfilesPaths, runFilters(),
                                         testBridgeFilter = System.getenv(BazelTestRun.bazelEnvTestBridgeTestOnly))
    val xmlOutputFile = BazelTestRun.getXmlOutputFile()
    val launcher = LauncherFactory.create()
    val discoveryStart = System.nanoTime()
    val testPlan = launcher.discover(selection.request)
    System.err.println("The discovery took ${(System.nanoTime() - discoveryStart) / 1_000_000} ms")
    selection.checkUnitsLoad(classLoader)
    if (!testPlan.containsTests()) {
      val outcome = selection.outcomeWithoutTests()
      System.err.println(outcome.text)
      when (outcome) {
        NoTestOutcome.NO_TESTS -> exitProcess(BazelTestRun.EXIT_CODE_NO_TESTS)
        NoTestOutcome.SHARDING -> BazelTestRun.xmlReportShardWithoutTests(xmlOutputFile)
        NoTestOutcome.FILTERED -> BazelTestRun.xmlReportFilteredOut(xmlOutputFile, outcome.text)
      }
      exitProcess(BazelTestRun.EXIT_CODE_SUCCESS)
    }

    BazelTestRun.executeTestPlan(launcher, testPlan, xmlOutputFile, FailedTestRerun.isEnabled())
  }

  /** The selectors of `JB_TEST_UNIQUE_IDS`, `JB_TEST_FILTER` and `TESTBRIDGE_TEST_ONLY` of the form `Class#method`. */
  private fun explicitSelectors(classLoader: ClassLoader): List<DiscoverySelector> {
    val selectors = ArrayList<DiscoverySelector>()
    BazelTestRun.addSelectorsFromJbEnv(classLoader, selectors)
    if (selectors.isEmpty()) {
      selectors.addAll(BazelTestRun.getBazelTestMethodSelectors(classLoader))
    }
    return selectors
  }

  /**
   * The filters of the run: `JB_TEST_JUNIT5_FILTERS`, and the ignore, performance and headless filters of
   * `JUnit5TeamCityRunner`. The class name filter of `TESTBRIDGE_TEST_ONLY` without `#` follows in [PlanSelection].
   */
  private fun runFilters(): List<Filter<*>> {
    return BazelTestRun.generateFiltersFromJbEnv() + listOf(
      JUnit5TeamCityRunner.PerformancePostDiscoveryFilter(),
      JUnit5TeamCityRunner.HeadlessPostDiscoveryFilter(),
      JUnit5TeamCityRunner.IgnorePostDiscoveryFilter(),
    )
  }

  /**
   * Fails when TeamCity asks for a selection that this runner does not make: the buckets of `idea.test.runners.count`
   * above 1, or the test groups of `intellij.build.test.groups`. Without the check, each bucket would run every test.
   */
  @JvmStatic
  fun checkNoTeamCitySelection(runnersCount: String?, testGroups: String?) {
    check((runnersCount?.toIntOrNull() ?: 1) <= 1) {
      "$TEST_RUNNERS_COUNT_PROPERTY is $runnersCount, but TestPlanRunner has no TeamCity bucketing. " +
      "$MACRO keeps a target with the tag air-integration-ui on JUnit5BazelRunner; give the target that tag, or run it in one bucket."
    }
    check(testGroups.isNullOrBlank()) {
      "$TEST_GROUPS_PROPERTY is `$testGroups`, but TestPlanRunner has no test group filter. " +
      "$MACRO keeps a target with the tag air-integration-ui on JUnit5BazelRunner."
    }
  }
}

/** What a run that found no test reports, and the line that it prints. */
enum class NoTestOutcome(@JvmField val text: String) {
  /** No unit of the plan passes the name filters of the run: exit code 42. */
  NO_TESTS("No tests found"),

  /** Other shards run the units that pass the name filters: the `Sharding` report. */
  SHARDING("No tests executed: all tests of this target are in other shards."),

  /** Units of this run pass the name filters, and the other filters of the run exclude every test of them. */
  FILTERED("No tests executed: the filters of the run exclude every test of the units of this run."),
}

/** The runfiles paths of a classpath entry: under the runfiles tree, or through the runfiles manifest. */
class RunfilesPaths(private val runfilesDir: Path?, private val realToVirtual: () -> Map<Path, List<String>>) {
  private val manifestPaths by lazy(realToVirtual)

  /** The runfiles path of [entry] in the runfiles tree, or `null` when [entry] is not in the tree. */
  fun inTree(entry: Path): String? {
    val dir = runfilesDir ?: return null
    val path = entry.toAbsolutePath().normalize()
    return if (path.startsWith(dir)) dir.relativize(path).toString().replace('\\', '/') else null
  }

  /** The runfiles paths of the real file [entry] in the manifest, as the classpath of Windows has it. */
  fun inManifest(entry: Path): List<String> = manifestPaths[entry.toAbsolutePath()] ?: emptyList()

  companion object {
    /** The runfiles tree of `JAVA_RUNFILES`, and the manifest of `RUNFILES_MANIFEST_FILE`, which only a miss reads. */
    @JvmStatic
    fun fromEnvironment(): RunfilesPaths {
      val runfilesDir = System.getenv("JAVA_RUNFILES")?.takeIf { it.isNotBlank() }?.let { Path.of(it).toAbsolutePath().normalize() }
      return RunfilesPaths(runfilesDir) {
        val manifest = BazelRunfilesManifest()
        if (manifest.exists) BazelTestRun.realToVirtualRunfilesPaths(manifest) else emptyMap()
      }
    }
  }
}

/** The discovery request of a run of a test plan, and the facts that decide the report of a run without tests. */
class PlanSelection private constructor(
  @JvmField val request: LauncherDiscoveryRequest,
  private val plan: TestPlanFile,
  private val shard: PlanShard,
  private val nameFilters: List<ClassNameFilter>,
  private val packageFilters: List<PackageNameFilter>,
  private val gate: ShardGate?,
) {
  /** The units of the whole plan that pass the name filters of the run, sorted. */
  private fun passingUnits(): List<String> = plan.shardOfUnit.keys.sorted().filter { name ->
    nameFilters.all { it.apply(name).included() } && packageFilters.all { it.apply(name.substringBeforeLast('.', "")).included() }
  }

  /** The units of this run that pass the name filters, so the scan loaded each of them. */
  private fun unitsOfThisRun(): List<String> = passingUnits().filter { shard.runsUnit(it) }

  /** The report of a run whose discovery found no test. */
  fun outcomeWithoutTests(): NoTestOutcome {
    if (gate != null) {
      return if (gate.hasExcludedTests()) NoTestOutcome.SHARDING else NoTestOutcome.NO_TESTS
    }
    val passing = passingUnits()
    return when {
      passing.isEmpty() -> NoTestOutcome.NO_TESTS
      passing.none { shard.runsUnit(it) } -> NoTestOutcome.SHARDING
      else -> NoTestOutcome.FILTERED
    }
  }

  /**
   * Fails when a unit of this run cannot load. JUnit catches the error of a class load in the scan and skips the class,
   * so a test class with a missing dependency would not run, and the target would stay green. A run of explicit
   * selectors has no scan, and JUnit reports the error of a selected class itself.
   */
  fun checkUnitsLoad(classLoader: ClassLoader) {
    if (gate != null) {
      return
    }
    val failures = unitsOfThisRun().mapNotNull { unit ->
      try {
        Class.forName(unit, false, classLoader)
        null
      }
      catch (e: LinkageError) {
        "$unit: $e"
      }
      catch (e: ClassNotFoundException) {
        "$unit: $e"
      }
    }
    check(failures.isEmpty()) {
      "${failures.size} units of the test plan cannot load, so JUnit would skip their tests:\n" + failures.joinToString("\n")
    }
  }

  companion object {
    /**
     * The selection of [shard] of [plan]. Without [explicitSelectors], the request scans the entries of [classPath] whose
     * runfiles paths the plan lists. [testBridgeFilter] is the value of `TESTBRIDGE_TEST_ONLY`: without `#`, it filters
     * the classes by the prefix of their names.
     */
    @JvmStatic
    fun create(
      plan: TestPlanFile,
      shard: PlanShard,
      explicitSelectors: List<DiscoverySelector>,
      classPath: List<Path>,
      runfilesPaths: RunfilesPaths,
      runFilters: List<Filter<*>>,
      testBridgeFilter: String?,
    ): PlanSelection {
      val selectors = explicitSelectors.ifEmpty { DiscoverySelectors.selectClasspathRoots(roots(plan, classPath, runfilesPaths)) }
      val nameFilters = ArrayList<ClassNameFilter>()
      val methodSelectors = explicitSelectors.isNotEmpty() && explicitSelectors.all { it is MethodSelector || it is UniqueIdSelector }
      if (!testBridgeFilter.isNullOrBlank() && !methodSelectors) {
        // the refusal of JUnit5BazelRunner: a filter with a method gives method selectors
        check(!testBridgeFilter.contains('#')) { "Method filters are not expected in name-based test filter" }
        nameFilters.add(BazelTestRun.getClassNameFilter(testBridgeFilter))
      }
      runFilters.filterIsInstance<ClassNameFilter>().toCollection(nameFilters)
      val gate = if (explicitSelectors.isEmpty()) null else shard.gate()

      val builder = BazelTestRun.discoveryRequest(selectors)
      if (explicitSelectors.isEmpty()) {
        builder.filters(shard.unitFilter())
      }
      builder.filters(*nameFilters.toTypedArray<Filter<*>>())
      builder.filters(*runFilters.filter { it !is ClassNameFilter }.toTypedArray())
      gate?.let { builder.filters(it) }
      val packageFilters = runFilters.filterIsInstance<PackageNameFilter>()
      return PlanSelection(builder.build(), plan, shard, nameFilters, packageFilters, gate)
    }

    /**
     * The entry of [classPath] of each jar of the plan, by its runfiles path. An entry in the runfiles tree gives its
     * path in the tree. Without a tree, as on Windows, the runfiles manifest gives the runfiles paths of the real file.
     */
    @JvmStatic
    fun roots(plan: TestPlanFile, classPath: List<Path>, runfilesPaths: RunfilesPaths): Set<Path> {
      val inTree = HashMap<String, Path>()
      for (entry in classPath) {
        runfilesPaths.inTree(entry)?.let { inTree.putIfAbsent(it, entry) }
      }
      if (plan.jars.any { it !in inTree }) {
        for (entry in classPath) {
          for (path in runfilesPaths.inManifest(entry)) {
            inTree.putIfAbsent(path, entry)
          }
        }
      }
      val missing = plan.jars.filter { it !in inTree }
      check(missing.isEmpty()) {
        "The classpath has no jar $missing of the test plan. The plan names the jars of the target, so it is stale or of another target."
      }
      return plan.jars.mapTo(LinkedHashSet()) { inTree.getValue(it) }
    }
  }
}
