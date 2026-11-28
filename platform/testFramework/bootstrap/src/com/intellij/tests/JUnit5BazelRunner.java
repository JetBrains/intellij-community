// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tests;

import com.intellij.platform.bazel.runfiles.BazelRunfilesManifest;
import org.junit.platform.engine.DiscoverySelector;
import org.junit.platform.engine.Filter;
import org.junit.platform.engine.TestEngine;
import org.junit.platform.engine.discovery.ClassNameFilter;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.discovery.MethodSelector;
import org.junit.platform.engine.discovery.UniqueIdSelector;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.PostDiscoveryFilter;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.stream.Collectors;

import static com.intellij.tests.BazelTestRun.EXIT_CODE_NO_TESTS;
import static com.intellij.tests.BazelTestRun.EXIT_CODE_SUCCESS;
import static com.intellij.tests.BazelTestRun.PARALLEL_EXECUTION_ENABLED_PROPERTY;
import static com.intellij.tests.BazelTestRun.addSelectorsFromJbEnv;
import static com.intellij.tests.BazelTestRun.bazelEnvSelfLocation;
import static com.intellij.tests.BazelTestRun.bazelEnvTestBridgeTestOnly;
import static com.intellij.tests.BazelTestRun.bazelEnvTestTmpDir;
import static com.intellij.tests.BazelTestRun.executeTestPlan;
import static com.intellij.tests.BazelTestRun.generateFiltersFromJbEnv;
import static com.intellij.tests.BazelTestRun.getBazelTestMethodSelectors;
import static com.intellij.tests.BazelTestRun.getClassNameFilter;
import static com.intellij.tests.BazelTestRun.getXmlOutputFile;
import static com.intellij.tests.BazelTestRun.jbEnvIdeSmRun;
import static com.intellij.tests.BazelTestRun.xmlReportBucketingTestsFilteringOut;
import static com.intellij.tests.BazelTestRun.xmlReportShardWithoutTests;

@SuppressWarnings("UseOfSystemOutOrSystemErr")
public final class JUnit5BazelRunner {
  // Allow test target to specify test jar explicitly. Android Studio runs tests from a external targets so SELF_LOCATION can't be used
  private static final String jbEnvTestJar = "JB_TEST_JAR";

  // Test-only escape hatch for runner self-tests: build the real request while ignoring filters inherited from the outer Bazel run.
  private static final String intellijBuildTestRunnerIgnoreInheritedFilters = "intellij.build.test.runner.ignore.inherited.filters";

  // the Jupiter keys of org.junit.jupiter.engine.Constants; the runner does not depend on the Jupiter engine
  private static final String PARALLEL_CONFIG_STRATEGY_PROPERTY = "junit.jupiter.execution.parallel.config.strategy";
  private static final String PARALLEL_CONFIG_FIXED_PARALLELISM_PROPERTY = "junit.jupiter.execution.parallel.config.fixed.parallelism";

  private static final String intellijBuildTestGroups = "intellij.build.test.groups";
  private static final String intellijBuildTestGroupRoots = "test.group.roots";
  private static final String commonTestGroupsResourceName = "tests/testGroups.properties";

  private static final ClassLoader ourClassLoader = Thread.currentThread().getContextClassLoader();

  private static JUnit5TeamCityRunner.BucketingClassNameFilter bucketingClassNameFilter;
  private static final PostDiscoveryFilter performancePostDiscoveryFilter = new JUnit5TeamCityRunner.PerformancePostDiscoveryFilter();
  private static final PostDiscoveryFilter ignorePostDiscoveryFilter = new JUnit5TeamCityRunner.IgnorePostDiscoveryFilter();
  private static final PostDiscoveryFilter headlessPostDiscoveryFilter = new JUnit5TeamCityRunner.HeadlessPostDiscoveryFilter();
  private static final ShardFilter shardFilter = ShardFilter.create();

