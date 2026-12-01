// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.editor.impl;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.ide.ui.AntialiasingType;
import com.intellij.ide.ui.UISettings;
import com.intellij.mock.MockFocusManager;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.colors.EditorColorsUtil;
import com.intellij.openapi.editor.colors.impl.FontPreferencesImpl;
import com.intellij.openapi.editor.ex.EditorSettingsExternalizable;
import com.intellij.openapi.editor.impl.view.FontLayoutService;
import com.intellij.openapi.editor.markup.HighlighterTargetArea;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.platform.testFramework.core.FileComparisonFailedError;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.EditorTestFixture;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.Graphics2DDelegate;
import com.intellij.ui.paint.PaintUtil;
import com.intellij.ui.scale.ScaleContext;
import com.intellij.util.ui.ImageUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestInfo;

import javax.imageio.ImageIO;
import javax.swing.JComponent;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.KeyboardFocusManager;
import java.awt.Shape;
import java.awt.font.GlyphVector;
import java.awt.image.BufferedImage;
import java.awt.image.ImageObserver;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static com.intellij.openapi.editor.impl.EditorModelFixtureKt.editorModelFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightModuleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;

public abstract class ImmediatePainterTestCase {
  @SuppressWarnings("deprecation")
  protected static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<EditorModelFixture> editorFixture = editorModelFixture(codeInsightModuleFixture(projectFixture));

  protected EditorModelFixture myFixture;

  private String myTestMethodName;
  private String myDefaultFontName;
  private int myDefaultFontSize;
  private float myDefaultLineSpacing;
  private Color myDefaultCaretColor;
  private KeyboardFocusManager myDefaultFocusManager;
  private AntialiasingType myDefaultAntiAliasing;
  private boolean myDefaultSmoothCaretBlinking;
  private boolean myDefaultSmoothCaretMovement;
  private Boolean myDefaultRoundedHighlighting;
  private Boolean myDefaultHuggingHighlighting;

  @BeforeEach
  void setUpImmediatePainterTestCase(TestInfo testInfo) {
    myFixture = editorFixture.get();
    myTestMethodName = testInfo.getTestMethod().orElseThrow().getName();

    EdtTestUtil.runInEdtAndWait(() -> {
      EditorColorsScheme defaultColorScheme = getDefaultColorScheme();
      myDefaultFontName = defaultColorScheme.getEditorFontName();
      myDefaultFontSize = defaultColorScheme.getEditorFontSize();
      myDefaultLineSpacing = defaultColorScheme.getLineSpacing();
      myDefaultCaretColor = defaultColorScheme.getColor(EditorColors.CARET_COLOR);
      myDefaultFocusManager = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      myDefaultAntiAliasing = UISettings.getInstance().getEditorAAType();

      var settings = EditorSettingsExternalizable.getInstance();
      myDefaultSmoothCaretBlinking = settings.isSmoothBlinkCaret();
      myDefaultSmoothCaretMovement = settings.isSmoothCaretMovement();
      myDefaultRoundedHighlighting = settings.getRoundedHighlightingOption();
      myDefaultHuggingHighlighting = settings.getHuggingHighlightingOption();

      FontLayoutService.setInstance(null);

      // Disable smooth caret features for pixel-perfect rendering
      settings.setSmoothBlinkCaret(false);
      settings.setSmoothCaretMovement(false);

      setZeroLatencyRenderingEnabled(true);
      setDoubleBufferingEnabled(true);

      setFont(Font.MONOSPACED, 14);
      setLineSpacing(1.3F);
      setEditorAntialiasing(AntialiasingType.GREYSCALE);
    });
  }

  @AfterEach
  void tearDownImmediatePainterTestCase() {
    EdtTestUtil.runInEdtAndWait(() -> {
      getDefaultColorScheme().setEditorFontName(myDefaultFontName);
      getDefaultColorScheme().setEditorFontSize(myDefaultFontSize);
      getDefaultColorScheme().setLineSpacing(myDefaultLineSpacing);
      getDefaultColorScheme().setColor(EditorColors.CARET_COLOR, myDefaultCaretColor);
      KeyboardFocusManager.setCurrentKeyboardFocusManager(myDefaultFocusManager);
      setEditorAntialiasing(myDefaultAntiAliasing);

      com.intellij.openapi.editor.ex.EditorSettingsExternalizable settings =
        com.intellij.openapi.editor.ex.EditorSettingsExternalizable.getInstance();
      settings.setSmoothBlinkCaret(myDefaultSmoothCaretBlinking);
      settings.setSmoothCaretMovement(myDefaultSmoothCaretMovement);
      settings.setRoundedHighlightingOption(myDefaultRoundedHighlighting);
      settings.setHuggingHighlightingOption(myDefaultHuggingHighlighting);
    });
  }

