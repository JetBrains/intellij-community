// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.application;

import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.testFramework.junit5.StressTestApplication;
import org.junit.jupiter.api.Test;

/**
 * test that {@link ApplicationManagerEx#isInStressTest()} correctly return true for tests with "stress"/etc string in their names.
 * test that {@link Logger} doesn't have debug level enabled for stress tests
 */
@StressTestApplication
public class ApplicationFlagsStressTest implements StressDetectable {
  @Test
  public void testStrsFlagSetCorrectly() {
    assertStressTestDetected(true);
  }
  @Test
  public void testPerfFlagSetCorrectly() {
    assertStressTestDetected(true);
  }
  @Test
  public void testSloFlagSetCorrectly() {
    assertStressTestDetected(true);
  }
  @Test
  public void testAppFlagsSetCorrectly() {
    assertStressTestDetected(true);
  }
}
