// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tools.testsPlanRunner

import com.intellij.tests.BazelTestRun
import com.intellij.util.lang.UrlClassLoader
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.junit.platform.engine.DiscoverySelector
import org.junit.platform.engine.Filter
import org.junit.platform.engine.discovery.ClassNameFilter
import org.junit.platform.engine.discovery.DiscoverySelectors.selectClass
import org.junit.platform.engine.discovery.DiscoverySelectors.selectUniqueId
import org.junit.platform.engine.discovery.PackageNameFilter
import org.junit.platform.engine.support.descriptor.MethodSource
import org.junit.platform.launcher.LauncherDiscoveryRequest
import org.junit.platform.launcher.core.LauncherConfig
import org.junit.platform.launcher.core.LauncherFactory
import java.nio.file.Path

private val A = PlanSelectionTest.SampleA::class.java.name
private val B = PlanSelectionTest.SampleB::class.java.name
private val C = PlanSelectionTest.SampleC::class.java.name
private val STATIC_NESTED = PlanSelectionTest.Holder.StaticNested::class.java.name
private val INHERITING = PlanSelectionTest.Inheriting::class.java.name
private const val JAR = "_main/pkg/tests.jar"
private const val PRIVATE_SAMPLE = "com.intellij.tools.testsPlanRunner.PlanSelectionTest\$PrivateSample"

class PlanSelectionTest {
  @Test
  fun `without TEST_TOTAL_SHARDS the run takes every unit and no other class`() {
    val shard = PlanShard.of(plan(3, A to 0, B to 2), null, null)

    assertThat(shard.isSharded).isFalse()
    assertThat(shard.runsUnit(A)).isTrue()
    assertThat(shard.runsUnit(B)).isTrue()
    assertThat(shard.runsUnit("pkg.NoUnit")).isFalse()
  }

  @Test
  fun `a shard runs only its own units`() {
    val shard = PlanShard.of(plan(3, A to 0, B to 2), "3", "2")

    assertThat(shard.runsUnit(A)).isFalse()
    assertThat(shard.runsUnit(B)).isTrue()
    assertThat(shard.runsUnit("pkg.NoUnit")).isFalse()
  }

  @Test
  fun `another shard count than the plan has fails`() {
    assertThatThrownBy { PlanShard.of(plan(3, A to 0), "2", "0") }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageStartingWith("Bazel runs 2 shards, but the test plan has 3. Set `shard_count = 3` of the target")
    assertThatThrownBy { PlanShard.of(plan(3, A to 0), "3", "3") }
      .hasMessage("TEST_SHARD_INDEX is `3`, but a shard index from 0 to 2 is expected")
  }

  @Test
  fun `the roots are the entries of the runfiles tree that the header names exactly`() {
    // a jar of another package with the same base name is no root
    val plan = TestPlanFile(1, setOf("_main/pkg/tests_test_lib.jar", "_main/pkg/b.jar"), mapOf(A to 0))
    val classPath = listOf(Path.of("/r/_main/other/tests_test_lib.jar"), Path.of("/r/_main/pkg/tests_test_lib.jar"),
                           Path.of("/r/_main/pkg/b.jar"))
    val runfiles = RunfilesPaths(Path.of("/r")) { emptyMap() }

    assertThat(PlanSelection.roots(plan, classPath, runfiles))
      .containsExactly(Path.of("/r/_main/pkg/tests_test_lib.jar"), Path.of("/r/_main/pkg/b.jar"))
    assertThatThrownBy { PlanSelection.roots(plan, classPath.take(2), runfiles) }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageStartingWith("The classpath has no jar [_main/pkg/b.jar] of the test plan.")
  }

  @Test
  fun `the roots of a class loader that opened no jar are every jar of the plan`(@TempDir runfilesDir: Path) {
    // no lookup runs in the loader, so the jars need not exist
    val jars = listOf(runfilesDir.resolve(JAR), runfilesDir.resolve("_main/pkg/b.jar"))
    val loader = UrlClassLoader.build().files(jars).get()
    val plan = TestPlanFile(1, setOf(JAR, "_main/pkg/b.jar"), mapOf(A to 0))

    assertThat(BazelTestRun.classPathEntries(loader)).isEmpty()
    assertThat(PlanSelection.roots(plan, BazelTestRun.classPathFiles(loader), RunfilesPaths(runfilesDir) { emptyMap() }))
      .containsExactlyElementsOf(jars.map { it.toAbsolutePath() })
  }

