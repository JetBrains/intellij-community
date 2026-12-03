// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.scale.standalone;

import com.intellij.platform.ide.bootstrap.UiKt;
import com.intellij.ui.JreHiDpiUtil;
import com.intellij.ui.scale.TestScaleHelper;
import com.intellij.util.ui.StartupUiUtil;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.awt.Graphics2D;

/**
 * Tests "hidpi" system property.
 *
 * @author tav
 */
public class HidpiPropTest {
  static final String HIDPI_PROP = "hidpi";
  static final String UI_SCALE_PROP = "sun.java2d.uiScale.enabled";

  @Test
  public void test() {
    TestScaleHelper.assumeStandalone();
    TestScaleHelper.assumeHeadful();

    System.setProperty(HIDPI_PROP, "false");
    UiKt.checkHiDPISettings();

    Graphics2D g = TestScaleHelper.createGraphics(2);

    Assertions.assertFalse(Boolean.getBoolean(UI_SCALE_PROP), UI_SCALE_PROP + " should be disabled");
    Assertions.assertFalse(StartupUiUtil.isJreHiDPI(), "hidpi should be disabled");
    Assertions.assertFalse(JreHiDpiUtil.isJreHiDPI(g), "hidpi should be disabled");
  }
}
