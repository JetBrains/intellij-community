// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.rt.testng;

import com.beust.jcommander.JCommander;
import org.testng.CommandLineArgs;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Converts command line arguments to {@link CommandLineArgs} for all supported TestNG versions.
 * <p>
 * TestNG 6 and 7 describe the options with JCommander annotations.
 * TestNG 8 has neither the annotations nor the JCommander dependency, so this class parses the options itself.
 */
final class TestNGCommandLineParser {
  private static final String JCOMMANDER_PARAMETER = "com.beust.jcommander.Parameter";

  /** Maps an option to the name of its field. The set of fields depends on the TestNG version. */
  private static final Map<String, String> OPTION_FIELDS = new HashMap<>();

  static {
    OPTION_FIELDS.put("-log", "verbose");
    OPTION_FIELDS.put("-verbose", "verbose");
    OPTION_FIELDS.put("-groups", "groups");
    OPTION_FIELDS.put("-excludegroups", "excludedGroups");
    OPTION_FIELDS.put("-d", "outputDirectory");
    OPTION_FIELDS.put("-mixed", "mixed");
    OPTION_FIELDS.put("-listener", "listener");
    OPTION_FIELDS.put("-listenercomparator", "listenerComparator");
    OPTION_FIELDS.put("-listenerfactory", "listenerFactory");
    OPTION_FIELDS.put("-methodselectors", "methodSelectors");
    OPTION_FIELDS.put("-objectfactory", "objectFactory");
    OPTION_FIELDS.put("-parallel", "parallelMode");
    OPTION_FIELDS.put("-configfailurepolicy", "configFailurePolicy");
    OPTION_FIELDS.put("-threadcount", "threadCount");
    OPTION_FIELDS.put("-dataproviderthreadcount", "dataProviderThreadCount");
    OPTION_FIELDS.put("-suitename", "suiteName");
    OPTION_FIELDS.put("-testname", "testName");
    OPTION_FIELDS.put("-reporter", "reporter");
    OPTION_FIELDS.put("-usedefaultlisteners", "useDefaultListeners");
    OPTION_FIELDS.put("-skipfailedinvocationcounts", "skipFailedInvocationCounts");
    OPTION_FIELDS.put("-testclass", "testClass");
    OPTION_FIELDS.put("-testpackages", "testPackages");
    OPTION_FIELDS.put("-testnames", "testNames");
    OPTION_FIELDS.put("-ignoreMissedTestNames", "ignoreMissedTestNames");
    OPTION_FIELDS.put("-testjar", "testJar");
    OPTION_FIELDS.put("-xmlpathinjar", "xmlPathInJar");
    OPTION_FIELDS.put("-testrunfactory", "testRunnerFactory");
    OPTION_FIELDS.put("-testRunFactory", "testRunnerFactory");
    OPTION_FIELDS.put("-methods", "commandLineMethods");
    OPTION_FIELDS.put("-suitethreadpoolsize", "suiteThreadPoolSize");
    OPTION_FIELDS.put("-randomizesuites", "randomizeSuites");
    OPTION_FIELDS.put("-alwaysrunlisteners", "alwaysRunListeners");
    OPTION_FIELDS.put("-threadpoolfactoryclass", "threadPoolFactoryClass");
    OPTION_FIELDS.put("-dependencyinjectorfactory", "dependencyInjectorFactoryClass");
    OPTION_FIELDS.put("-failwheneverythingskipped", "failIfAllTestsSkipped");
    OPTION_FIELDS.put("-spilistenerstoskip", "spiListenersToSkip");
    OPTION_FIELDS.put("-overrideincludedmethods", "overrideIncludedMethods");
    OPTION_FIELDS.put("-includeAllDataDrivenTestsWhenSkipping", "includeAllDataDrivenTestsWhenSkipping");
    OPTION_FIELDS.put("-emptydataproviderbehavior", "emptyDataProviderBehavior");
    OPTION_FIELDS.put("-propagateDataProviderFailureAsTestFailure", "propagateDataProviderFailureAsTestFailure");
    OPTION_FIELDS.put("-generateResultsPerSuite", "generateResultsPerSuite");
    OPTION_FIELDS.put("-shareThreadPoolForDataProviders", "shareThreadPoolForDataProviders");
    OPTION_FIELDS.put("-useGlobalThreadPool", "useGlobalThreadPool");
  }

  private TestNGCommandLineParser() {
  }

  static CommandLineArgs parse(String[] args) {
    CommandLineArgs result = new CommandLineArgs();
    if (hasJCommanderAnnotations()) {
      new JCommander(Collections.singletonList(result)).parse(args);
    }
    else {
      parseWithoutJCommander(result, args);
    }
    return result;
  }

  /**
   * Checks the annotations and not the presence of JCommander, because a project can use JCommander together with TestNG 8.
   * The JVM ignores an annotation whose class is absent.
   */
  private static boolean hasJCommanderAnnotations() {
    for (Field field : CommandLineArgs.class.getFields()) {
      for (Annotation annotation : field.getAnnotations()) {
        if (JCOMMANDER_PARAMETER.equals(annotation.annotationType().getName())) return true;
      }
    }
    return false;
  }

  /**
   * Follows the JCommander rules: a boolean option has no value and inverts the default,
   * a list option accepts values separated by commas, and an argument that is not an option is a suite file.
   */
  static void parseWithoutJCommander(CommandLineArgs result, String[] args) {
    List<String> suiteFiles = new ArrayList<>();
    try {
      for (int i = 0; i < args.length; i++) {
        String option = args[i];
        if (!option.startsWith("-")) {
          suiteFiles.add(option);
          continue;
        }

        Field field = findField(option);
        Class<?> type = field.getType();
        if (type == boolean.class || type == Boolean.class) {
          field.set(result, !Boolean.TRUE.equals(field.get(result)));
          continue;
        }

        if (++i == args.length) {
          throw new IllegalArgumentException("Expected a value after the TestNG option " + option);
        }
        if (type == List.class) {
          @SuppressWarnings("unchecked") List<String> oldValues = (List<String>)field.get(result);
          List<String> values = oldValues == null ? new ArrayList<>() : new ArrayList<>(oldValues);
          values.addAll(Arrays.asList(args[i].split(",")));
          field.set(result, values);
        }
        else {
          field.set(result, convert(option, args[i], type));
        }
      }
    }
    catch (IllegalAccessException e) {
      throw new IllegalStateException(e);
    }
    result.suiteFiles = suiteFiles;
  }

  private static Field findField(String option) {
    String name = OPTION_FIELDS.get(option);
    if (name != null) {
      try {
        return CommandLineArgs.class.getField(name);
      }
      catch (NoSuchFieldException ignored) {
      }
    }
    throw new IllegalArgumentException("This TestNG version does not support the option " + option);
  }

  @SuppressWarnings({"unchecked", "rawtypes"})
  private static Object convert(String option, String value, Class<?> type) {
    if (type == String.class) return value;
    try {
      if (type == Integer.class) return Integer.valueOf(value);
      if (type.isEnum()) return Enum.valueOf((Class<? extends Enum>)type, value.toUpperCase(Locale.ENGLISH));
    }
    catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("Invalid value of the TestNG option " + option + ": " + value, e);
    }
    throw new IllegalArgumentException("Unsupported type of the TestNG option " + option + ": " + type.getName());
  }
}
