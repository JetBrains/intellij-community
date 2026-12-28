// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.rt.testng;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testng.CommandLineArgs;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Compares the parser for TestNG 8 with JCommander, which parses the same arguments for the bundled TestNG 7. */
public class TestNGCommandLineParserTest {
  @ParameterizedTest
  @ValueSource(strings = {
    "suite.xml",
    "first.xml second,part.xml",
    "-usedefaultlisteners false -listener a.First;b.Second suite.xml",
    "-d out -groups fast,slow -excludegroups broken suite.xml",
    "-log 2",
    "-verbose 3 -threadcount 4 -dataproviderthreadcount 5 -suitethreadpoolsize 6",
    "-parallel methods",
    "-parallel CLASSES",
    "-methods a.Test.one,a.Test.two -methods a.Test.three",
    "-mixed -randomizesuites -skipfailedinvocationcounts -ignoreMissedTestNames suite.xml",
    "-alwaysrunlisteners suite.xml",
    "-failwheneverythingskipped -overrideincludedmethods -includeAllDataDrivenTestsWhenSkipping",
    "-propagateDataProviderFailureAsTestFailure -generateResultsPerSuite",
    "-configfailurepolicy continue -suitename S -testname T -testnames T1,T2 -testclass a.Test",
    "-reporter a.R:x=y -methodselectors a.S:4 -objectfactory a.O -testrunfactory a.F",
    "-testRunFactory a.F -testjar t.jar -xmlpathinjar p.xml",
    "-threadpoolfactoryclass a.P -dependencyinjectorfactory a.D -spilistenerstoskip a.L",
  })
  void parsesLikeJCommander(String commandLine) throws Exception {
    String[] args = commandLine.split(" ");
    CommandLineArgs actual = new CommandLineArgs();
    TestNGCommandLineParser.parseWithoutJCommander(actual, args);

    assertEquals(fieldValues(TestNGCommandLineParser.parse(args)), fieldValues(actual));
  }

  @ParameterizedTest
  @ValueSource(strings = {"-unknown", "-listenercomparator a.C", "-groups", "-threadcount many", "-parallel sideways"})
  void rejectsInvalidArguments(String commandLine) {
    assertThrows(IllegalArgumentException.class,
                 () -> TestNGCommandLineParser.parseWithoutJCommander(new CommandLineArgs(), commandLine.split(" ")));
  }

  @Test
  void errorNamesTheOption() {
    Exception e = assertThrows(IllegalArgumentException.class,
                               () -> TestNGCommandLineParser.parseWithoutJCommander(new CommandLineArgs(), new String[]{"-unknown"}));
    assertEquals("This TestNG version does not support the option -unknown", e.getMessage());
  }

  private static Map<String, Object> fieldValues(CommandLineArgs args) throws IllegalAccessException {
    Map<String, Object> result = new TreeMap<>();
    for (Field field : CommandLineArgs.class.getFields()) {
      result.put(field.getName(), field.get(args));
    }
    return result;
  }
}
