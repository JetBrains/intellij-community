// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.statistics;

import com.intellij.openapi.Disposable;
import com.intellij.psi.statistics.StatisticsInfo;
import com.intellij.psi.statistics.StatisticsManager;
import com.intellij.psi.statistics.impl.StatisticsManagerImpl;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import org.jetbrains.annotations.NonNls;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class StatisticsManagerTest {
  @NonNls private static final String TEST_CONTEXT = "testContext";

  @BeforeEach
  void setUp(@TestDisposable Disposable testRootDisposable) {
    ((StatisticsManagerImpl)StatisticsManager.getInstance()).enableStatistics(testRootDisposable);
  }

  private static void incUseCount(String value, int times) {
    for (int i = 0; i < times; i++) {
      StatisticsManager.getInstance().incUseCount(new StatisticsInfo(TEST_CONTEXT, value));
    }
  }

  private static int getUseCount(String value) {
    return StatisticsManager.getInstance().getUseCount(new StatisticsInfo(TEST_CONTEXT, value));
  }

  @Test
  public void testIncUseCount() {
    incUseCount("b", 1);
    assertEquals(1, getUseCount("b"));
    assertEquals(0, getUseCount("c"));
    
    incUseCount("c", 1);
    assertEquals(1, getUseCount("b"));
    assertEquals(1, getUseCount("c"));
  }

  @Test
  public void testFlexibility() {
    incUseCount("b", 100);
    incUseCount("c", 4);
    assertTrue(getUseCount("c") > getUseCount("b"));
  }

  @Test
  public void testReturn() {
    incUseCount("b", 100);
    incUseCount("c", 4);
    incUseCount("b", 1);
    assertTrue(getUseCount("c") >= getUseCount("b"));
    incUseCount("b", 3);
    assertTrue(getUseCount("c") < getUseCount("b"));
  }

  @Test
  public void testRecency() {
    int limit = StatisticsManager.RECENCY_OBLIVION_THRESHOLD;
    StatisticsManager m = StatisticsManager.getInstance();
    for (int i = limit + 1; i >= 0; i--) {
      m.incUseCount(new StatisticsInfo("context", "value" + i));
    }
    for (int i = 0; i < limit; i++) {
      assertEquals(i, m.getLastUseRecency(new StatisticsInfo("context", "value" + i)));
    }
    assertEquals(Integer.MAX_VALUE, m.getLastUseRecency(new StatisticsInfo("context", "value" + limit)));
    assertEquals(Integer.MAX_VALUE, m.getLastUseRecency(new StatisticsInfo("anotherContext", "value0")));
  }

  @Test
  public void testBadHashValue() {
    StatisticsManager.getInstance().getUseCount(new StatisticsInfo("MVFOFVB", ""));
  }

  @Test
  public void testClearStatistics() {
    incUseCount("b", 5);
    assertEquals(5, getUseCount("b"));

    StatisticsManager.getInstance().clearStatistics();
    assertEquals(0, getUseCount("b"));
  }
}