  /**
   * Sets the editor antialiasing through {@link UISettings}, and waits on the EDT until it reads it. The setter launches
   * a write of a settings key, which applies later. The events of the wait let the editors react to the change.
   */
  protected static void setEditorAntialiasing(@NotNull AntialiasingType antialiasing) {
    UISettings.getInstance().setEditorAAType(antialiasing);
    PlatformTestUtil.waitWithEventsDispatching("UISettings reads the editor antialiasing " + antialiasing,
                                               () -> UISettings.getInstance().getEditorAAType() == antialiasing, 10);
  }

  protected @NotNull String getName() {
    return myTestMethodName;
  }

  protected void assertRenderedCorrectly(int offset, char c) throws IOException {
    Dimension size = prepareTyping(offset);
    BufferedImage image = ImageUtil.createImage(size.width, size.height, BufferedImage.TYPE_INT_RGB);
    assertRenderedCorrectly(c, image, image.createGraphics());
  }

  /**
   * Types {@code c} at {@code offset} at once on a graphics with the device scale {@code scale}, first directly and then
   * through the buffer. Asserts that the direct paint changes pixels, and that the buffer gives the pixels of the direct paint.
   */
  protected void assertBufferedLikeDirect(int offset, char c, double scale) throws IOException {
    Dimension size = prepareTyping(offset);
    EditorImpl editor = (EditorImpl)myFixture.getEditor();
    BufferedImage image = createDeviceImage(size, scale);
    Graphics2D graphics = image.createGraphics();
    try {
      graphics.scale(scale, scale);
      editor.getContentComponent().paint(graphics);
      BufferedImage before = copy(image);
      BufferedImage direct = paintImmediately(editor, graphics, image, before, c, false);
      BufferedImage buffered = paintImmediately(editor, graphics, image, before, c, true);
      if (hasSameContents(direct, before)) {
        fail("Nothing painted at once", before, direct);
      }
      assertEqual(buffered, direct);
    }
    finally {
      graphics.dispose();
      setDoubleBufferingEnabled(true);
    }
  }

  /**
   * Puts {@code before} into {@code image}, types {@code c} at once with or without the double buffering, and gives a copy
   * of {@code image}.
   */
  private static @NotNull BufferedImage paintImmediately(
    @NotNull EditorImpl editor,
    @NotNull Graphics2D graphics,
    @NotNull BufferedImage image,
    @NotNull BufferedImage before,
    char c,
    boolean buffered
  ) {
    setDoubleBufferingEnabled(buffered);
    image.setData(before.getRaster());
    editor.processKeyTypedImmediately(c, graphics, editor.getDataContext());
    return copy(image);
  }

  /**
   * Types {@code c} at {@code offset} at once on a graphics with the device scale {@code scale}. Gives the names of the text
   * draws, the fills and the image draws that reach this graphics.
   */
  protected @NotNull List<String> recordImmediateDraws(int offset, char c, double scale) {
    Dimension size = prepareTyping(offset);
    EditorImpl editor = (EditorImpl)myFixture.getEditor();
    BufferedImage image = createDeviceImage(size, scale);
    Graphics2D graphics = image.createGraphics();
    List<String> draws = new ArrayList<>();
    try {
      graphics.scale(scale, scale);
      editor.getContentComponent().paint(graphics);
      editor.processKeyTypedImmediately(c, new DrawRecorder(graphics, draws), editor.getDataContext());
    }
    finally {
      graphics.dispose();
    }
    return draws;
  }

  /**
   * Puts the caret at {@code offset}, gives the focus to the editor, and gives the size of the editor component.
   */
  private @NotNull Dimension prepareTyping(int offset) {
    Editor editor = myFixture.getEditor();
    editor.getCaretModel().getPrimaryCaret().moveToOffset(offset);
    JComponent editorComponent = editor.getContentComponent();
    Dimension size = editorComponent.getPreferredSize();
    editorComponent.setSize(size);
    KeyboardFocusManager.setCurrentKeyboardFocusManager(new MockFocusManager(editorComponent));
    return size;
  }