  @Test
  fun `without a runfiles tree the manifest maps the real files of the classpath to the runfiles paths`() {
    // a Windows classpath holds the real files of bazel-out, which the runfiles manifest names
    val real = Path.of("/out/execroot/_main/bazel-out/x64_windows-fastbuild/bin/pkg/tests.jar")
    val other = Path.of("/out/execroot/_main/bazel-out/x64_windows-fastbuild/bin/other/tests.jar")
    val manifest = mapOf(real.toAbsolutePath() to listOf(JAR), other.toAbsolutePath() to listOf("_main/other/tests.jar"))

    assertThat(PlanSelection.roots(plan(1, A to 0), listOf(other, real), RunfilesPaths(null) { manifest })).containsExactly(real)
    assertThatThrownBy { PlanSelection.roots(plan(1, A to 0), listOf(other), RunfilesPaths(null) { manifest }) }
      .hasMessageStartingWith("The classpath has no jar [_main/pkg/tests.jar] of the test plan.")
  }

  @Test
  fun `the units run each test once over the shards, and a nested class with its unit`() {
    val plan = plan(3, A to 1, B to 0, STATIC_NESTED to 2)
    val all = discoverUnits(PlanShard.of(plan, null, null))
    val shards = (0 until 3).map { discoverUnits(PlanShard.of(plan, "3", it.toString())) }

    assertThat(all).containsExactlyInAnyOrder("$A#a", "$A\$Inner#inner", "$B#b", "$B#values", "$STATIC_NESTED#nested")
    assertThat(shards.flatten()).containsExactlyInAnyOrderElementsOf(all)
    assertThat(shards[1]).containsExactlyInAnyOrder("$A#a", "$A\$Inner#inner")
    assertThat(shards[0]).containsExactlyInAnyOrder("$B#b", "$B#values")
    assertThat(shards[2]).containsExactly("$STATIC_NESTED#nested")
  }

  @Test
  fun `a unit without tests gives no test and no failure`() {
    // the plan keeps a class as a unit when its bytes alone do not show that it has no test
    val empty = Empty::class.java.name

    assertThat(discoverUnits(PlanShard.of(plan(1, B to 0, empty to 0), null, null))).containsExactlyInAnyOrder("$B#b", "$B#values")
    assertThat(discoverUnits(PlanShard.of(plan(1, empty to 0), null, null))).isEmpty()
  }

  @Test
  fun `the name and package filters of the run select the units`() {
    val shard = PlanShard.of(plan(1, A to 0, B to 0, STATIC_NESTED to 0), null, null)

    assertThat(discoverUnits(shard, ClassNameFilter.includeClassNamePatterns(".*SampleB"))).containsExactlyInAnyOrder("$B#b", "$B#values")
    assertThat(discoverUnits(shard, testBridgeFilter = A)).containsExactlyInAnyOrder("$A#a", "$A\$Inner#inner")
    assertThat(discoverUnits(shard, PackageNameFilter.includePackageNames("com.intellij.tools"))).hasSize(5)
    assertThat(discoverUnits(shard, PackageNameFilter.excludePackageNames("com.intellij.tools"))).isEmpty()
  }

  @Test
  fun `with explicit selectors and three shards each test runs in exactly one shard`() {
    // SampleC is no unit of the plan, so the hash of its name gives its shard
    val plan = plan(3, A to 1, B to 2)
    val selectors = listOf(selectClass(SampleA::class.java), selectClass(SampleB::class.java), selectClass(SampleC::class.java))
    val shards = (0 until 3).map { index -> discoverExplicit(PlanShard.of(plan, "3", index.toString()), selectors) }

    assertThat(shards.flatten()).containsExactlyInAnyOrderElementsOf(discoverExplicit(PlanShard.of(plan, null, null), selectors))
    assertThat(shards.flatten()).doesNotHaveDuplicates()
    // the nested class goes with its top-level class
    val expected = mapOf(A to 1, B to 2, C to Math.floorMod(C.hashCode(), 3))
    for ((index, tests) in shards.withIndex()) {
      assertThat(tests.map { expected[it.substringBefore('#').substringBefore("\$Inner")] }).allMatch { it == index }
    }
  }

