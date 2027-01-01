// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tests;

import com.intellij.platform.bazel.runfiles.BazelRunfilesManifest;
import com.intellij.tests.bazel.BazelJUnitOutputListener;
import com.intellij.tests.bazel.IjSmTestExecutionListener;
import com.intellij.tests.bazel.TestExecutionOutputDecorator;
import com.intellij.util.ArrayUtil;
import org.junit.platform.commons.support.HierarchyTraversalMode;
import org.junit.platform.commons.support.ReflectionSupport;
import org.junit.platform.engine.DiscoverySelector;
import org.junit.platform.engine.Filter;
import org.junit.platform.engine.FilterResult;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.discovery.ClassNameFilter;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.discovery.MethodSelector;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectMethod;
import static org.junit.platform.launcher.LauncherConstants.CAPTURE_STDERR_PROPERTY_NAME;
import static org.junit.platform.launcher.LauncherConstants.CAPTURE_STDOUT_PROPERTY_NAME;

/**
 * The parts of a JUnit run under {@code bazel test} that {@link JUnit5BazelRunner} and the plan runner share: the check of
 * the Bazel test environment, the sandbox and the paths of the IDE, the test report, the listeners, the explicit
 * selectors and filters of the environment, and the reports of a shard without tests.
 */
@SuppressWarnings("UseOfSystemOutOrSystemErr")
public final class BazelTestRun {
  // compatible with https://github.com/bazelbuild/bazel/blob/master/src/java_tools/junitrunner/java/com/google/testing/junit/runner/BazelTestRunner.java
  public static final int EXIT_CODE_SUCCESS = 0;
  public static final int EXIT_CODE_TEST_FAILURE_OTHER = 1;
  public static final int EXIT_CODE_TEST_RUNNER_FAILURE = 2;
  public static final int EXIT_CODE_TEST_FAILURE_OOM = 137;
  /** The exit code of a run that found no test, see {@code org.jetbrains.intellij.build.impl.TestingTasksImpl.NO_TESTS_ERROR}. */
  public static final int EXIT_CODE_NO_TESTS = 42;

  private static final String bazelEnvRunfilesManifestOnly = "RUNFILES_MANIFEST_ONLY";
  public static final String bazelEnvSelfLocation = "SELF_LOCATION";
  public static final String bazelEnvTestTmpDir = "TEST_TMPDIR";
  private static final String bazelEnvRunFilesDir = "RUNFILES_DIR";
  private static final String bazelEnvJavaRunFilesDir = "JAVA_RUNFILES";
  private static final String bazelEnvTestSrcDir = "TEST_SRCDIR";
  public static final String bazelEnvTestBridgeTestOnly = "TESTBRIDGE_TEST_ONLY";
  private static final String bazelEnvXmlOutputFile = "XML_OUTPUT_FILE";

  private static final String jbEnvPrintSortedClasspath = "JB_TEST_PRINT_SORTED_CLASSPATH";
  private static final String jbEnvPrintTestSrcDirContent = "JB_TEST_PRINT_TEST_SRCDIR_CONTENT";
  private static final String jbEnvPrintEnv = "JB_TEST_PRINT_ENV";
  private static final String jbEnvPrintSystemProperties = "JB_TEST_PRINT_SYSTEM_PROPERTIES";
  private static final String jbEnvSandbox = "JB_TEST_SANDBOX";
  private static final String jbEnvXmlOutputFile = "JB_XML_OUTPUT_FILE";
  // Enable IntelliJ Service Messages stream from test process
  public static final String jbEnvIdeSmRun = "JB_IDE_SM_RUN";
  // Allows specifying an unambiguous test filter format that supports, e.g., method names with spaces in them
  private static final String jbEnvTestFilter = "JB_TEST_FILTER";
  // The form of JB_TEST_FILTER for a run of several targets: each target takes its own classes, see testFilterOfTarget
  private static final String jbEnvTestFilterByTarget = "JB_TEST_FILTER_BY_TARGET";
  private static final String bazelEnvTestTarget = "TEST_TARGET";
  // Allow rerun-failed selection via JUnit5 UniqueId list
  private static final String jbEnvTestUniqueIds = "JB_TEST_UNIQUE_IDS";
  // Allow specifying test filter in JUnit5 format. Example: include-package=com.intellij.tests;exclude-classname=com.intellij.tests.IgnoredTest
  private static final String jbEnvJunit5TestFilter = "JB_TEST_JUNIT5_FILTERS";
  // Allow caller to provide a TestExecutionResultInterceptor. Android Studio team needs this when running tests on ART because some tests
  // are expected to fail on ART.
  private static final String jbEnvTestExecutionResultInterceptor = "JB_TEST_EXCECUTION_RESULT_INTERCEPTOR";

  // the Jupiter key of org.junit.jupiter.engine.Constants; the runner does not depend on the Jupiter engine
  public static final String PARALLEL_EXECUTION_ENABLED_PROPERTY = "junit.jupiter.execution.parallel.enabled";

  private BazelTestRun() {
  }

  /** The body of the {@code main} of a runner. */
  @FunctionalInterface
  public interface RunnerBody {
    void run() throws Throwable;
  }

