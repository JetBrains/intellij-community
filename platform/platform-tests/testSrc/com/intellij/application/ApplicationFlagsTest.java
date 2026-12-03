// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.application;

import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.junit5.TestApplication;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * test that {@link ApplicationManagerEx#isInStressTest()} correctly return true for tests with "stress"/etc string in their names.
 * test that {@link Logger} doesn't have debug level enabled for stress tests
 */
@TestApplication
public class ApplicationFlagsTest implements StressDetectable {
  @Test
  public void testStressFlagSetCorrectly() {
    ApplicationManagerEx.runInStressTest(true, () -> assertStressTestDetected(true));
  }

  @PerformanceUnitTest
  @Test
  public void testPerformanceFlagSetCorrectly() {
    ApplicationManagerEx.runInStressTest(true, () -> assertStressTestDetected(true));
  }
  @Test
  public void testSlowFlagSetCorrectly() {
    ApplicationManagerEx.runInStressTest(true, () -> assertStressTestDetected(true));
  }
  @Test
  public void testAppFlagsSetCorrectly() {
    assertStressTestDetected(false);
  }

}
interface StressDetectable {
  default void assertStressTestDetected(boolean shouldDetect) {
    Assertions.assertEquals(shouldDetect, ApplicationManagerEx.isInStressTest());
    Assertions.assertEquals(!shouldDetect, Logger.getInstance(getClass()).isDebugEnabled());
  }
}
