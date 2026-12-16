// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.rt.testng;

import com.intellij.rt.execution.junit.ComparisonFailureData;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

public class TestNGExpectedPatternsTest {

  @Test
  public void testExpectedButFound() {
    ComparisonFailureData failure = createNotification("expected [foo] but found [bar]");

    assertNotNull(failure);
    assertEquals("foo", failure.getExpected());
    assertEquals("bar", failure.getActual());
  }
  
  @Test
  public void testMultiplePatternsInOneAssertion() {
    assertNull(createNotification("""
                                           The following asserts failed:
                                           \texpected [2] but found [1],
                                           \texpected [4] but found [3],
                                           \texpected [6] but found [5]"""));
  }
  
  private static ComparisonFailureData createNotification(String message) {
    return TestNGExpectedPatterns.createExceptionNotification(message);
  }
}