  /**
   * Runs the {@code main} of {@code runner}: an out-of-memory error exits with 137, any other throwable with 2, and the
   * end of the body with 0, also when other threads that are not daemons still run.
   */
  public static void runMain(Class<?> runner, RunnerBody body) {
    try {
      System.err.println("Running tests via " + runner.getName());
      body.run();
    }
    catch (OutOfMemoryError e) {
      //noinspection CallToPrintStackTrace
      e.printStackTrace();
      System.exit(EXIT_CODE_TEST_FAILURE_OOM);
    }
    catch (Throwable e) {
      // Internal error, exit with non-zero code
      //noinspection CallToPrintStackTrace
      e.printStackTrace();
      System.exit(EXIT_CODE_TEST_RUNNER_FAILURE);
    }
    // exit explicitly, because threads that are not daemons can keep the JVM alive
    System.exit(EXIT_CODE_SUCCESS);
  }

  /**
   * Checks the Bazel test environment, sets the system properties of a test run, and prints the classpath, the
   * environment, the system properties and the runfiles when the {@code JB_TEST_PRINT_*} variables ask for them.
   */
  public static void checkEnvironment() throws IOException {
    var isBazelTestRun = isBazelTestRun();
    if (!isBazelTestRun) {
      throw new RuntimeException("Missing expected env variable in bazel test environment.");
    }

    String bazelTestTestSrcDir = System.getenv(bazelEnvTestSrcDir);

    // set intellij.test.jars.location as a temporary workaround for debugger-agent.jar downloading
    System.setProperty("intellij.test.jars.location", bazelTestTestSrcDir);

    System.setProperty("idea.is.unit.test", "true");

    if (Boolean.parseBoolean(System.getenv(jbEnvPrintSortedClasspath))) {
      Arrays.stream(System.getProperty("java.class.path")
                      .split(Pattern.quote(File.pathSeparator)))
        .sorted()
        .toList()
        .forEach(x -> System.err.println("CLASSPATH " + x));
    }

    if (Boolean.parseBoolean(System.getenv(jbEnvPrintEnv))) {
      System.getenv().entrySet().stream()
        .sorted(Map.Entry.comparingByKey())
        .forEach(entry -> System.err.println("ENV " + entry.getKey() + "=" + entry.getValue()));
    }

    if (Boolean.parseBoolean(System.getenv(jbEnvPrintSystemProperties))) {
      System.getProperties().entrySet().stream()
        .sorted(Comparator.comparing(o -> o.getKey().toString()))
        .forEach(entry -> System.err.println("PROPERTY " + entry.getKey() + "=" + entry.getValue()));
    }

    String testSrcDir = System.getenv(bazelEnvTestSrcDir);
    if (testSrcDir == null) {
      throw new RuntimeException("Missing TEST_SRCDIR env variable in bazel test environment");
    }

    Path testSrcDirPath = Path.of(testSrcDir);
    if (!Files.isDirectory(testSrcDirPath)) {
      throw new RuntimeException("$TEST_SRCDIR is not a directory: " + testSrcDirPath);
    }

    if (Boolean.parseBoolean(System.getenv(jbEnvPrintTestSrcDirContent))) {
      try (var stream = Files.walk(testSrcDirPath)) {
        stream.forEach(path -> System.err.println("TEST_SRCDIR " + testSrcDirPath.relativize(path)));
      }
    }
  }

  /**
   * Sets up the home, the configuration, the system and the log paths of the IDE in {@code tempDir}, in a sandbox when
   * {@code JB_TEST_SANDBOX} asks for it.
   */
  public static void setUpPaths(Path tempDir) throws IOException {
    Path ideaHome;

    String jbEnvSandboxValue = System.getenv(jbEnvSandbox);
    if (jbEnvSandboxValue == null) {
      throw new RuntimeException("Missing " + jbEnvSandbox + " env variable in bazel test environment");
    }

    boolean sandbox = Boolean.parseBoolean(jbEnvSandboxValue);
    System.err.println("Use sandbox: " + sandbox);

    if (sandbox) {
      // Fully isolated tests
      ideaHome = tempDir.resolve("home");

      // Make com.intellij.ide.plugins.PluginManagerCore.isRunningFromSources return true
      Files.createDirectories(ideaHome.resolve(".idea"));

      // org/jetbrains/intellij/build/dependencies/BuildDependenciesCommunityRoot.kt -> ctor
      Files.writeString(ideaHome.resolve("intellij.idea.community.main.iml"), "");

      // the real home may be a read-only mount inside bazel's sandbox
      Path userHome = tempDir.resolve("userHome");
      Files.createDirectories(userHome);
      System.setProperty("user.home", userHome.toString());
    }
    else if (System.getProperty("idea.home.path") != null) {  // TODO: https://youtrack.jetbrains.com/issue/MRI-5478
      ideaHome = Path.of(System.getProperty("idea.home.path"));
    }
    else {
      // Traditional arts: idea.home is set to monorepo checkout root
      ideaHome = guessBazelWorkspaceDir();
    }

    System.err.println("Using ideaHome: " + ideaHome);
    System.err.println("Using tempDir: " + tempDir);

    setBazelSandboxPaths(ideaHome, tempDir);
  }