  /**
   * Creates an image of the device pixels that the component of {@code size} covers fully at the device scale {@code scale}.
   */
  private static @NotNull BufferedImage createDeviceImage(@NotNull Dimension size, double scale) {
    return ImageUtil.createImage(
      ScaleContext.createIdentity(),
      size.width * scale,
      size.height * scale,
      BufferedImage.TYPE_INT_RGB,
      PaintUtil.RoundingMode.FLOOR
    );
  }

  private void assertRenderedCorrectly(char c, BufferedImage image, Graphics2D graphics) throws IOException {
    Editor editor = myFixture.getEditor();
    JComponent editorComponent = editor.getContentComponent();

    BufferedImage immediateImage;

    DataContext dataContext = ((EditorImpl)editor).getDataContext();

    try {
      editorComponent.paint(graphics);
      ((EditorImpl)editor).processKeyTypedImmediately(c, graphics, dataContext);
      immediateImage = copy(image);
      EditorTestFixture.runLetterTyping(c, editor, myFixture.getProject(),
                                        () -> ((EditorImpl)editor).processKeyTypedNormally(c, dataContext));
      editorComponent.paint(graphics);
    }
    finally {
      graphics.dispose();
    }

    assertEqual(immediateImage, image);
  }

  /**
   * Asserts that typing {@code c} at {@code offset} paints nothing at once, so only the normal repaint shows the char.
   */
  protected void assertNotRenderedImmediately(int offset, char c) throws IOException {
    Editor editor = myFixture.getEditor();
    editor.getCaretModel().getPrimaryCaret().moveToOffset(offset);
    JComponent editorComponent = editor.getContentComponent();
    Dimension size = editorComponent.getPreferredSize();
    editorComponent.setSize(size);
    KeyboardFocusManager.setCurrentKeyboardFocusManager(new MockFocusManager(editorComponent));
    BufferedImage image = ImageUtil.createImage(size.width, size.height, BufferedImage.TYPE_INT_RGB);
    Graphics2D graphics = image.createGraphics();
    try {
      editorComponent.paint(graphics);
      BufferedImage before = copy(image);
      ((EditorImpl)editor).processKeyTypedImmediately(c, graphics, ((EditorImpl)editor).getDataContext());
      assertEqual(image, before);
    }
    finally {
      graphics.dispose();
    }
  }

  protected void assertEqual(BufferedImage actualImage, BufferedImage expectedImage) throws IOException {
    if (expectedImage.getWidth() != actualImage.getWidth()) {
      fail("Unexpected image width", expectedImage, actualImage);
    }
    if (expectedImage.getHeight() != actualImage.getHeight()) {
      fail("Unexpected image height", expectedImage, actualImage);
    }
    if (!hasSameContents(actualImage, expectedImage)) {
      fail("Unexpected image contents", expectedImage, actualImage);
    }
  }

  /**
   * Whether each pixel of {@code expectedImage} has the color of the same pixel of {@code actualImage}.
   */
  private static boolean hasSameContents(@NotNull BufferedImage actualImage, @NotNull BufferedImage expectedImage) {
    for (int i = 0; i < expectedImage.getWidth(); i++) {
      for (int j = 0; j < expectedImage.getHeight(); j++) {
        if (expectedImage.getRGB(i, j) != actualImage.getRGB(i, j)) {
          return false;
        }
      }
    }
    return true;
  }

  private void fail(@NotNull String message,
                    @NotNull BufferedImage expectedImage,
                    @NotNull BufferedImage actualImage) throws IOException {

    File expectedImageFile = FileUtil.createTempFile(getName() + "-expected", ".png", false);
    ImageIO.write(expectedImage, "png", expectedImageFile);

    File actualImageFile = FileUtil.createTempFile(getName() + "-actual", ".png", false);
    ImageIO.write(actualImage, "png", actualImageFile);

    throw new FileComparisonFailedError(message,
                                        expectedImageFile.getAbsolutePath(), actualImageFile.getAbsolutePath(),
                                        expectedImageFile.getAbsolutePath(), actualImageFile.getAbsolutePath());
  }

  private static BufferedImage copy(BufferedImage image) {
    return new BufferedImage(image.getColorModel(),
                             image.copyData(null),
                             image.getColorModel().isAlphaPremultiplied(),
                             null);
  }
  protected void init(String text) {
    myFixture.init(text, PlainTextFileType.INSTANCE);

    myFixture.getEditor().getSettings().setAdditionalLinesCount(0);
    myFixture.getEditor().getSettings().setAdditionalColumnsCount(3);

    myFixture.getEditor().getSettings().setCaretRowShown(false);
    myFixture.getEditor().getSettings().setSmoothCaretMovement(false);
  }

