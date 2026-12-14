// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.editor.ex.util;

import com.intellij.ide.ui.AntialiasingType;
import com.intellij.ide.ui.UISettings;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.openapi.editor.registry.EditorRegistry;
import com.intellij.openapi.options.advanced.AdvancedSettings;
import com.intellij.openapi.util.IconLoader;
import com.intellij.ui.ColorUtil;
import com.intellij.ui.JBColor;
import com.intellij.util.IconUtil;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import javax.swing.Icon;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

public final class EditorUIUtil {

  /* This method has to be used for setting up antialiasing and rendering hints in
 * editors only.
 */
  public static void setupAntialiasing(final Graphics g) {
    Graphics2D g2d = (Graphics2D)g;
    setupTextAntialiasing(g2d);
    UISettings.setupFractionalMetrics(g2d);
  }

  @ApiStatus.Internal
  public static void setupEditorPainting(
    @NotNull Graphics2D g,
    boolean useEditorAntialiasing
  ) {
    if (useEditorAntialiasing) {
      setupTextAntialiasing(g);
    }
    else {
      UISettings.setupAntialiasing(g);
    }
    g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, UISettings.getEditorFractionalMetricsHint());
  }

  /**
   * Sets the LCD contrast and the text anti-aliasing of the editor.
   */
  private static void setupTextAntialiasing(Graphics2D g) {
    g.setRenderingHint(RenderingHints.KEY_TEXT_LCD_CONTRAST, UIUtil.getLcdContrastValue());
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, AntialiasingType.getKeyForCurrentScope(true));
  }

  /**
   * Returns the font of the line numbers of an editor with this plain font.
   */
  @ApiStatus.Internal
  public static @NotNull Font getLineNumberFont(@NotNull Font editorFont) {
    float delta = (float)AdvancedSettings.getInt("editor.gutter.linenumber.font.size.delta");
    return editorFont.deriveFont(Math.max(1f, editorFont.getSize2D() + delta));
  }

  public static void hideCursorInEditor(Editor editor) {
    if (editor instanceof EditorImpl) {
      ((EditorImpl)editor).hideCursor();
    }
  }

  public static Icon scaleIcon(Icon icon, @NotNull EditorImpl editor) {
    float scale = getEditorScaleFactor(editor);
    return scale == 1 ? icon : IconUtil.scale(icon, editor.getComponent(), scale);
  }

  /**
   * Returns true when the background of the editor color scheme is dark and the IDE theme is light, or the reverse.
   */
  @ApiStatus.Internal
  public static boolean isColorsSchemeOppositeToTheme(Editor editor) {
    return isDarkColorsScheme(editor) == JBColor.isBright();
  }

  /**
   * Returns the icon variant that matches the background of the editor color scheme.
   * When the scheme and the IDE theme are both dark or both light, it returns the icon itself.
   */
  @ApiStatus.Internal
  public static Icon getColorsSchemeIcon(Icon icon, Editor editor) {
    if (!isColorsSchemeOppositeToTheme(editor)) {
      return icon;
    }
    return IconLoader.getDarkIcon(icon, isDarkColorsScheme(editor));
  }

  /**
   * Returns true when the background of the editor color scheme is dark.
   */
  @ApiStatus.Internal
  public static boolean isDarkColorsScheme(Editor editor) {
    return ColorUtil.isDark(editor.getColorsScheme().getDefaultBackground());
  }

  public static int scaleWidth(int width, EditorImpl editor) {
    return (int)(getEditorScaleFactor(editor) * width);
  }

  private static float getEditorScaleFactor(@NotNull EditorImpl editor) {
    if (EditorRegistry.current().isGutterIconScaled()) {
      float scale = editor.getScale();
      if (Math.abs(1f - scale) > 0.10f) {
        return scale;
      }
    }
    return 1f;
  }

  private EditorUIUtil() {
  }
}