  /**
   * A discovery request of a Bazel test run over {@code selectors}: with the autodetection of the Jupiter extensions, with the
   * capture of the standard streams for the test report, and without a parallel run for an IDE. The service messages of an
   * IDE run name no flow, so the IDE cannot tell concurrent tests apart.
   */
  public static LauncherDiscoveryRequestBuilder discoveryRequest(List<? extends DiscoverySelector> selectors) {
    LauncherDiscoveryRequestBuilder builder = LauncherDiscoveryRequestBuilder.request()
      .configurationParameter("junit.jupiter.extensions.autodetection.enabled", "true")
      .selectors(selectors);
    if ("true".equals(System.getenv(jbEnvIdeSmRun))) {
      if (Boolean.getBoolean(PARALLEL_EXECUTION_ENABLED_PROPERTY)) {
        builder.configurationParameter(PARALLEL_EXECUTION_ENABLED_PROPERTY, "false");
      }
    }
    else {
      builder
        .configurationParameter(CAPTURE_STDOUT_PROPERTY_NAME, "true")
        .configurationParameter(CAPTURE_STDERR_PROPERTY_NAME, "true");
    }
    return builder;
  }

  /**
   * The entries of the classpath that {@code classLoader}, a {@code PathClassLoader} of the platform, has opened, in their order.
   * The loader opens an entry at the first lookup that reaches it. Thus the list is complete only after a lookup of a resource
   * in every entry, such as a {@link java.util.ServiceLoader} scan. {@link #classPathFiles} does not depend on such a lookup.
   */
  public static List<Path> classPathEntries(ClassLoader classLoader) throws ReflectiveOperationException {
    Method getBaseUrls = classLoader.getClass().getMethod("getBaseUrls");
    //noinspection unchecked
    return (List<Path>)getBaseUrls.invoke(classLoader);
  }

  /**
   * Every entry of the classpath of {@code classLoader}, a {@code PathClassLoader} of the platform, as an absolute path, in its order.
   * Unlike {@link #classPathEntries}, the list also holds the entries that the loader did not open yet.
   */
  public static List<Path> classPathFiles(ClassLoader classLoader) throws ReflectiveOperationException {
    Method getFiles = classLoader.getClass().getMethod("getFiles");
    //noinspection unchecked
    return ((List<Path>)getFiles.invoke(classLoader)).stream().map(Path::toAbsolutePath).toList();
  }

  /**
   * Runs {@code testPlan} with the listeners of {@link #getTestExecutionListeners}, the test report and the result
   * interceptor, and exits with 1 when a test failed.
   */
  public static void executeTestPlan(Launcher launcher, TestPlan testPlan, Path xmlOutputFile) throws IOException {
    executeTestPlan(launcher, testPlan, xmlOutputFile, false);
  }

  /**
   * As {@link #executeTestPlan(Launcher, TestPlan, Path)}. With {@code rerunFailed}, the failed tests run once more
   * through {@link FailedTestRerun}, and a test fails the run only when its last attempt fails.
   */
  public static void executeTestPlan(Launcher launcher, TestPlan testPlan, Path xmlOutputFile, boolean rerunFailed) throws IOException {
    var testExecutionListeners = getTestExecutionListeners();
    // Add shutdown hook for SM listener to handle interrupts
    IjSmTestExecutionListener smListener = null;
    for (var l : testExecutionListeners) {
      if (l instanceof IjSmTestExecutionListener) { smListener = (IjSmTestExecutionListener) l; break; }
    }
    if (smListener != null) {
      IjSmTestExecutionListener finalSmListener = smListener;
      Runtime.getRuntime().addShutdownHook(new Thread(() -> finalSmListener.closeForInterrupt(), "IjSmTestExecutionListenerShutdownHook"));
    }

    boolean failed;
    try (var bazelJUnitOutputListener = new BazelJUnitOutputListener(xmlOutputFile)) {
      Runtime.getRuntime()
        .addShutdownHook(
          new Thread(() -> bazelJUnitOutputListener.closeForInterrupt(), "BazelJUnitOutputListenerShutdownHook")
        );
      testExecutionListeners.add(rerunFailed ? FailedTestRerun.reportKeepingApplication(bazelJUnitOutputListener) : bazelJUnitOutputListener);
      TestExecutionResultInterceptor interceptor = loadTestExecutionResultInterceptor();
      Stream<InterceptingTestExecutionListener> listeners =
        testExecutionListeners.stream().map(it -> new InterceptingTestExecutionListener(it, interceptor));

      launcher.registerTestExecutionListeners(listeners.toArray(TestExecutionListener[]::new));
      launcher.execute(testPlan);
      if (rerunFailed) {
        FailedTestRerun.rerun(launcher, testPlan, bazelJUnitOutputListener, System.err);
      }
      failed = bazelJUnitOutputListener.hasTestsWithThrowableResults();
    }

    if (failed) {
      System.err.println("Some tests failed");
      System.exit(EXIT_CODE_TEST_FAILURE_OTHER);
    }
  }

  public static Path getXmlOutputFile() throws IOException {
    String xmlOutputFile;
    // XML_OUTPUT_FILE is set by bazel itself and can't be overridden by `--test_env=XML_OUTPUT_FILE=<some_path>`
    String jbXmlOutputFile = System.getenv(jbEnvXmlOutputFile);
    if (jbXmlOutputFile != null && !jbXmlOutputFile.isBlank()) {
      xmlOutputFile = jbXmlOutputFile;
    } else {
      xmlOutputFile = System.getenv(bazelEnvXmlOutputFile);
    }
    Path xmlOut = xmlOutputFile != null ? Paths.get(xmlOutputFile) : Files.createTempFile("test", ".xml");
    Files.createDirectories(xmlOut.getParent());

    return xmlOut;
  }

