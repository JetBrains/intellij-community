// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.console;

import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.allure.Layers;

import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.jetbrains.python.PythonTestUtil;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.File;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Subsystems.PythonConsole
@Layers.Functional
public class PyConsoleIndentTest {
  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
  }

  @Test
  public void testIndent1() {
    doTest();
  }

  @Test
  public void testIndent2() {
    doTest();
  }

  @Test
  public void testIndent3() {
    doTest();
  }

  @Test
  public void testIndent4() {
    doTest();
  }

  @Test
  public void testIndent5() {
    doTest();
  }

  @Test
  public void testIndent6() {
    doTest();
  }

  @Test
  public void testIndent7() {
    doTest(2);
  }

  @Test
  public void testIndent8() {
    doTest();
  }

  @Test
  public void testIndent9() {
    doTest();
  }

  @Test
  public void testIndent10() {
    doTest();
  }

  @Test
  public void testIndent11() {
    doTest();
  }

  @Test
  public void testIndent12() {
    doTest();
  }

  @Test
  public void testIndent13() {
    doTest();
  }

  @Test
  public void testIndent14() {
    doTest();
  }

  @Test
  public void testIndent15() {
    doTest();
  }

  @Test
  public void testIndent16() {
    doTest();
  }

  private void doTest() {
    doTest(0);
  }

  private void doTest(int indent) {
    try {
      String fileText = FileUtil.loadFile(new File(getTestDataPath() + testName + ".py"));
      String expected = FileUtil.loadFile(new File(getTestDataPath() + testName + ".after.py"));
      assertEquals(StringUtil.convertLineSeparators(expected), StringUtil.convertLineSeparators(
        PyConsoleIndentUtil.normalize(fileText, indent)));
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  public static String getTestDataPath() {
    return PythonTestUtil.getTestDataPath() + "/console/";
  }
}