  private static JUnit5TeamCityRunner.BucketingClassNameFilter getBucketingClassNameFilter() {
    if (bucketingClassNameFilter == null) {
      bucketingClassNameFilter = new JUnit5TeamCityRunner.BucketingClassNameFilter();
    }
    return bucketingClassNameFilter;
  }

  private static LauncherDiscoveryRequest getDiscoveryRequest() throws Throwable {
    List<? extends DiscoverySelector> bazelTestSelectors = getTestsSelectors(ourClassLoader);
    return createDiscoveryRequest(bazelTestSelectors);
  }

  public static LauncherDiscoveryRequest createDiscoveryRequest(List<? extends DiscoverySelector> bazelTestSelectors) {
    boolean ignoreInheritedFilters = Boolean.getBoolean(intellijBuildTestRunnerIgnoreInheritedFilters);
    LauncherDiscoveryRequestBuilder builder = BazelTestRun.discoveryRequest(bazelTestSelectors);
    if (!ignoreInheritedFilters) {
      builder
        .filters(getTestFilters(bazelTestSelectors))
        .filters(generateFiltersFromJbEnv().toArray(new Filter[0]));
    }

    builder = builder.filters(ignorePostDiscoveryFilter);

    configureParallelExecution(builder);

    return builder.build();
  }

  /**
   * Gives a parallel run its number of threads, when the JVM flags of the target name none. JUnit reads the other
   * parallel settings from the system properties, and the explicit parameters of the request take precedence over them.
   */
  private static void configureParallelExecution(LauncherDiscoveryRequestBuilder builder) {
    if (!Boolean.getBoolean(PARALLEL_EXECUTION_ENABLED_PROPERTY) || "true".equals(System.getenv(jbEnvIdeSmRun))) {
      return;
    }
    if (System.getProperty(PARALLEL_CONFIG_STRATEGY_PROPERTY) != null) {
      return;
    }
    int parallelism = ShardFilter.plannedParallelism();
    System.err.println("Running the test classes in " + parallelism + " parallel threads");
    builder
      .configurationParameter(PARALLEL_CONFIG_STRATEGY_PROPERTY, "fixed")
      .configurationParameter(PARALLEL_CONFIG_FIXED_PARALLELISM_PROPERTY, Integer.toString(parallelism));
  }

  private static List<? extends DiscoverySelector> getTestSelectorsByClassPathRoots(ClassLoader classLoader) throws Throwable {
    Set<Path> classPathRoots = getClassPathRoots(classLoader);
    return getSelectors(classPathRoots);
  }

  private static TestPlan getTestPlan(Launcher launcher) throws Throwable {
    LauncherDiscoveryRequest discoveryRequest = getDiscoveryRequest();
    return launcher.discover(discoveryRequest);
  }