  public static List<TestExecutionListener> getTestExecutionListeners() {
    List<TestExecutionListener> myListeners = new ArrayList<>();
    if (!isUnderTeamCity()) {
      if ("true".equals(System.getenv(jbEnvIdeSmRun))) {
        myListeners.add(new IjSmTestExecutionListener());
      } else {
        myListeners.add(new ConsoleTestLogger());
      }
    } else {
      myListeners.add(new TestExecutionOutputDecorator(System.out));
    }
    return myListeners;
  }

  /**
   * The {@code JB_TEST_FILTER} value of one target of a run of several targets, from {@code JB_TEST_FILTER_BY_TARGET}.
   * <p>
   * {@code --test_env} gives one value to every target of a Bazel command, so the value names the target of each class.
   * <br>
   * <b>Format</b>: target_1;class_1;class_2:method;target_2;class_3
   * <br>
   * <b>Example</b>: //a:a_test;com.a.ATest;@@community+//b:b_test;com.b.BTest:works
   * <p>
   * A token that starts with {@code /} or {@code @} is a target, and no class name starts so. This fails for a target that the
   * value does not name: without a selector, the runner would run every test of the target.
   *
   * @param target the label of the target as Bazel gives it in {@code TEST_TARGET}
   */
  public static String testFilterOfTarget(String filterByTarget, String target) {
    List<String> classes = new ArrayList<>();
    boolean ofTarget = false;
    for (String token : filterByTarget.split(";")) {
      if (token.startsWith("/") || token.startsWith("@")) {
        ofTarget = token.equals(target);
      }
      else if (ofTarget && !token.isBlank()) {
        classes.add(token);
      }
    }
    if (classes.isEmpty()) {
      throw new IllegalArgumentException(jbEnvTestFilterByTarget + " names no class for the target " + target + ": " + filterByTarget);
    }
    return String.join(";", classes);
  }

  public static void addSelectorsFromJbEnv(ClassLoader classLoader, List<DiscoverySelector> out) {
    // We can use colons and semicolons as separators because they aren't allowed in identifiers neither in Java nor Kotlin
    // See https://kotlinlang.org/docs/reference/grammar.html

    // JB_TEST_UNIQUE_IDS: semicolon-separated list of JUnit5 UniqueIds
    String uniqueIds = System.getenv(jbEnvTestUniqueIds);
    if (uniqueIds != null && !uniqueIds.isBlank()) {
      for (String uid : uniqueIds.split(";")) {
        if (!uid.isEmpty()) {
          out.add(DiscoverySelectors.selectUniqueId(uid));
        }
      }
    }
    // JB_TEST_FILTER: semicolon-separated list of class, class:method, or class:method:comma_separated_parameter_type_names
    String filterByTarget = System.getenv(jbEnvTestFilterByTarget);
    String methods = filterByTarget != null && !filterByTarget.isBlank()
                     ? testFilterOfTarget(filterByTarget, System.getenv(bazelEnvTestTarget))
                     : System.getenv(jbEnvTestFilter);
    if (methods != null && !methods.isBlank()) {
      for (String token : methods.split(";")) {
        if (token.isEmpty()) continue;
        String[] parts = token.split(":");
        switch (parts.length) {
          case 1:
            out.add(selectClass(classLoader, /*className*/ parts[0]));
            break;
          case 2:
            out.addAll(selectMethodsByName(classLoader, /*className*/ parts[0], /*methodName*/ parts[1]));
            break;
          case 3:
            out.add(selectMethod(classLoader, /*className*/ parts[0], /*methodName*/ parts[1], /*parameterTypeNames*/ parts[2]));
            break;
        }
      }
    }
  }

  /**
   * Parses Junit5 filters from JB_TEST_JUNIT5_FILTERS environmental variable.
   * <p>
   * <b>Format</b>: filter_option_1=value_1;filter_option_2=value_2;...
   * <br>
   * <b>Example</b>: include-package=com.intellij.tests;exclude-classname=com.intellij.tests.IgnoredTest
   *
   * @see JUnit5FilterOption
   */
  public static List<Filter<?>> generateFiltersFromJbEnv() {
    List<Filter<?>> out = new ArrayList<>();
    String junitFilters = System.getenv(jbEnvJunit5TestFilter);
    Map<JUnit5FilterOption, List<String>> junitFilterOptionToFilterStringsMap = new HashMap<>();
    if (junitFilters != null && !junitFilters.isBlank()) {
      for (String filter : junitFilters.split(";")) {
        String[] parts = filter.split("=");
        if (parts.length != 2) {
          throw new IllegalArgumentException("Invalid JUnit5 filter: " + filter + ". Filter should be in format: <option>=<value>");
        }
        JUnit5FilterOption filterOption = JUnit5FilterOption.fromString(parts[0]);
        String filterString = parts[1];

        List<String> filterStrings = junitFilterOptionToFilterStringsMap.computeIfAbsent(filterOption, _ -> new ArrayList<>());
        filterStrings.add(filterString);
      }
    }

    junitFilterOptionToFilterStringsMap.forEach((filterOption, filterStrings) -> {
      out.add(filterOption.toJunitFilter(ArrayUtil.toStringArray(filterStrings)));
    });

    return out;
  }

  public static boolean isUnderTeamCity() {
    var teamCityVersion = System.getenv("TEAMCITY_VERSION");
    return teamCityVersion != null && !teamCityVersion.isEmpty();
  }

