// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.application;

import com.intellij.testFramework.junit5.StressTestApplication;
import org.junit.jupiter.api.Test;

@StressTestApplication
public class ApplicationFlagsStressBareTest implements StressDetectable {
  @Test
  public void testStrssFlagSetCorrectly() {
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
