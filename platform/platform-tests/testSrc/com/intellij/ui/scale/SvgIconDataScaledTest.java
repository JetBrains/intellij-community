// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ui.scale;

import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.junit5.fixture.TestFixtures;
import com.intellij.ui.paint.PaintUtil;
import com.intellij.util.SVGLoader;
import kotlin.Unit;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;

import static com.intellij.ui.UiTestUtilKt.restoreScaleFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Tests that {@link SVGLoader} correctly interprets "data-scaled" custom tag.
 *
 * @author tav
 */
@TestFixtures
public class SvgIconDataScaledTest {
  private static final TestFixture<Unit> manageState = restoreScaleFixture();

  @Test
  public void test() throws IOException {
    TestScaleHelper.overrideJreHiDPIEnabled(true);

    test(1);
    test(2);
  }

  private static void test(float userScale) {
    JBUIScale.setUserScaleFactor(userScale);
    test(ScaleContext.create(ScaleType.SYS_SCALE.of(2)));
    test(ScaleContext.create(ScaleType.SYS_SCALE.of(3)));
  }

  private static void test(ScaleContext ctx) {
    System.out.println("ScaleContext: " + ctx);

    BufferedImage image = TestScaleHelper.loadImage(Path.of(PlatformTestUtil.getPlatformTestDataPath() + "ui/myIcon_20x10_dataScaled@2x.svg"), ctx);
    assertNotNull(image);

    double scale = ctx.getScale(DerivedScaleType.PIX_SCALE) / 2 /* count the icon's @2x format */;

    assertEquals(PaintUtil.RoundingMode.ROUND.round(20 * scale), image.getWidth(), "wrong image width");
    assertEquals(PaintUtil.RoundingMode.ROUND.round(10 * scale), image.getHeight(), "wrong image height");
  }
}