  public static List<MethodSelector> getBazelTestMethodSelectors(ClassLoader classLoader) {
    // value of --test_filter, if specified
    // https://bazel.build/reference/test-encyclopedia
    String testFilter = System.getenv(bazelEnvTestBridgeTestOnly);
    if (testFilter == null || testFilter.isBlank()) {
      return Collections.emptyList();
    }

    System.err.println("Test filter: " + testFilter);

    String[] parts = testFilter.split("#", 2);

    // build only method selectors, as filtering by class name only has to be done separately
    if (parts.length == 2) {
      String className = parts[0];
      String methodName = parts[1];
      System.err.println("Selecting class: " + className);
      System.err.println("Selecting method: " + methodName);
      return selectMethodsByName(classLoader, className, methodName);
    } else {
      return Collections.emptyList();
    }
  }

  /**
   * The selectors of the methods that {@code methodName} names in the class {@code className}.
   * <p>
   * {@code methodName} is a method name, or a test name of the Bazel JUnit XML: {@code test()} or {@code test(TestInfo)}.
   * The parameter types of a test name are simple names, as JUnit writes them in the display name.
   * A name with no parameter list selects every method of that name, with any parameter list.
   * {@code selectMethod(classLoader, className, methodName)} finds only a method without parameters. A test method can take
   * a parameter that JUnit injects, such as {@code @TempDir root: Path}.
   * <p>
   * The method can also be inherited. Its selector names the filter class, so the test runs in that class.
   * A name that no method has keeps the selector that JUnit resolves. Then JUnit reports a missing method as before.
   */
  public static List<MethodSelector> selectMethodsByName(ClassLoader classLoader, String className, String methodName) {
    MethodSelector byJUnit = selectMethod(classLoader, className, methodName);
    int parametersStart = methodName.endsWith(")") ? methodName.lastIndexOf('(') : -1;
    String name = parametersStart > 0 ? methodName.substring(0, parametersStart).strip() : methodName;
    String parameters = parametersStart > 0 ? methodName.substring(parametersStart + 1, methodName.length() - 1) : null;
    try {
      Class<?> type = Class.forName(className, false, classLoader);
      List<Method> methods = ReflectionSupport.findMethods(
        type,
        method -> method.getName().equals(name) &&
                  (parameters == null ||
                   Arrays.stream(method.getParameterTypes()).map(Class::getSimpleName).collect(Collectors.joining(", ")).equals(parameters)),
        HierarchyTraversalMode.TOP_DOWN);
      if (methods.isEmpty()) {
        return List.of(byJUnit);
      }
      List<MethodSelector> selectors = new ArrayList<>(methods.size());
      for (Method method : methods) {
        System.err.println("Selecting method: " + method.getName() + "(" +
                           Arrays.stream(method.getParameterTypes()).map(Class::getName).collect(Collectors.joining(", ")) + ")" +
                           " of " + method.getDeclaringClass().getName());
        selectors.add(selectMethod(type, method));
      }
      return selectors;
    }
    catch (LinkageError | RuntimeException | ClassNotFoundException e) {
      System.err.println("Cannot find the methods named " + methodName + " in " + className + ": " + e);
      return List.of(byJUnit);
    }
  }

  public static ClassNameFilter getClassNameFilter(String filterClassName) {
    String filterClassNameSimpleName;
    String filterClassNameFQN;
    int lastFilterClassNamePartDotIndex = filterClassName.lastIndexOf('.');
    if (lastFilterClassNamePartDotIndex < 0) {
      filterClassNameSimpleName = filterClassName;
      filterClassNameFQN = null;
    } else {
      filterClassNameSimpleName = filterClassName.substring(lastFilterClassNamePartDotIndex + 1);
      filterClassNameFQN = filterClassName;
    }

    // A dotted value whose last part starts with a lowercase letter names a package: the classes of the package and of its sub-packages.
    if (filterClassNameFQN != null && Character.isLowerCase(filterClassNameSimpleName.charAt(0))) {
      String packagePrefix = filterClassNameFQN + ".";
      return className -> className.startsWith(packagePrefix) ? FilterResult.included(null) : FilterResult.excluded(null);
    }

    if (!Character.isUpperCase(filterClassNameSimpleName.charAt(0))) {
      throw new IllegalArgumentException("Class name should start with uppercase letter: " + filterClassNameSimpleName);
    }

    return new ClassNameFilter() {
      @Override
      public FilterResult apply(String className) {
        if (filterClassNameFQN == null) {
          int lastClassNamePartDotIndex = className.lastIndexOf('.');
          String classNameSimpleName = className.substring(lastClassNamePartDotIndex + 1);
          if (classNameSimpleName.startsWith(filterClassNameSimpleName)) {
            return FilterResult.included(null);
          }
          else {
            return FilterResult.excluded(null);
          }
        }
        else {
          if (className.startsWith(filterClassNameFQN)) {
            return FilterResult.included(null);
          }
          else {
            return FilterResult.excluded(null);
          }
        }
      }
    };
  }

  /** The temporary directory of the test, `TEST_TMPDIR`, which it creates. */
  public static Path getBazelTempDir() throws IOException {
    String tempDir = System.getenv(bazelEnvTestTmpDir);
    if (tempDir == null || tempDir.isBlank()) {
      throw new RuntimeException("Missing TEST_TMPDIR env variable in bazel test environment");
    }

    Path path = Path.of(tempDir);
    Files.createDirectories(path);
    return path.toAbsolutePath();
  }

