// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ui.scale.paint;

import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.junit5.fixture.TestFixtures;
import com.intellij.ui.paint.PaintUtil;
import com.intellij.ui.paint.PaintUtil.ParityMode;
import com.intellij.ui.paint.PaintUtil.RoundingMode;
import com.intellij.ui.scale.ScaleContext;
import kotlin.Unit;
import org.junit.jupiter.api.Test;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

import static com.intellij.ui.UiTestUtilKt.restoreScaleFixture;
import static com.intellij.ui.scale.TestScaleHelper.overrideJreHiDPIEnabled;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests {@link PaintUtil} methods.
 *
 * @author tav
 */
@TestFixtures
public class PaintUtilTest {
  private static final TestFixture<Unit> manageState = restoreScaleFixture();

  @Test
  public void test() {
    overrideJreHiDPIEnabled(true);
    @SuppressWarnings("UndesirableClassUsage")
    Graphics2D g = new BufferedImage(10, 10, BufferedImage.TYPE_INT_ARGB).createGraphics();
    try {
      g.scale(2, 2);

      assertTrue(PaintUtil.getParityMode(1, g).even());
      assertTrue(PaintUtil.getParityMode(1.1, ScaleContext.create(g), null).even());
      assertTrue(PaintUtil.getParityMode(1.1, ScaleContext.create(g), RoundingMode.FLOOR).even());
      assertTrue(PaintUtil.getParityMode(1.1, ScaleContext.create(g), RoundingMode.ROUND).even());
      assertTrue(!PaintUtil.getParityMode(1.1, ScaleContext.create(g), RoundingMode.CEIL).even());

      assertEquals(1.0, PaintUtil.alignToInt(1, g, (RoundingMode)null));
      assertEquals(1.0, PaintUtil.alignToInt(1, g, (ParityMode)null));
      assertEquals(1.0, PaintUtil.alignToInt(1.1, g, RoundingMode.FLOOR));
      assertEquals(1.0, PaintUtil.alignToInt(1.1, g, RoundingMode.ROUND));
      assertEquals(1.5, PaintUtil.alignToInt(1.1, g, RoundingMode.CEIL));

      assertEquals(1.5, PaintUtil.alignToInt(1.1, ScaleContext.create(g), null, ParityMode.ODD));
      assertEquals(1.5, PaintUtil.alignToInt(1.1, ScaleContext.create(g), RoundingMode.ROUND, ParityMode.ODD));
      assertEquals(0.5, PaintUtil.alignToInt(1.1, ScaleContext.create(g), RoundingMode.FLOOR, ParityMode.ODD));
      assertEquals(1.5, PaintUtil.alignToInt(1.1, ScaleContext.create(g), RoundingMode.CEIL, ParityMode.ODD));

      assertEquals(1.0, PaintUtil.alignToInt(1.1, ScaleContext.create(g), null, ParityMode.EVEN));
      assertEquals(1.0, PaintUtil.alignToInt(1.1, ScaleContext.create(g), RoundingMode.ROUND, ParityMode.EVEN));
      assertEquals(1.0, PaintUtil.alignToInt(1.1, ScaleContext.create(g), RoundingMode.FLOOR, ParityMode.EVEN));
      assertEquals(2.0, PaintUtil.alignToInt(1.1, ScaleContext.create(g), RoundingMode.CEIL, ParityMode.EVEN));
    }
    finally {
      g.dispose();
    }
  }
}
