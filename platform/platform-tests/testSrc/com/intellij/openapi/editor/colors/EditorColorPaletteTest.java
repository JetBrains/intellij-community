/*
 * Copyright 2000-2016 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.openapi.editor.colors;

import com.intellij.application.options.colors.ColorSettingsPageEP;
import com.intellij.codeHighlighting.RainbowHighlighter;
import com.intellij.lang.Language;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.options.colors.ColorSettingsPage;
import com.intellij.openapi.options.colors.pages.DefaultLanguageColorsPage;
import com.intellij.openapi.options.colors.pages.GeneralColorsPage;
import com.intellij.testFramework.ExtensionTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings("SameParameterValue")
@TestApplication
public class EditorColorPaletteTest {
  

  @Test
  public void testGetNonConflictingColor() {
    Color sampleColor = new Color(0, 0, 255);
    EditorColorPalette palette = getAllColorsPalette("Default");
    Color nonConflictingColor = palette.getClosestNonConflictingColor(sampleColor);
    assertNotNull(nonConflictingColor);
    assertTrue(palette.getColors(EditorColorPalette.ORDER_NONE).contains(sampleColor));
    assertFalse(palette.getColors(EditorColorPalette.ORDER_NONE).contains(nonConflictingColor));
  }

  @Test
  public void testResolveConflictingColor(@TestDisposable Disposable disposable) {
    ExtensionTestUtil.maskExtensions(ColorSettingsPage.EP_NAME,
                                     List.of(new GeneralColorsPage(), new DefaultLanguageColorsPage()), disposable);
    ExtensionTestUtil.maskExtensions(ColorSettingsPageEP.EP_NAME, List.of(), disposable);
    final EditorColorsScheme colorsScheme = (EditorColorsScheme)EditorColorsManager.getInstance().getScheme("Default").clone();
    final Color newColorInPalette = EditorColorPaletteFactory.getInstance().getPalette(colorsScheme, Language.ANY)
      .withBackgroundColors()
      .withForegroundColors()
      .getClosestNonConflictingColor(Color.YELLOW);

    final TextAttributes newColorAttrInPallete = new TextAttributes();
    newColorAttrInPallete.setForegroundColor(newColorInPalette);
    
    // rainbow color generator can reuse LOCAL_VARIABLE or PARAM foreground color 
    colorsScheme.setAttributes(DefaultLanguageHighlighterColors.LOCAL_VARIABLE, newColorAttrInPallete);
    checkUsed(colorsScheme, newColorInPalette, true);

    // rainbow color generator can not reuse any other foreground color
    final TextAttributes bcOrigAttr = colorsScheme.getAttributes(DefaultLanguageHighlighterColors.BLOCK_COMMENT);
    checkUsed(colorsScheme, bcOrigAttr.getForegroundColor(), false);

    final TextAttributesKey generatedRainbowKey = RainbowHighlighter.getRainbowTempKeys(colorsScheme)[0];

    // check that `generatedRainbowKey` is based on real `colorsScheme` scheme
    Color generatedColor = colorsScheme.getAttributes(generatedRainbowKey).getForegroundColor();
    assertEquals(RainbowHighlighter.testRainbowGenerateColors(colorsScheme)[0], generatedColor);

    // make BLOCK_COMMENT the same as LOCAL_VARIABLE => has conflict with non-rainbow BLOCK_COMMENT color 
    colorsScheme.setAttributes(DefaultLanguageHighlighterColors.BLOCK_COMMENT, newColorAttrInPallete);
    checkUsed(colorsScheme, newColorInPalette, false);
    // rainbow generated colors are cached:
    assertNotNull(colorsScheme.getAttributes(generatedRainbowKey));
    
    // change in colorsScheme for non-mutable key drops generated cache
    colorsScheme.setAttributes(DefaultLanguageHighlighterColors.BLOCK_COMMENT, bcOrigAttr);
    // there are no rainbow generated colors:
    assertNull(colorsScheme.getAttributes(generatedRainbowKey));  

    // resolve conflict for BLACK color (checking overflow)
    final TextAttributes blackColorAttrInPalette = new TextAttributes();
    blackColorAttrInPalette.setForegroundColor(Color.BLACK);
    colorsScheme.setAttributes(DefaultLanguageHighlighterColors.BLOCK_COMMENT, blackColorAttrInPalette);
    checkUsed(colorsScheme, Color.BLACK, false);

    // resolve conflict for WHITE color (checking overflow)
    final TextAttributes whiteColorAttrInPalette = new TextAttributes();
    whiteColorAttrInPalette.setForegroundColor(Color.WHITE);
    colorsScheme.setAttributes(DefaultLanguageHighlighterColors.BLOCK_COMMENT, whiteColorAttrInPalette);
    checkUsed(colorsScheme, Color.WHITE, false);
  }

  private static void checkUsed(@NotNull EditorColorsScheme colorsScheme, @NotNull Color testColor, boolean needToBeReused) {
    assertNotNull(testColor);
    colorsScheme.setAttributes(RainbowHighlighter.RAINBOW_COLOR_KEYS[0], RainbowHighlighter.createRainbowAttribute(testColor));
    final Color[] colors = RainbowHighlighter.testRainbowGenerateColors(colorsScheme);
    final double minimalColorDistance = 0.02;
    int i = 0;
    for (Color color : colors) {
      if (needToBeReused) {
        assertEquals(testColor, color);
        break;
      } 
      else {
        assertTrue(RainbowHighlighter.colorDistance01(testColor, color) >= minimalColorDistance,
                   i++ + ": " + testColor + " vs " + color);
      }
    }
  }

  private static void checkSchemeBackgrounds(@NotNull String schemeName, int minIntensity, int maxIntensity) {
    EditorColorsScheme defaultScheme = EditorColorsManager.getInstance().getScheme(schemeName);
    EditorColorPalette palette = EditorColorPaletteFactory.getInstance().getPalette(defaultScheme, Language.ANY).withBackgroundColors();
    Collection<Color> colors = palette.getColors(EditorColorPalette.ORDER_BY_INTENSITY);
    checkIntensity(colors, minIntensity, maxIntensity);
  }
  
  private static EditorColorPalette getAllColorsPalette(@NotNull String schemeName) {
    EditorColorsScheme defaultScheme = EditorColorsManager.getInstance().getScheme(schemeName);
    return
      EditorColorPaletteFactory.getInstance().getPalette(defaultScheme, Language.ANY)
        .withBackgroundColors()
        .withForegroundColors();
  }
  
  private static void checkIntensity(@NotNull Collection<Color> colors, int minIntensity, int maxIntensity) {
    for (Color color : colors) {
      int intensity = (color.getRed() + color.getGreen() + color.getBlue()) / 3;
      assertTrue(intensity >= minIntensity && intensity <= maxIntensity,
                 color + " doesn't fit to intensity range [" + minIntensity + ".." + maxIntensity + "]");
    }
  }
}