  @Test
  fun `a unique id of a nested test and of an invocation and an inherited method go through the gate once`() {
    val plan = plan(3, A to 1, B to 2, INHERITING to 0)
    val selectors = listOf<DiscoverySelector>(
      selectUniqueId("[engine:junit-jupiter]/[class:$A]/[nested-class:Inner]/[method:inner()]"),
      selectUniqueId("[engine:junit-jupiter]/[class:$B]/[test-template:values(int)]/[test-template-invocation:#2]"),
    ) + BazelTestRun.selectMethodsByName(javaClass.classLoader, INHERITING, "inherited")
    val shards = (0 until 3).map { index -> discoverExplicit(PlanShard.of(plan, "3", index.toString()), selectors) }

    assertThat(shards[0]).containsExactly("$INHERITING#inherited")
    assertThat(shards[1]).containsExactly("$A\$Inner#inner")
    assertThat(shards[2]).containsExactly("$B#values")
  }

  @Test
  fun `a run without tests exits 42 only when no unit name passes the name filters`() {
    val plan = plan(2, A to 0, B to 1)
    val excludeAll = ClassNameFilter.excludeClassNamePatterns(".*")

    assertThat(outcome(plan, PlanShard.of(plan, "2", "0"), excludeAll)).isEqualTo(NoTestOutcome.NO_TESTS)
    assertThat(outcome(plan, PlanShard.of(plan, "2", "0"), PackageNameFilter.excludePackageNames("com.intellij.tools.testsPlanRunner")))
      .isEqualTo(NoTestOutcome.NO_TESTS)
    // the units of this shard pass the name filters, so another filter excluded the tests
    assertThat(outcome(plan, PlanShard.of(plan, "2", "0"))).isEqualTo(NoTestOutcome.FILTERED)
    assertThat(outcome(plan, PlanShard.of(plan, null, null))).isEqualTo(NoTestOutcome.FILTERED)
  }

  @Test
  fun `a name filter of TESTBRIDGE_TEST_ONLY decides between the shards and 42`() {
    val plan = plan(2, A to 0, B to 1)

    assertThat(outcome(plan, PlanShard.of(plan, "2", "1"), testBridgeFilter = A)).isEqualTo(NoTestOutcome.SHARDING)
    assertThat(outcome(plan, PlanShard.of(plan, "2", "0"), testBridgeFilter = A)).isEqualTo(NoTestOutcome.FILTERED)
    assertThat(outcome(plan, PlanShard.of(plan, "2", "0"), testBridgeFilter = "com.example.Other")).isEqualTo(NoTestOutcome.NO_TESTS)
    assertThatThrownBy { outcome(plan, PlanShard.of(plan, "2", "0"), testBridgeFilter = "$A#a") }
      .hasMessage("Method filters are not expected in name-based test filter")
  }

  @Test
  fun `a package filter of TESTBRIDGE_TEST_ONLY selects the classes of the package and of its sub-packages`() {
    val packageFilter = BazelTestRun.getClassNameFilter("com.intellij.tools")
    assertThat(packageFilter.apply(A).included()).isTrue()
    assertThat(packageFilter.apply("com.intellij.toolsX.Other").excluded()).isTrue()
    assertThat(packageFilter.apply("com.intellij.Other").excluded()).isTrue()
    // a class keeps the prefix of its name
    assertThat(BazelTestRun.getClassNameFilter("com.intellij.tools.testsPlanRunner.PlanSel").apply(A).included()).isTrue()
    assertThatThrownBy { BazelTestRun.getClassNameFilter("planSelection") }
      .hasMessage("Class name should start with uppercase letter: planSelection")
  }

  @Test
  fun `an explicit selection that the gate leaves empty is a shard without tests`() {
    val plan = plan(2, A to 1)
    val selection = explicit(plan, PlanShard.of(plan, "2", "0"), listOf(selectClass(SampleA::class.java)))
    assertThat(discover(selection.request)).isEmpty()
    assertThat(selection.outcomeWithoutTests()).isEqualTo(NoTestOutcome.SHARDING)

    val alone = explicit(plan, PlanShard.of(plan, null, null), listOf(selectClass(Empty::class.java)))
    assertThat(discover(alone.request)).isEmpty()
    assertThat(alone.outcomeWithoutTests()).isEqualTo(NoTestOutcome.NO_TESTS)
  }