  public static void main(String[] args) {
    BazelTestRun.runMain(JUnit5BazelRunner.class, () -> {
      BazelTestRun.checkEnvironment();

      Path tempDir = BazelTestRun.getBazelTempDir();

      ShardFilter.writeShardStatus();

      // before the sandbox setup and the discovery, so a shard the plan leaves idle costs only the JVM start
      if (shardFilter != null && shardFilter.isIdle()) {
        System.err.println("No tests executed: the shard plan gives this target fewer shards.");
        xmlReportShardWithoutTests(getXmlOutputFile(), shardFilter.getPlanDigest());
        System.exit(EXIT_CODE_SUCCESS);
      }

      BazelTestRun.setUpPaths(tempDir);

      System.out.println("Number of test engines: " + ServiceLoader.load(TestEngine.class).stream().count());

      var xmlOutputFile = getXmlOutputFile();
      var bucketingClassNameFilter = getBucketingClassNameFilter();

      // If bucketing filters out all tests, we emit a minimal JUnit XML with a single testsuite named "Bucketing".
      // See: com.intellij.tests.BazelTestRun.xmlReportBucketingTestsFilteringOut
      Launcher launcher = LauncherFactory.create();
      TestPlan testPlan = getTestPlan(launcher);
      if (!testPlan.containsTests()) {
        if (shardFilter != null && shardFilter.hasExcludedTests()) {
          System.err.println("No tests executed: all tests of this target are in other shards.");
          xmlReportShardWithoutTests(xmlOutputFile, shardFilter.getPlanDigest());
          System.exit(EXIT_CODE_SUCCESS);
        }
        if (!bucketingClassNameFilter.hasExcludedClasses() && !bucketingClassNameFilter.hasIncludedClasses()) {
          //see org.jetbrains.intellij.build.impl.TestingTasksImpl.NO_TESTS_ERROR
          System.err.println("No tests found");
          System.exit(EXIT_CODE_NO_TESTS);
        } else {
          System.err.println("No tests executed: all tests were filtered out by bucketing.");
          // Emit an empty XML with a single testsuite explaining that bucketing filtered out all tests
          //This is emitted only in the scenario where:
          //- The JUnit TestPlan is empty (no tests to run), and
          //- The bucketing post-discovery filter did include/exclude classes
          //  (meaning discovery was successful, but all relevant tests belong to other buckets).
          xmlReportBucketingTestsFilteringOut(xmlOutputFile);
          System.exit(EXIT_CODE_SUCCESS);
        }
      }

      executeTestPlan(launcher, testPlan, xmlOutputFile, shardFilter == null ? null : shardFilter.getPlanDigest());
    });
  }


  private static Filter<?>[] getTestFilters(List<? extends DiscoverySelector> bazelTestSelectors) {
    List<Filter<?>> filters = new ArrayList<>();
    if (isTestGroupsFilterRequested()) {
      try {
        setTestGroupRootsPropertyIfNeeded();
      } catch (IOException e) {
        throw new IllegalStateException("Failed to set test group roots property", e);
      }
      filters.add(new JUnit5TeamCityRunner.CommonTestClassesFilter());
    }
    filters.add(getBucketingClassNameFilter()); // bucketing
    filters.add(performancePostDiscoveryFilter);
    filters.add(headlessPostDiscoveryFilter);
    if (shardFilter != null) {
      filters.add(shardFilter);
    }

    // value of --test_filter, if specified
    // https://bazel.build/reference/test-encyclopedia
    String testFilter = System.getenv(bazelEnvTestBridgeTestOnly);
    if (testFilter == null || testFilter.isBlank()) {
      return filters.toArray(new Filter[0]);
    }

    // If we already have precise selectors (method or uniqueId), don't also apply class name filter
    if (bazelTestSelectors.stream().allMatch(selector -> selector instanceof MethodSelector || selector instanceof UniqueIdSelector)) {
      return filters.toArray(new Filter[0]);
    }

    String[] parts = testFilter.split("#", 2);
    if (parts.length == 2) {
      throw new IllegalStateException("Method filters are not expected in name-based test filter");
    }
    String classNamePart = parts[0];
    ClassNameFilter classNameFilter = getClassNameFilter(classNamePart);

    filters.add(classNameFilter);
    return filters.toArray(new Filter[0]);
  }

  private static boolean isTestGroupsFilterRequested() {
    String testGroups = System.getProperty(intellijBuildTestGroups);
    return testGroups != null && !testGroups.isBlank();
  }

  private static void setTestGroupRootsPropertyIfNeeded() throws IOException {
    String testGroupRoots = System.getProperty(intellijBuildTestGroupRoots);
    if (testGroupRoots != null && !testGroupRoots.isBlank()) {
      return;
    }
    if (testGroupRoots != null) {
      System.clearProperty(intellijBuildTestGroupRoots);
    }

    List<Path> roots = findTestGroupRoots(getContextClassLoader());
    if (!roots.isEmpty()) {
      System.setProperty(intellijBuildTestGroupRoots, roots.stream()
        .map(path -> path.toAbsolutePath().toString())
        .collect(Collectors.joining(File.pathSeparator)));
    }
  }

