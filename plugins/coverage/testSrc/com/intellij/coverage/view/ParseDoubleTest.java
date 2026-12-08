// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.coverage.view;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class ParseDoubleTest {
  @Test
  public void testDoubleParsing() {
    assertEquals(0.0, PercentageParser.safeParseDouble(""), 0.01);
    assertEquals(1.0, PercentageParser.safeParseDouble("1.0"), 0.01);
    assertEquals(-1.0, PercentageParser.safeParseDouble("-1.0"), 0.01);
    assertEquals(1.0, PercentageParser.safeParseDouble("xx 1"), 0.01);
    assertEquals(12.0, PercentageParser.safeParseDouble("17 12.0"), 0.01);
    assertEquals(12.0, PercentageParser.safeParseDouble("17 12 xxx"), 0.01);
  }
}
