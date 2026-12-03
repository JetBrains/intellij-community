// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ui.scale.paint;

import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.JreHiDpiUtil;
import com.intellij.ui.scale.JBUIScale;
import com.intellij.ui.scale.paint.ImageComparator.AASmootherComparator;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.function.BiConsumer;
import java.util.function.Function;

import static com.intellij.ui.scale.TestScaleHelper.loadImage;
import static com.intellij.ui.scale.TestScaleHelper.overrideJreHiDPIEnabled;
import static java.lang.Math.ceil;

/**
 * Compares golden images with the images painted by the test.
 *
 * @author tav
 */
final class Painter2DTestUtil {
  private Painter2DTestUtil() {
  }

  /**
   * The painting of one golden image test.
   *
   * @param paint           paints the golden image content
   * @param paintBoundaries paints with the boundary values x1, y1, x2 and y2
   * @param imageSize       the user size of the golden image
   * @param goldenImageName the file name prefix of the golden images in {@code ui/paint}
   * @param scales          the scales to compare
   */
  record Painter2DCase(
    Function<? super Graphics2D, Void> paint,
    BiConsumer<? super Graphics2D, double[]> paintBoundaries,
    Dimension imageSize,
    String goldenImageName,
    int[] scales
  ) {
  }

  static void testGoldenImages(Painter2DCase painterCase) {
    ImageComparator comparator = new ImageComparator(
      new AASmootherComparator(0.15, 0.5, Color.BLACK));

    // 1) IDE-HiDPI
    for (int scale : painterCase.scales()) testGolden(painterCase, comparator, scale, false);

    // 2) JRE-HiDPI
    for (int scale : painterCase.scales()) testGolden(painterCase, comparator, scale, true);

    // 3) Boundary values
    supplyGraphics(2, 10, 10, g -> testBoundaries(painterCase, g));
  }

  private static void testGolden(Painter2DCase painterCase, ImageComparator comparator, int scale, boolean jreHiDPIEnabled) {
    overrideJreHiDPIEnabled(jreHiDPIEnabled);
    float scale1 = jreHiDPIEnabled ? 1 : scale;
    JBUIScale.setUserScaleFactor(scale1);

    BufferedImage image = supplyGraphics(scale, painterCase.imageSize().width, painterCase.imageSize().height, painterCase.paint());

    //saveImage(image, getGoldenImagePath(painterCase, scale)); // uncomment to recreate golden image

    compare(image, loadImage(getGoldenImagePath(painterCase, scale)), comparator, scale);
  }

  static BufferedImage supplyGraphics(double scale, int width, int height, Function<? super Graphics2D, Void> consumeGraphics) {
    @SuppressWarnings("UndesirableClassUsage")
    BufferedImage image = new BufferedImage((int)ceil(width * scale), (int)ceil(height * scale), BufferedImage.TYPE_INT_ARGB);
    Graphics2D g = image.createGraphics();
    try {
      double gScale = JreHiDpiUtil.isJreHiDPIEnabled() ? scale : 1;
      g.scale(gScale, gScale);
      g.setColor(Color.white);
      g.fillRect(0, 0, image.getWidth(), image.getHeight());
      g.setColor(Color.black);

      consumeGraphics.apply(g);

      return image;
    }
    finally {
      g.dispose();
    }
  }

  private static Void testBoundaries(Painter2DCase painterCase, Graphics2D g) {
    double[][] values = {
      {0, 0, 0, 0},
      {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE},
      {-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE},
    };
    for (double[] v : values) painterCase.paintBoundaries().accept(g, v);
    return null;
  }

  static void compare(BufferedImage img1, BufferedImage img2, ImageComparator comparator, double scale) {
    comparator.compareAndAssert(img1, img2, "images mismatch: JreHiDPIEnabled=" +
                                            JreHiDpiUtil.isJreHiDPIEnabled() + "; scale=" + scale + "; ");
  }

  private static Path getGoldenImagePath(Painter2DCase painterCase, int scale) {
    return Path.of(PlatformTestUtil.getPlatformTestDataPath() +
           "ui/paint/" + painterCase.goldenImageName() +
           (scale > 1 && JreHiDpiUtil.isJreHiDPIEnabled() ? "_hd@" : "@") +
           scale + "x.png");
  }
}