  private static Boolean isBazelTestRun() {
    // SELF_LOCATION is set by the POSIX test wrapper and RUNFILES_MANIFEST_ONLY only in manifest mode, so on
    // Windows with --enable_runfiles neither is present. TEST_SRCDIR is set for every Bazel test on every
    // platform, which keeps the "are we really under Bazel?" intent without rejecting that combination.
    return Stream.of(bazelEnvTestTmpDir, bazelEnvRunFilesDir, bazelEnvJavaRunFilesDir)
      .allMatch(bazelTestEnv -> {
        var bazelTestEnvValue = System.getenv(bazelTestEnv);
        return bazelTestEnvValue != null && !bazelTestEnvValue.isBlank();
      }) && Stream.of(bazelEnvSelfLocation, bazelEnvRunfilesManifestOnly, bazelEnvTestSrcDir).anyMatch(bazelTestEnv -> {
        var bazelTestEnvValue = System.getenv(bazelTestEnv);
        return bazelTestEnvValue != null && !bazelTestEnvValue.isBlank();
      });
  }

  private static void setBazelSandboxPaths(Path ideaHomePath, Path tempDir) throws IOException {
    setSandboxPath("idea.home.path", ideaHomePath);

    setSandboxPath("idea.config.path", tempDir.resolve("config"));
    setSandboxPath("idea.system.path", tempDir.resolve("system"));

    String testUndeclaredOutputsDir = System.getenv("TEST_UNDECLARED_OUTPUTS_DIR");
    if (testUndeclaredOutputsDir != null) {
      setSandboxPath("idea.log.path", Path.of(testUndeclaredOutputsDir).resolve("logs"));
    }
    else {
      setSandboxPath("idea.log.path", tempDir.resolve("logs"));
    }

    setSandboxPath("java.util.prefs.userRoot", tempDir.resolve("userRoot"));
    setSandboxPath("java.util.prefs.systemRoot", tempDir.resolve("systemRoot"));
  }

  private static Path guessBazelWorkspaceDir() throws IOException {
    // see https://bazel.build/concepts/dependencies#data-dependencies
    String testSrcDir = System.getenv(bazelEnvTestSrcDir);
    if (testSrcDir == null) {
      throw new RuntimeException("Missing TEST_SRCDIR env variable in bazel test environment");
    }

    Path workDirPath = Path.of(testSrcDir);
    String communityMarkerFileName = "intellij.idea.community.main.iml";

    // Try to get the actual workspace name from TEST_WORKSPACE env variable
    // In Bazel's runfiles layout, the workspace subdirectory is named after the workspace
    String testWorkspace = System.getenv("TEST_WORKSPACE");
    String runfilesManifestOnly = System.getenv(bazelEnvRunfilesManifestOnly);
    String runfilesManifestFile = System.getenv("RUNFILES_MANIFEST_FILE");

    if (testWorkspace != null && !testWorkspace.isBlank()) {
      // On Windows, when RUNFILES_MANIFEST_ONLY=1, we need to read the manifest file
      // instead of looking for actual files in the runfiles directory
      if ("1".equals(runfilesManifestOnly) && runfilesManifestFile != null) {
        try {
          Path manifestPath = Path.of(runfilesManifestFile);
          if (Files.exists(manifestPath)) {
            // In Bazel's external repository layout, the file might be at:
            // - _main/external/community+/intellij.idea.community.main.iml (for ultimate repo accessing community as external)
            // - community+/intellij.idea.community.main.iml (direct community+ workspace reference)
            // - _main/intellij.idea.community.main.iml (if at workspace root)
            String[] searchKeys = {
              testWorkspace + "/external/community+/" + communityMarkerFileName,
              "community+/" + communityMarkerFileName,
              testWorkspace + "/" + communityMarkerFileName
            };

            for (String searchKey : searchKeys) {
              try (final Stream<String> lines = Files.lines(manifestPath)) {
                String realPath = lines
                  .filter(line -> line.startsWith(searchKey + " "))
                  .map(line -> line.substring(line.indexOf(' ') + 1))
                  .findFirst()
                  .orElse(null);

                if (realPath != null) {
                  Path realMarkerFile;
                  try {
                    realMarkerFile = Path.of(realPath).toRealPath();
                  }
                  catch (FileSystemException e) {
                    continue;
                  }
                  Path communityRoot = realMarkerFile.getParent();
                  Path parentPath = communityRoot.getParent();
                  if (parentPath != null && Files.exists(parentPath.resolve(".ultimate.root.marker"))) {
                    return parentPath;
                  }
                  else {
                    return communityRoot;
                  }
                }
              }
            }
          }
        }
        catch (IOException e) {
          // Fall through to legacy logic
        }
      }
    }

    // Fallback to hardcoded workspace names for backward compatibility
    Path ultimateMarkerFile = workDirPath.resolve("community+").resolve(communityMarkerFileName);
    Path communityMarkerFile = workDirPath.resolve("_main").resolve(communityMarkerFileName);
    // When runfiles are materialized as copies rather than symlinks, `toRealPath` stays inside the runfiles
    // tree and the derived root is the runfiles directory, not the checkout. Only then is the manifest
    // consulted, so runs where symlinks do resolve keep behaving exactly as before.
    Path realWorkDirPath = workDirPath.toRealPath();
    if (Files.exists(ultimateMarkerFile)) {
      // we are in the ultimate context run
      Path realUltimateMarkerFile = ultimateMarkerFile.toRealPath();
      if (realUltimateMarkerFile.startsWith(realWorkDirPath)) {
        Path fromManifest = resolveWorkspaceDirFromManifest(testWorkspace, communityMarkerFileName, workDirPath);
        if (fromManifest != null) {
          return fromManifest;
        }
      }
      Path realUltimatePath = realUltimateMarkerFile.getParent().getParent();
      if (!Files.exists(realUltimatePath.resolve(".ultimate.root.marker"))) {
        throw new RuntimeException("Missing .ultimate.root.marker file in " + realUltimatePath + " directory candidate");
      }
      return realUltimatePath;
    } else if (Files.exists(communityMarkerFile)) {
      //we are in the community context run
      Path realCommunityMarkerFile = communityMarkerFile.toRealPath();
      if (realCommunityMarkerFile.startsWith(realWorkDirPath)) {
        Path fromManifest = resolveWorkspaceDirFromManifest(testWorkspace, communityMarkerFileName, workDirPath);
        if (fromManifest != null) {
          return fromManifest;
        }
        throw new RuntimeException(
          "The runfiles copy of " + communityMarkerFileName + " does not resolve outside " + realWorkDirPath +
          " and no runfiles manifest maps it back to the checkout, so the workspace directory cannot be determined.");
      }
      return realCommunityMarkerFile.getParent();
    } else {
      throw new RuntimeException("Cannot find marker files " + ultimateMarkerFile + " either " + communityMarkerFile);
    }
  }

