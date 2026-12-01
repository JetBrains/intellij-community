// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env;

import com.google.common.collect.Sets;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.python.sdk.backend.PythonInterpreter;
import com.intellij.python.sdk.backend.PythonInterpreterExtKt;
import com.intellij.python.test.env.common.PredefinedPyEnvironments;
import com.intellij.python.test.env.core.PyEnvironmentFactory;
import com.intellij.python.test.env.core.PythonVersionKt;
import com.intellij.testFramework.TestLoggerFactory;
import com.intellij.util.ObjectUtils;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.sdk.flavors.PythonSdkFlavor;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;


public class PyEnvTaskRunner {
  private static final Logger LOG = Logger.getInstance(PyEnvTaskRunner.class);
  @NotNull private final PyEnvironmentFactory myFactory;
  private final @Nullable String myPythonVersionFilter;
  @Nullable
  private final LoggingRule myLoggingRule;

  /**
   * @param factory             factory creates test environment instances
   * @param pythonVersionFilter pythonVersionFilter
   * @param loggingRule         to be passed by {@link PyEnvTestCase}. When it is not {@code null}, the debug logging of
   *                            {@link PyExecutionFixtureTestTask#getClassesToEnableDebug()} is enabled for the project of the task
   */
  public PyEnvTaskRunner(@NotNull PyEnvironmentFactory factory,
                         @Nullable String pythonVersionFilter,
                         @Nullable final LoggingRule loggingRule) {
    myFactory = factory;
    myPythonVersionFilter = pythonVersionFilter;
    myLoggingRule = loggingRule;
  }

  /**
   * Runs test on all interpreters.
   *
   * @param skipOnFlavors      optional array of interpreter flavors to skip
   * @param tagsRequiredByTest optional array of tags to run tests on interpreters with these tags only
   */
  public void runTask(@NotNull final PyTestTask testTask,
                      @NotNull final String testName,
                      final Class<? extends PythonSdkFlavor> @Nullable [] skipOnFlavors,
                      final String @NotNull ... tagsRequiredByTest) {
    boolean wasExecuted = false;

    List<String> passedEnvironments = new ArrayList<>();

    final Set<String> requiredTags = Sets.union(testTask.getTags(), Sets.newHashSet(tagsRequiredByTest));

    // Get all environments from strategy and filter them
    List<? extends PyTestEnvironment> allEnvironments = getAllEnvironments();
    List<PyTestEnvironment> environments = getMinimalSetOfTestEnvs(allEnvironments, requiredTags);

    if (environments.isEmpty()) {
      LOG.warn("No matching environments found for tags: " + requiredTags);
      return;
    }

    LOG.warn(String.format("Found %d matching environments", environments.size()));

    for (PyTestEnvironment environment : environments) {
      runOnEnvironment(testTask, testName, environment, skipOnFlavors, myLoggingRule != null, passedEnvironments);
      wasExecuted = true;
    }

    if (!wasExecuted) {
      LOG.warn("test " +
               testName +
               " was not executed.\n" +
               "Required tags: " + requiredTags);
    }
  }

  /** What {@link #runOnEnvironment} did with the task. */
  @ApiStatus.Internal
  public enum EnvironmentRunOutcome {
    /** The task ran. */
    RAN,
    /** The flavor of the interpreter is one of the skipped flavors. */
    SKIPPED_FLAVOR,
    /** {@link PyTestTask#isLanguageLevelSupported} rejected the language level of the environment. */
    SKIPPED_LANGUAGE_LEVEL
  }

  /**
   * Runs {@code testTask} on one environment: set up, prepare the interpreter, run, remove the interpreter, tear down.
   * The task is torn down also when the environment is skipped.
   *
   * @param skipOnFlavors       interpreter flavors to skip, or {@code null}
   * @param enableDebugLogging  enables the debug logging of {@link PyExecutionFixtureTestTask#getClassesToEnableDebug()}
   * @param passedEnvironments  the descriptions of the environments that passed before. The description of this
   *                            environment is added when the task passes on it.
   * @throws PyEnvWrappingException when the task throws a checked exception
   */
  @ApiStatus.Internal
  public static @NotNull EnvironmentRunOutcome runOnEnvironment(@NotNull PyTestTask testTask,
                                                                @NotNull String testName,
                                                                @NotNull PyTestEnvironment environment,
                                                                Class<? extends PythonSdkFlavor> @Nullable [] skipOnFlavors,
                                                                boolean enableDebugLogging,
                                                                @NotNull List<String> passedEnvironments) {
    final String envDescription = environment.getDescription();
    PythonInterpreter registeredInterpreter = null;

    LOG.warn(String.format("Running on environment: %s", envDescription));

    try {
      testTask.setUp(testName);

      // Prepare the interpreter for this environment
      final PythonInterpreter interpreter = environment.prepareInterpreter(testTask.getProject());
      registeredInterpreter = interpreter;

      if (skipOnFlavors != null) {
        final PythonSdkFlavor<?> flavor = PythonInterpreterExtKt.getFlavor(interpreter);
        if (ContainerUtil.exists(skipOnFlavors, o -> o.isInstance(flavor))) {
          LOG.warn("Skipping flavor " + flavor.toString());
          return EnvironmentRunOutcome.SKIPPED_FLAVOR;
        }
      }

      /*
        Skipping test if {@link PyTestTask} reports it does not support this language level
       */
      final LanguageLevel languageLevel = getLanguageLevel(environment);
      if (testTask.isLanguageLevelSupported(languageLevel)) {

        if (enableDebugLogging) {
          final PyExecutionFixtureTestTask execTask = ObjectUtils.tryCast(testTask, PyExecutionFixtureTestTask.class);
          if (execTask != null) {
            // Will be disabled automatically on project disposing.
            TestLoggerFactory.enableDebugLogging(execTask.getProject(), execTask.getClassesToEnableDebug().toArray(Class<?>[]::new));
          }
        }

        testTask.runTestOn(PythonInterpreterExtKt.getBinaryPathString(interpreter), interpreter);

        passedEnvironments.add(envDescription);
        return EnvironmentRunOutcome.RAN;
      }
      else {
        LOG.warn(String.format("Skipping environment %s (language level %s not supported)", envDescription, languageLevel));
        return EnvironmentRunOutcome.SKIPPED_LANGUAGE_LEVEL;
      }
    }
    catch (final RuntimeException | Error ex) {
      // Runtime and error are logged including environment info
      LOG.warn(formatCollectionToString(passedEnvironments, "Tests passed environments") +
               "Test failed on environment " + envDescription);
      throw ex;
    }
    catch (final Exception e) {
      throw new PyEnvWrappingException(e);
    }
    finally {
      // Clean up environment resources
      try {
        environment.close();
      }
      catch (final Exception e) {
        LOG.error("Failed to close environment: " + envDescription, e);
      }

      try {
        if (registeredInterpreter != null) {
          environment.removeInterpreter(testTask.getProject(), registeredInterpreter);
        }
      }
      finally {
        // Teardown should be called on the main thread because fixture teardown checks for
        // thread leaks, and blocked main thread is considered as leaked.
        try {
          testTask.tearDown();
        }
        catch (final Exception e) {
          throw new RuntimeException("Couldn't tear down task", e);
        }
      }
    }
  }