  @Test
  fun `a unit that cannot load fails the run`() {
    val plan = plan(2, A to 0, "com.example.Missing1" to 0, "com.example.Missing2" to 0, B to 1)

    assertThatThrownBy { discoverUnits(PlanShard.of(plan, "2", "0")) }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageStartingWith("2 units of the test plan cannot load, so their tests cannot run:\ncom.example.Missing1: ")
      .hasMessageContaining("\ncom.example.Missing2: ")
    // a run loads neither a unit of another shard nor a unit that a filter excludes
    assertThat(discoverUnits(PlanShard.of(plan, "2", "1"))).containsExactlyInAnyOrder("$B#b", "$B#values")
    assertThat(discoverUnits(PlanShard.of(plan, "2", "0"), testBridgeFilter = A)).containsExactlyInAnyOrder("$A#a", "$A\$Inner#inner")
  }

  @Test
  fun `a TeamCity bucket count or test groups fail the run`() {
    TestPlanRunner.checkNoTeamCitySelection(null, null)
    TestPlanRunner.checkNoTeamCitySelection("1", "")
    assertThatThrownBy { TestPlanRunner.checkNoTeamCitySelection("2", null) }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageStartingWith("idea.test.runners.count is 2, but TestPlanRunner has no TeamCity bucketing.")
    assertThatThrownBy { TestPlanRunner.checkNoTeamCitySelection(null, "ALL") }
      .hasMessageStartingWith("intellij.build.test.groups is `ALL`, but TestPlanRunner has no test group filter.")
  }

  @Test
  fun `JUnit runs no test of a private class that the plan keeps as a unit`() {
    // the tool keeps a private static nested class with a test as a unit; Jupiter reports it and runs none of its tests
    val plan = plan(1, PRIVATE_SAMPLE to 0)
    assertThat(discover(explicit(plan, PlanShard.of(plan, null, null), listOf(selectClass(PRIVATE_SAMPLE))).request)).isEmpty()
  }

  // the fixture of a private class with a test
  @Suppress("JUnitTestCaseWithNoTests")
  private class PrivateSample {
    @Test
    fun hidden() {
    }
  }

  class SampleA {
    @Test
    fun a() {
    }

    @Nested
    inner class Inner {
      @Test
      fun inner() {
      }
    }
  }

  class SampleB {
    @Test
    fun b() {
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 2, 3])
    fun values(@Suppress("unused") value: Int) {
    }
  }

  class SampleC {
    @Test
    fun c() {
    }
  }

  class Holder {
    class StaticNested {
      @Test
      fun nested() {
      }
    }
  }

  abstract class BaseSample {
    @Test
    fun inherited() {
    }
  }

  class Inheriting : BaseSample()

  class Empty

  private fun plan(shards: Int, vararg units: Pair<String, Int>) = TestPlanFile(shards, setOf(JAR), units.toMap())

  private fun outcome(
    plan: TestPlanFile,
    shard: PlanShard,
    vararg filters: Filter<*>,
    testBridgeFilter: String? = null,
  ): NoTestOutcome {
    return PlanSelection.create(plan, shard, emptyList(), javaClass.classLoader, filters.toList(), testBridgeFilter).outcomeWithoutTests()
  }

  private fun explicit(plan: TestPlanFile, shard: PlanShard, selectors: List<DiscoverySelector>): PlanSelection {
    return PlanSelection.create(plan, shard, selectors, javaClass.classLoader, emptyList(), null)
  }

  private fun discoverExplicit(shard: PlanShard, selectors: List<DiscoverySelector>): List<String> {
    return discover(explicit(shard.plan, shard, selectors).request)
  }

  /** The tests of the units of [shard], as a run without explicit selectors discovers them. */
  private fun discoverUnits(shard: PlanShard, vararg filters: Filter<*>, testBridgeFilter: String? = null): List<String> {
    return discover(PlanSelection.create(shard.plan, shard, emptyList(), javaClass.classLoader, filters.toList(), testBridgeFilter).request)
  }

  private fun discover(request: LauncherDiscoveryRequest): List<String> {
    val launcher = LauncherFactory.create(LauncherConfig.builder().enableLauncherSessionListenerAutoRegistration(false).build())
    val testPlan = launcher.discover(request)
    return testPlan.roots
      .flatMap { testPlan.getDescendants(it) }
      .filter { it.isTest || (it.isContainer && it.source.orElse(null) is MethodSource) }
      .map { (it.source.get() as MethodSource).let { source -> source.className + "#" + source.methodName } }
      .distinct()
  }
}