  protected void addLineHighlighter(int startOffset, int endOffset, int layer, TextAttributes attributes) {
    myFixture.getEditor().getMarkupModel()
      .addRangeHighlighter(startOffset, endOffset, layer, attributes, HighlighterTargetArea.LINES_IN_RANGE);
  }

  protected RangeHighlighter addRangeHighlighter(int startOffset, int endOffset, int layer, TextAttributes attributes) {
    return myFixture.getEditor().getMarkupModel()
      .addRangeHighlighter(startOffset, endOffset, layer, attributes, HighlighterTargetArea.EXACT_RANGE);
  }

  protected void setLetterSpacing(float letterSpacing) {
    EditorColorsScheme scheme = myFixture.getEditor().getColorsScheme();
    FontPreferencesImpl preferences = new FontPreferencesImpl();
    scheme.getFontPreferences().copyTo(preferences);
    preferences.setLetterSpacing(letterSpacing);
    scheme.setFontPreferences(preferences);
  }

  protected void setCaretRowVisible(boolean visible) {
    myFixture.getEditor().getSettings().setCaretRowShown(visible);
  }

  protected void setLineCursorWidth(int width) {
    myFixture.getEditor().getSettings().setLineCursorWidth(width);
  }

  protected static void setCaretColor(Color color) {
    getDefaultColorScheme().setColor(EditorColors.CARET_COLOR, color);
  }

  protected static void setFont(String name, int size) {
    getDefaultColorScheme().setEditorFontName(name);
    getDefaultColorScheme().setEditorFontSize(size);
  }

  protected static void setLineSpacing(float lineSpacing) {
    getDefaultColorScheme().setLineSpacing(lineSpacing);
  }

  protected static EditorColorsScheme getDefaultColorScheme() {
    return EditorColorsUtil.getGlobalOrDefaultColorScheme();
  }

  protected static void setZeroLatencyRenderingEnabled(boolean enabled) {
    Registry.get("editor.zero.latency.rendering").setValue(enabled);
  }

  protected static void enableRoundedHighlighting() {
    EditorSettingsExternalizable.getInstance().setRoundedHighlightingOption(true);
  }

  protected static void enableHuggingHighlighting() {
    EditorSettingsExternalizable.getInstance().setHuggingHighlightingOption(true);
  }

  protected static void setDoubleBufferingEnabled(boolean enabled) {
    Registry.get("editor.zero.latency.rendering.double.buffering").setValue(enabled);
  }

  protected void setBlockCursor(boolean blockCursor) {
    myFixture.getEditor().getSettings().setBlockCursor(blockCursor);
  }

  protected void setFullLineHeightCursor(boolean fullLineHeightCursor) {
    myFixture.getEditor().getSettings().setFullLineHeightCursor(fullLineHeightCursor);
  }

  @NotNull
  protected static TextAttributes background(Color color) {
    return new TextAttributes(null, color, null, null, Font.PLAIN);
  }

  @NotNull
  protected static TextAttributes foreground(Color color) {
    return new TextAttributes(color, null, null, null, Font.PLAIN);
  }

  /**
   * Records the names of the text draws, the fills and the image draws that reach it or a copy of it.
   */
  private static final class DrawRecorder extends Graphics2DDelegate {
    private final List<String> draws;

    DrawRecorder(Graphics2D delegate, List<String> draws) {
      super(delegate);
      this.draws = draws;
    }

    @Override
    public @NotNull Graphics create() {
      return new DrawRecorder((Graphics2D)getDelegate().create(), draws);
    }

    @Override
    public void drawString(String s, float x, float y) {
      draws.add("drawString");
      super.drawString(s, x, y);
    }

    @Override
    public void drawString(String str, int x, int y) {
      draws.add("drawString");
      super.drawString(str, x, y);
    }

    @Override
    public void drawChars(char[] data, int offset, int length, int x, int y) {
      draws.add("drawChars");
      super.drawChars(data, offset, length, x, y);
    }

    @Override
    public void drawGlyphVector(GlyphVector g, float x, float y) {
      draws.add("drawGlyphVector");
      super.drawGlyphVector(g, x, y);
    }

    @Override
    public void fill(Shape s) {
      draws.add("fill");
      super.fill(s);
    }

    @Override
    public void fillRect(int x, int y, int width, int height) {
      draws.add("fillRect");
      super.fillRect(x, y, width, height);
    }

    @Override
    public boolean drawImage(Image img, int x, int y, ImageObserver observer) {
      draws.add("drawImage");
      return super.drawImage(img, x, y, observer);
    }
  }
}