  private static List<Path> findTestGroupRoots(ClassLoader classLoader) throws IOException {
    LinkedHashSet<Path> roots = new LinkedHashSet<>();
    Enumeration<URL> resources = classLoader.getResources(commonTestGroupsResourceName);
    int extractedResourceIndex = 0;
    Path testGroupRootsDir = getTestGroupRootsTempDir();
    while (resources.hasMoreElements()) {
      URL resource = resources.nextElement();
      Path resourcePath = getFileResourcePath(resource);
      if (resourcePath == null) {
        resourcePath = extractTestGroupsResource(resource, testGroupRootsDir, extractedResourceIndex++);
      }
      roots.add(resourcePath);
    }
    return new ArrayList<>(roots);
  }

  private static ClassLoader getContextClassLoader() {
    ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
    return classLoader != null ? classLoader : ClassLoader.getSystemClassLoader();
  }

  private static Path getFileResourcePath(URL resource) throws IOException {
    if (!"file".equals(resource.getProtocol())) {
      return null;
    }
    try {
      return Path.of(resource.toURI()).toAbsolutePath();
    }
    catch (URISyntaxException e) {
      throw new IOException("Invalid test group resource URL: " + resource, e);
    }
  }

  private static Path extractTestGroupsResource(URL resource, Path testGroupRootsDir, int index) throws IOException {
    Path testGroupsFile = testGroupRootsDir.resolve("testGroups-" + index + ".properties");
    try (var stream = resource.openStream()) {
      Files.copy(stream, testGroupsFile, StandardCopyOption.REPLACE_EXISTING);
    }
    return testGroupsFile.toAbsolutePath();
  }

  private static Path getTestGroupRootsTempDir() throws IOException {
    String tempDir = System.getenv(bazelEnvTestTmpDir);
    Path root = tempDir == null || tempDir.isBlank() ? Files.createTempDirectory("junit5-bazel-test-groups") : Path.of(tempDir);
    Path testGroupRootsDir = root.resolve("test-group-roots");
    Files.createDirectories(testGroupRootsDir);
    return testGroupRootsDir;
  }

  private static List<? extends DiscoverySelector> getTestsSelectors(ClassLoader classLoader) throws Throwable {
    // First, allow IDE-driven rerun-failed via explicit env vars
    List<DiscoverySelector> jbSelectors = new ArrayList<>();
    addSelectorsFromJbEnv(classLoader, jbSelectors);
    if (!jbSelectors.isEmpty()) {
      return jbSelectors;
    }

    // Next, Bazel's TESTBRIDGE_TEST_ONLY method selector (single class#method)
    List<? extends DiscoverySelector> bazelTestClassSelector = getBazelTestMethodSelectors(classLoader);
    if (!bazelTestClassSelector.isEmpty()) {
      return bazelTestClassSelector;
    }

    // Otherwise, discover from classpath roots
    return getTestSelectorsByClassPathRoots(classLoader);
  }

  // bazel-specific

