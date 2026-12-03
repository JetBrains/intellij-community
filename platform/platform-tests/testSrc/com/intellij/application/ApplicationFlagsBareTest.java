// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.application;

import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.junit5.TestApplication;
import org.junit.jupiter.api.Test;

@TestApplication
public class ApplicationFlagsBareTest implements StressDetectable{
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