  /**
   * Maps the community marker file back to its place in the real checkout through the runfiles manifest.
   *
   * <p>Needed whenever Bazel materializes runfiles as copies rather than symlinks, which is what happens on
   * Windows without symlink support. {@link Path#toRealPath} then cannot escape the runfiles tree, so the
   * directory derived from it is the runfiles directory instead of the checkout, and everything downstream
   * that resolves against {@code idea.home.path} looks for checkout files that were never copied there.
   * The manifest maps each runfiles path to the real file, so it still points into the checkout.
   *
   * @return the workspace directory, or {@code null} when no manifest is available or none has an entry.
   */
  private static Path resolveWorkspaceDirFromManifest(String testWorkspace, String communityMarkerFileName, Path workDirPath) {
    List<Path> manifestCandidates = new ArrayList<>();
    String runfilesManifestFile = System.getenv("RUNFILES_MANIFEST_FILE");
    if (runfilesManifestFile != null && !runfilesManifestFile.isBlank()) {
      manifestCandidates.add(Path.of(runfilesManifestFile));
    }
    // Bazel also drops a MANIFEST next to a materialized tree, which is what a copy-mode run has.
    manifestCandidates.add(workDirPath.resolve("MANIFEST"));

    // Order matters: the Ultimate-context keys are tried first, exactly as the manifest-only branch does.
    List<String> searchKeys = new ArrayList<>();
    if (testWorkspace != null && !testWorkspace.isBlank()) {
      searchKeys.add(testWorkspace + "/external/community+/" + communityMarkerFileName);
      searchKeys.add(testWorkspace + "/" + communityMarkerFileName);
    }
    searchKeys.add("community+/" + communityMarkerFileName);
    searchKeys.add("_main/" + communityMarkerFileName);

    for (Path manifestPath : manifestCandidates) {
      if (!Files.exists(manifestPath)) {
        continue;
      }
      // Parsed by the shared reader rather than by hand: Bazel escapes an entry whose path contains a space.
      Map<String, String> entries;
      try {
        entries = new BazelRunfilesManifest(manifestPath.toString()).getEntries();
      }
      catch (RuntimeException e) {
        continue;
      }
      for (String searchKey : searchKeys) {
        String realPath = entries.get(searchKey);
        if (realPath == null) {
          continue;
        }

        Path realMarkerFile;
        try {
          realMarkerFile = Path.of(realPath).toRealPath();
        }
        catch (IOException e) {
          continue;
        }

        Path communityRoot = realMarkerFile.getParent();
        if (communityRoot == null) {
          continue;
        }

        // Which key matched says which workspace layout this is, and that is the only reliable signal.
        // Inferring it instead from an `.ultimate.root.marker` sitting above the community directory gets
        // the community-workspace-inside-an-Ultimate-checkout case wrong: the marker is there, but the
        // right answer is still the community directory. This mirrors how the two branches below decide.
        boolean ultimateContext = searchKey.contains("community+/");
        if (!ultimateContext) {
          return communityRoot;
        }

        Path ultimateRoot = communityRoot.getParent();
        if (ultimateRoot == null || !Files.exists(ultimateRoot.resolve(".ultimate.root.marker"))) {
          throw new RuntimeException(
            "Manifest key '" + searchKey + "' points at an Ultimate layout, but no .ultimate.root.marker exists in " +
            ultimateRoot + " (resolved from " + realMarkerFile + ")");
        }
        return ultimateRoot;
      }
    }

    return null;
  }

  private static void setSandboxPath(String property, Path path) throws IOException {
    Files.createDirectories(path);
    setIfEmpty(property, path.toAbsolutePath().toString());
  }

  private static void setIfEmpty(String property, String value) {
    if (value == null) {
      return;
    }
    if (System.getProperty(property) == null) {
      System.setProperty(property, value);
    }
  }

  private static class ConsoleTestLogger implements TestExecutionListener {
    @Override
    public void testPlanExecutionStarted(TestPlan testPlan) {
      System.out.println("Test plan started: " + testPlan.countTestIdentifiers(TestIdentifier::isTest) + " tests found.");
    }