  public static Set<Path> getClassPathRoots(ClassLoader classLoader) throws Throwable {
    // to get relevant jars for the current test target, we do the following:
    // - get the list of all the paths in classpath by getBaseUrls() using reflection
    // - get from this list only those paths that are located next to env.SELF_LOCATION
    // where SELF_LOCATION is the path to the test executable/script and set by Bazel automatically
    List<Path> paths = BazelTestRun.classPathEntries(classLoader);

    String bazelTestJar = System.getenv(jbEnvTestJar);
    if (bazelTestJar != null) {
      return paths.stream()
        .filter(p -> p.toString().endsWith(bazelTestJar))
        .collect(Collectors.toSet());
    }

    // Linux/macOS: SELF_LOCATION points to the test binary inside its materialized
    // runfiles tree, so all target-specific jars share its parent directory.
    String selfLocation = System.getenv(bazelEnvSelfLocation);
    if (selfLocation != null && !selfLocation.isBlank()) {
      Path selfDir = Path.of(selfLocation).toAbsolutePath().getParent();
      return paths.stream()
        .filter(p -> selfDir.equals(p.toAbsolutePath().getParent()))
        .collect(Collectors.toSet());
    }

    // Windows (RUNFILES_MANIFEST_ONLY=1): no materialized runfiles tree,
    // so we have to match by the VIRTUAL parent instead of a REAL one.

    String testBinary = System.getenv("TEST_BINARY");
    String testWorkspace = System.getenv("TEST_WORKSPACE");
    String testBinaryVirtualParent = getTestBinaryVirtualParent(testWorkspace, testBinary);

    // Reverse-map each entry through the runfiles MANIFEST to its VIRTUAL runfiles path
    // (e.g., _main/toolbox/app-starter/app-starter-tests.jar)
    Map<Path, List<String>> realToVirtuals = buildRealToVirtualMap(testBinary, testWorkspace);

    // return the ones that have the same VIRTUAL parent as the test binary
    return paths.stream()
      .filter(p -> {
        List<String> virtuals = realToVirtuals.get(p.toAbsolutePath());
        if (virtuals == null) {
          return false;
        }

        for (String virtual : virtuals) {
          int idx = virtual.lastIndexOf('/');
          String parent = idx > 0 ? virtual.substring(0, idx) : "";

          if (testBinaryVirtualParent.equals(parent)) {
            return true;
          }
        }
        return false;
      })
      .collect(Collectors.toSet());
  }

  private static String getTestBinaryVirtualParent(String testWorkspace, String testBinary) {
    // Normalize so that e.g., TEST_WORKSPACE=_main + TEST_BINARY=../community+/foo/bar.exe
    // collapses to community+/foo/bar.exe (targets in external workspaces).
    Path testBinaryVirtualPath = Path.of(
      testWorkspace,
      testBinary.replace('\\', '/')
    ).normalize();

    Path testBinaryVirtualParentPath = testBinaryVirtualPath.getParent();
    if (testBinaryVirtualParentPath == null) {
      throw new IllegalStateException("Expected TEST_BINARY to have a parent: " + testBinary);
    }

    return testBinaryVirtualParentPath.toString().replace('\\', '/');
  }

  // Each REAL path may appear under multiple VIRTUAL paths in the manifest
  // (e.g. _main/external/community+/foo and community+/foo for a target in the
  // community+ external workspace). Collect all VIRTUAL paths per REAL path so we
  // can match against whichever form the test binary's VIRTUAL path normalizes to.
  private static Map<Path, List<String>> buildRealToVirtualMap(String testBinary, String testWorkspace) {
    BazelRunfilesManifest manifest = new BazelRunfilesManifest();
    if (!manifest.getExists() ||
        testBinary == null || testBinary.isBlank() ||
        testWorkspace == null || testWorkspace.isBlank()) {
      throw new IllegalStateException(
        "Cannot determine test binary directory: " + bazelEnvSelfLocation + " is unset" +
        " and RUNFILES_MANIFEST_FILE/TEST_BINARY/TEST_WORKSPACE are not all set." +
        " Refusing to scan the full manifest-expanded classpath for test discovery.");
    }

    return BazelTestRun.realToVirtualRunfilesPaths(manifest);
  }

  public static List<? extends DiscoverySelector> getSelectors(Set<Path> classPathRoots) {
    List<? extends DiscoverySelector> selectors;
    if (classPathRoots != null) {
      selectors = DiscoverySelectors.selectClasspathRoots(classPathRoots);
    }
    else {
      selectors = Collections.singletonList(DiscoverySelectors.selectPackage(""));
    }

    return selectors;
  }


}