  /** The language level that {@link #runOnEnvironment} gives to {@link PyTestTask#isLanguageLevelSupported}. */
  @ApiStatus.Internal
  public static @NotNull LanguageLevel getLanguageLevel(@NotNull PyTestEnvironment environment) {
    return LanguageLevel.fromPythonVersion(environment.getPythonVersion().toString());
  }

  private List<? extends PyTestEnvironment> getAllEnvironments() {
    return PyEnvTestCase.ALL_ENVIRONMENTS
      .stream()
      .map(e -> new ProviderTestEnvironment(myFactory, e.getSpec(), PredefinedPyEnvironments.Companion.getENVIRONMENTS_TO_TAGS().get(e)))
      .filter(e -> myPythonVersionFilter == null || PythonVersionKt.matches(e.getPythonVersion(), myPythonVersionFilter))
      .toList();
  }

  /**
   * Wrapper for PyTestEnvironment that provides ordering and filtering logic.
   * <p>
   * Instances of this class are ordered by the number of tags they provide. Typically, fewer tags
   * mean fewer packages installed inside the environment. If two environments have the same Python version
   * and both are suitable for a test, we prefer the one with fewer numbers of packages
   * since it can improve performance when code inside is involved.
   */
  private static class EnvInfo implements Comparable<EnvInfo> {
    @NotNull final PyTestEnvironment environment;
    @NotNull final List<String> tags;
    @Nullable final String pythonVersion;

    EnvInfo(@NotNull PyTestEnvironment environment) {
      this.environment = environment;
      this.tags = new ArrayList<>(environment.getTags());
      this.pythonVersion = ContainerUtil.find(tags, tag -> tag.matches("^python\\d\\.\\d+$"));
    }

    @Override
    public int compareTo(@NotNull PyEnvTaskRunner.EnvInfo o) {
      return Integer.compare(tags.size(), o.tags.size());
    }
  }

  private static @NotNull List<PyTestEnvironment> getMinimalSetOfTestEnvs(@NotNull List<? extends PyTestEnvironment> allEnvironments,
                                                                          @NotNull Set<String> requiredTags) {
    var pq = new PriorityQueue<>(ContainerUtil.map(allEnvironments, env -> new EnvInfo(env)));
    var addedPythonVersions = new HashSet<String>();
    var result = new ArrayList<PyTestEnvironment>();

    while (!pq.isEmpty()) {
      var envInfo = pq.poll();
      if (isSuitableForTags(envInfo.tags, requiredTags)) {
        if (envInfo.pythonVersion == null) {
          result.add(envInfo.environment);
        }
        else {
          if (!addedPythonVersions.contains(envInfo.pythonVersion)) {
            addedPythonVersions.add(envInfo.pythonVersion);
            result.add(envInfo.environment);
          }
        }
      }
    }
    return result;
  }

  public static boolean isSuitableForTags(@NotNull List<String> envTags, Set<String> taskTags) {
    Set<String> necessaryTags = Sets.newHashSet(taskTags);

    for (String tag : envTags) {
      necessaryTags.remove(tag.trim());
    }

    for (String tag : taskTags) {
      if (tag.startsWith("-")) { //do not run on envs with that tag
        if (envTags.contains(tag.substring(1))) {
          return false;
        }
        necessaryTags.remove(tag);
      }
    }

    return necessaryTags.isEmpty();
  }

  @NotNull
  private static String formatCollectionToString(Collection<String> coll, String collName) {
    return !coll.isEmpty() ? collName + ": " + StringUtil.join(coll, ", ") + "\n" : "";
  }
}
