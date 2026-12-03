// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.paint;

import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.junit5.fixture.TestFixtures;
import com.intellij.ui.paint.PaintUtil.RoundingMode;
import com.intellij.ui.scale.JBUIScale;
import com.intellij.ui.scale.Scale;
import com.intellij.ui.scale.ScaleContext;
import com.intellij.ui.scale.TestScaleHelper;
import com.intellij.util.ui.StartupUiUtil;
import kotlin.Unit;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.awt.Font;
import java.awt.Graphics2D;

import static com.intellij.ui.UiTestUtilKt.restoreScaleFixture;
import static com.intellij.ui.scale.ScaleType.SYS_SCALE;
import static com.intellij.ui.scale.ScaleType.USR_SCALE;
import static com.intellij.ui.scale.TestScaleHelper.overrideJreHiDPIEnabled;

/**
 * Tests {@link EffectPainter2D#maybeScaleFontMetricsThickness(double, Graphics2D, Font)}
 *
 * @author tav
 */
@TestFixtures
public class EffectPainter2DThicknessTest {
  private static final TestFixture<Unit> manageState = restoreScaleFixture();

  @Test
  public void test() {
    JBUIScale.DEF_SYSTEM_FONT_SIZE = 12;

    overrideJreHiDPIEnabled(false);
    for (int usrScale : new int[] {1, 2, 3}) {
      test(ScaleContext.Companion.of(new Scale[]{SYS_SCALE.of(1), USR_SCALE.of(usrScale)}));
    }

    overrideJreHiDPIEnabled(true);
    for (int sysScale : new int[] {1, 2, 3}) {
      for (int usrScale : new int[] {1, 2, 3}) {
        test(ScaleContext.Companion.of(new Scale[]{SYS_SCALE.of(sysScale), USR_SCALE.of(usrScale)}));
      }
    }
  }

  private static void test(ScaleContext ctx) {
    JBUIScale.setUserScaleFactor((float)ctx.getScale(USR_SCALE));

    Font font = StartupUiUtil.getLabelFont().deriveFont(JBUIScale.scale(JBUIScale.DEF_SYSTEM_FONT_SIZE));
    Graphics2D g = TestScaleHelper.createGraphics(ctx.getScale(SYS_SCALE));

    double actual = EffectPainter2D.maybeScaleFontMetricsThickness_TestOnly(1, font);
    double expectedHighBound = PaintUtil.alignToInt(JBUIScale.getFontScale(font.getSize2D()), g, RoundingMode.ROUND_FLOOR_BIAS);
    double expectedLowBound = expectedHighBound / 3;

    Assertions.assertTrue(actual >= expectedLowBound && actual <= expectedHighBound, TestScaleHelper.msg(ctx));
  }
}