    @Override
    public void executionStarted(TestIdentifier testIdentifier) {
      if (testIdentifier.isTest()) {
        System.out.println("Started: " + testIdentifier.getDisplayName());
      }
    }

    @Override
    public void executionFinished(TestIdentifier testIdentifier, TestExecutionResult testExecutionResult) {
      if (testIdentifier.isTest()) {
        System.out.println("Finished: " + testIdentifier.getDisplayName() + " (" + testExecutionResult.getStatus() + ")");
      }

      if (testExecutionResult.getStatus() != TestExecutionResult.Status.SUCCESSFUL && testExecutionResult.getThrowable().isPresent()) {
        Throwable t = testExecutionResult.getThrowable().get();
        t.printStackTrace(System.err);
        String message = t.getMessage();
        if (message != null && !message.isBlank()) {
          System.err.println(message);
        }
      }
    }

    @Override
    public void executionSkipped(TestIdentifier testIdentifier, String reason) {
      if (testIdentifier.isTest()) {
        System.out.println("Skipped: " + testIdentifier.getDisplayName() + " (reason: " + reason + ")");
      }
    }

    @Override
    public void testPlanExecutionFinished(TestPlan testPlan) {
      System.out.println("Test plan finished with " + testPlan.countTestIdentifiers(TestIdentifier::isTest) + " tests.");
    }
  }

  /**
   * If all discovered test classes are filtered out by the bucketing mechanism
   * (i.e., the current runner/bucket owns none of the selected tests),
   * `JUnit5BazelRunner` writes a minimal JUnit XML to `XML_OUTPUT_FILE`
   * with a single testsuite named `Bucketing` and zero tests.
   *
   * Do not interpret this as "no tests found" across the entire target.
   * Other buckets likely execute the actual tests.
   *
   * The intent is a compact, unambiguous signal that this runner instance had nothing to execute
   * due to bucketing. Detailed per-test entries are unnecessary and could bloat outputs.
   * The XML is a valid JUnit format. Most parsers accept suites with zero tests. The message is in `system-out`.
   */
  public static void xmlReportBucketingTestsFilteringOut(Path xmlOutputFile) {
    xmlReportFilteredOut(xmlOutputFile, "No tests executed: all tests were filtered out by bucketing.");
  }

  /**
   * Writes the report of {@link #xmlReportBucketingTestsFilteringOut} with another {@code message}, for a run whose filters
   * leave it without tests. The suite keeps the name `Bucketing`, which bt reads as a run without tests.
   */
  public static void xmlReportFilteredOut(Path xmlOutputFile, String message) {
    try {
      String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                   "<testsuites>" +
                   "<testsuite name=\"Bucketing\" tests=\"0\" failures=\"0\" errors=\"0\" skipped=\"0\">" +
                   "<system-out>" + message + "</system-out>" +
                   "</testsuite>" +
                   "</testsuites>";
      Files.writeString(xmlOutputFile, xml);
    }
    catch (IOException t) {
      // Non-fatal: we still exit successfully, but log the problem to stderr
      System.err.println("Failed to write XML_OUTPUT_FILE for bucketing-empty plan: " + t.getMessage());
    }
  }

  /**
   * The runfiles paths of each real file of the runfiles manifest. One real file can have several runfiles paths, such as
   * {@code _main/external/community+/foo} and {@code community+/foo} of a target in the {@code community+} repository.
   */
  public static Map<Path, List<String>> realToVirtualRunfilesPaths(BazelRunfilesManifest manifest) {
    Map<Path, List<String>> realToVirtuals = new HashMap<>();

    manifest.getEntries().forEach(
      (virtual, real) -> realToVirtuals.computeIfAbsent(
        Path.of(real).toAbsolutePath(),
        k -> new ArrayList<>()).add(virtual)
    );

    return realToVirtuals;
  }

  /**
   * Writes a JUnit XML with a single testsuite named `Sharding` and zero tests, for a shard that runs no test while
   * other shards of the target run them. Like the `Bucketing` report, it is not "no tests found".
   */
  public static void xmlReportShardWithoutTests(Path xmlOutputFile) {
    try {
      String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                   "<testsuites>" +
                   "<testsuite name=\"Sharding\" tests=\"0\" failures=\"0\" errors=\"0\" skipped=\"0\">" +
                   "<system-out>No tests executed: other shards run the tests of this target.</system-out>" +
                   "</testsuite>" +
                   "</testsuites>";
      Files.writeString(xmlOutputFile, xml);
    }
    catch (IOException t) {
      // Non-fatal: we still exit successfully, but log the problem to stderr
      System.err.println("Failed to write XML_OUTPUT_FILE for a shard without tests: " + t.getMessage());
    }
  }

  public static TestExecutionResultInterceptor loadTestExecutionResultInterceptor() {
    String className = System.getenv(jbEnvTestExecutionResultInterceptor);
    if (className == null) {
      return (identifier, result) -> result;
    }
    try {
      ClassLoader loader = ClassLoader.getSystemClassLoader();
      @SuppressWarnings("unchecked")
      Class<TestExecutionResultInterceptor> cls = (Class<TestExecutionResultInterceptor>)loader.loadClass(className);
      Constructor<TestExecutionResultInterceptor> constructor = cls.getDeclaredConstructor();
      return constructor.newInstance();
    }
    catch (ClassNotFoundException | NoSuchMethodException | InstantiationException | IllegalAccessException | InvocationTargetException e) {
      throw new RuntimeException(e);
    }
  }
}
