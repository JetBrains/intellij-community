// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl;

import com.intellij.ide.ui.UISettings;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Caret;
import com.intellij.openapi.editor.CaretModel;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.HighlighterColors;
import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.ex.RangeHighlighterEx;
import com.intellij.openapi.editor.ex.util.EditorUIUtil;
import com.intellij.openapi.editor.ex.util.EditorUtil;
import com.intellij.openapi.editor.ex.util.LexerEditorHighlighter;
import com.intellij.openapi.editor.impl.caret.model.CaretRepaintMetrics;
import com.intellij.openapi.editor.impl.view.DefaultBackgrounds;
import com.intellij.openapi.editor.impl.view.EditorPainter;
import com.intellij.openapi.editor.impl.view.FontLayoutService;
import com.intellij.openapi.editor.impl.view.IterationState;
import com.intellij.openapi.editor.impl.view.TextFontsKey;
import com.intellij.openapi.editor.markup.EffectType;
import com.intellij.openapi.editor.markup.FontFamilies;
import com.intellij.openapi.editor.markup.FontSizeEm;
import com.intellij.openapi.editor.markup.HighlighterLayer;
import com.intellij.openapi.editor.markup.HighlighterTargetArea;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.editor.markup.TextAttributesEffectsBuilder;
import com.intellij.openapi.editor.registry.EditorRegistry;
import com.intellij.ui.EditorTextField;
import com.intellij.ui.Gray;
import com.intellij.ui.IslandsState;
import com.intellij.ui.JBColor;
import com.intellij.ui.paint.PaintUtil;
import com.intellij.ui.scale.JBUIScale;
import com.intellij.ui.scale.ScaleContext;
import com.intellij.util.Processor;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.ImageUtil;
import com.intellij.util.ui.StartupUiUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.Toolkit;
import java.awt.geom.AffineTransform;
import java.awt.geom.GeneralPath;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.awt.image.VolatileImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * @author Pavel Fatin
 */
@ApiStatus.Internal
public final class ImmediatePainter {
  private static final Logger LOG = Logger.getInstance(ImmediatePainter.class);
  private static final int DEBUG_PAUSE_DURATION = 1000;

  private final EditorImpl myEditor;
  private Image myImage;
  private BufferedImage myDeviceImage;

  ImmediatePainter(EditorImpl editor) {
    myEditor = editor;
    EditorUtil.disposeWithEditor(
      editor,
      () -> {
        if (myImage != null) {
          myImage.flush();
        }
        if (myDeviceImage != null) {
          myDeviceImage.flush();
        }
      }
    );
  }

  boolean paint(final Graphics g, final EditorActionPlan plan) {
    if (EditorRegistry.current().isZeroLatencyRenderingEnabled() && canPaintImmediately(myEditor)) {
      if (plan.getCaretShift() != 1) return false;

      final List<EditorActionPlan.Replacement> replacements = plan.getReplacements();
      if (replacements.size() != 1) return false;

      final EditorActionPlan.Replacement replacement = replacements.getFirst();
      if (replacement.getText().length() != 1) return false;

      final int caretOffset = replacement.getBegin();
      final char c = replacement.getText().charAt(0);
      try {
        return paintImmediately((Graphics2D)g, caretOffset, c);
      }
      catch (Exception e) {
        LOG.error(e);
      }
    }
    return false;
  }

  private static boolean canPaintImmediately(final EditorImpl editor) {
    final CaretModel caretModel = editor.getCaretModel();
    final Caret caret = caretModel.getPrimaryCaret();
    final Document document = editor.getDocument();

    return document instanceof DocumentImpl &&
           editor.getHighlighter() instanceof LexerEditorHighlighter &&
           !(editor.getComponent().getParent() instanceof EditorTextField) &&
           !editor.getSelectionModel().hasSelection() &&
           caretModel.getCaretCount() == 1 &&
           !isInVirtualSpace(editor, caret) &&
           !isInsertion(document, caret.getOffset()) &&
           !caret.isAtRtlLocation() &&
           !caret.isAtBidiRunBoundary() &&
           noBorderEffectPainted(editor, caret) &&
           !editor.myView.hasLetterSpacing() &&
           !editor.myView.isOverhungByOtherLines(caret.getVisualPosition().line) &&
           !isTallLine(editor, caret.getVisualPosition().line);
  }

  /**
   * Tells whether {@code visualLine} is taller than its text row.
   * The immediate paint covers the text row only, and the caret spans the line box.
   */
  private static boolean isTallLine(EditorImpl editor, int visualLine) {
    return editor.getView().getLineRooms().room(visualLine).isTallLine();
  }

  private static boolean isInVirtualSpace(final Editor editor, final Caret caret) {
    return caret.getLogicalPosition().compareTo(editor.offsetToLogicalPosition(caret.getOffset())) != 0;
  }

  private static boolean isInsertion(final Document document, final int offset) {
    return offset < document.getTextLength() && document.getCharsSequence().charAt(offset) != '\n';
  }

  private static boolean noBorderEffectPainted(EditorEx editor, Caret caret) {
    int offset = caret.getOffset();
    EditorColorsScheme colorsScheme = editor.getColorsScheme();
    return editor.getMarkupModel().processRangeHighlightersOverlappingWith(offset, offset, h -> {
      TextAttributes attrs = h.getTextAttributes(colorsScheme);
      return attrs == null || !attrs.hasEffects() ||
             TextAttributesEffectsBuilder.create(attrs).getEffectDescriptor(TextAttributesEffectsBuilder.EffectSlot.FRAME_SLOT) == null;
    });
  }

  /// Paints the typed character and the caret. Gives false when it paints nothing.
  ///
  /// @noinspection GraphicsSetClipInspection
  private boolean paintImmediately(final Graphics2D g, final int offset, final char c2) {
    EditorImpl editor = myEditor;
    Document document = editor.getElfDocument();
    LexerEditorHighlighter highlighter = (LexerEditorHighlighter)myEditor.getHighlighter();
    SettingsSnapshot settings = editor.getSettingsSnapshot();
    EditorStateSnapshot state = editor.getStateSnapshot();
    Color defaultBackground = editor.getBackgroundColor(state);
    boolean isBlockCursor = state.isInsertMode() == settings.isBlockCursor();
    boolean isSmoothCaretMovement = settings.isSmoothCaretMovement();
    int lineHeight = editor.getLineHeight();
    int ascent = editor.getAscent();
    CaretRepaintMetrics metrics = editor.myView.getCaretRepaintMetrics();
    int caretHeight = metrics.caretHeight;
    int topOverhang = metrics.caretTopOverhang;

    char c1 = offset == 0 ? ' ' : document.getImmutableCharSequence().charAt(offset - 1);

    List<TextAttributes> attributes;
    try {
      attributes = highlighter.getAttributesForPreviousAndTypedChars(document, offset, c2);
    }
    catch (Exception e) {
      throw new RuntimeException("Error calculating attributes, highlighter: " + highlighter + ", offset: " + offset + ", document length" +
                                 document.getTextLength() + ", highlighter's last offset:" + highlighter.getSegments().getLastValidOffset(),
                                 e);
    }
    final Color typedSyntaxBackground = attributes.get(1).getBackgroundColor();
    final AfterLineEnd afterLineEnd = updateAttributes(editor, offset, attributes, defaultBackground);
    final Color backgroundAfterLineEnd = afterLineEnd.background();

    final TextAttributes attributes1 = attributes.get(0);
    final TextAttributes attributes2 = attributes.get(1);

    if (!(canRender(attributes1) && canRender(attributes2))) {
      return false;
    }
    boolean backgroundsRenderable = canRenderBackgrounds(
      editor,
      attributes1,
      attributes2,
      afterLineEnd,
      typedSyntaxBackground,
      defaultBackground
    );
    if (!backgroundsRenderable) {
      return false;
    }

    FontLayoutService fontLayoutService = FontLayoutService.getInstance();
    final float width1 = fontLayoutService.charWidth2D(editor.getFontMetrics(attributes1.getFontType()), c1);
    final float width2 = fontLayoutService.charWidth2D(editor.getFontMetrics(attributes2.getFontType()), c2);

    final Font font1 = EditorUtil.fontForChar(c1, attributes1.getFontType(), editor).getFont();
    final Font font2 = EditorUtil.fontForChar(c2, attributes2.getFontType(), editor).getFont();

    final Point2D p2 = editor.offsetToPoint2D(offset);
    float p2x = (float)p2.getX();
    int p2y = (int)p2.getY();

    Caret caret = editor.getCaretModel().getPrimaryCaret();
    //noinspection ConstantConditions
    final float caretWidth = isBlockCursor ? editor.getCaretLocations(false).getFirst().getWidth()
                                         : JBUIScale.scale(caret.getVisualAttributes().getWidth(settings.getLineCursorWidth())) * myEditor.getScale();
    final float caretShift = isBlockCursor ? 0 : caretWidth <= 1 ? 0 : 1 / JBUIScale.sysScale(g);
    final Rectangle2D caretRectangle = new Rectangle2D.Float(p2x + width2 - caretShift, p2y - topOverhang,
                                                             caretWidth, caretHeight);

    // a buffer has no pixels of the window, so the backgrounds must cover each pixel of the clip.
    // the clip starts at the previous character or to its right, and the backgrounds start at the clip or to its left.
    final float clipStart = Math.max(p2x > editor.getContentInsets().left ? p2x - caretShift : p2x, p2x - width1);
    final float clipStartX = (float)PaintUtil.alignToInt(clipStart, g, PaintUtil.RoundingMode.FLOOR);
    final float backgroundStartX = Math.min(p2x - width1, clipStartX);

    final float rectangle2End = (float)PaintUtil.alignToInt(p2x + width2 + caretWidth - caretShift, g, PaintUtil.RoundingMode.CEIL);
    final Rectangle2D rectangle1 = new Rectangle2D.Float(backgroundStartX, p2y, p2x - backgroundStartX, lineHeight);
    final Rectangle2D rectangle2 = new Rectangle2D.Float(p2x, p2y, width2, lineHeight);
    final Rectangle2D afterLineEndRectangle = new Rectangle2D.Float(p2x + width2, p2y, rectangle2End - p2x - width2, lineHeight);
    final Rectangle2D backgroundRectangle = new Rectangle2D.Float(backgroundStartX, p2y, rectangle2End - backgroundStartX, lineHeight);

    final Consumer<Graphics2D> paintCaret = graphics -> {
      if (isBlockCursor) {
        fillRect(graphics, caretRectangle, getCaretColor(editor));
      } else {
        paintCaretBar(graphics, caretRectangle, getCaretColor(editor));
      }
    };

    final Consumer<Graphics2D> painter = graphics -> {
      EditorUIUtil.setupAntialiasing(graphics);
      graphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, UISettings.getEditorFractionalMetricsHint());

      EditorPainter.fillRectExact(graphics, backgroundRectangle, defaultBackground);
      if (!attributes1.getBackgroundColor().equals(defaultBackground)) {
        EditorPainter.fillRectExact(graphics, rectangle1, attributes1.getBackgroundColor());
      }
      if (!attributes2.getBackgroundColor().equals(defaultBackground)) {
        EditorPainter.fillRectExact(graphics, rectangle2, attributes2.getBackgroundColor());
      }
      if (!backgroundAfterLineEnd.equals(defaultBackground)) {
        EditorPainter.fillRectExact(graphics, afterLineEndRectangle, backgroundAfterLineEnd);
      }
      drawChar(graphics, c1, p2x - width1, p2y + ascent, font1, attributes1.getForegroundColor());
      drawChar(graphics, c2, p2x, p2y + ascent, font2, attributes2.getForegroundColor());

      if (!isSmoothCaretMovement) paintCaret.accept(graphics);
    };

    final Shape originalClip = g.getClip();

    float clipEndX = (float)PaintUtil.alignToInt(p2x + width2 - caretShift + caretWidth,
                                                 g, PaintUtil.RoundingMode.CEIL);
    if (clipEndX > editor.getContentComponent().getWidth()) {
      // we cannot paint beyond component bounds (this will go beyond dev clip in graphics anyway)
      return false;
    }

    g.setClip(new Rectangle2D.Float(clipStartX, p2y, clipEndX - clipStartX, lineHeight));
    EditorRegistry registry = EditorRegistry.current();
    if (registry.isZeroLatencyDoubleBufferingEnabled()) {
      paintBuffered(g, painter);
    }
    else {
      painter.accept(g);
    }

    g.setClip(originalClip);

    if (registry.isZeroLatencyPipelineFlushEnabled()) {
      Toolkit.getDefaultToolkit().sync();
    }

    if (registry.isZeroLatencyDebugEnabled()) {
      pause();
    }
    return true;
  }

  /**
   * Whether this painter can draw text with these attributes.
   * It draws with the editor fonts at the editor font size only, so it skips font families and a font size other than 1 em.
   */
  private static boolean canRender(final TextAttributes attributes) {
    return (attributes.getEffectType() != EffectType.BOXED || attributes.getEffectColor() == null) &&
           attributes.getFontFamilies() == null &&
           TextFontsKey.effectiveSize(attributes.getFontSizeEm()) == null;
  }

  /**
   * Whether this painter can draw these backgrounds of the previous character, the typed character and the area after the
   * line end. It fills straight rectangles, so it skips a change of the background color while the editor rounds the
   * highlighting. It paints no stub, so while the editor ends the highlighting at the text, it skips a highlighter
   * background over the line break and a syntax background of the typed character.
   */
  private static boolean canRenderBackgrounds(
    EditorImpl editor,
    TextAttributes previous,
    TextAttributes typed,
    AfterLineEnd afterLineEnd,
    @Nullable Color typedSyntaxBackground,
    Color defaultBackground
  ) {
    if (editor.isHuggingHighlighting()
        && (afterLineEnd.exactRangeBackground()
            || isSyntaxBackground(editor, typedSyntaxBackground, defaultBackground))) {
      return false;
    }
    if (!editor.isRoundedHighlighting()) {
      return true;
    }
    Color background = typed.getBackgroundColor();
    return background.equals(previous.getBackgroundColor()) && background.equals(afterLineEnd.background());
  }

  /**
   * Says that the lexer gives this color as a background that differs from the scheme background and from
   * {@code defaultBackground}, the background of the editor.
   */
  private static boolean isSyntaxBackground(EditorImpl editor, @Nullable Color color, Color defaultBackground) {
    return color != null && !DefaultBackgrounds.of(editor, defaultBackground).isDefault(color);
  }

  /**
   * The background after the line end, and whether a background of an {@link HighlighterTargetArea#EXACT_RANGE}
   * highlighter covers the line break.
   */
  private record AfterLineEnd(Color background, boolean exactRangeBackground) {
  }

  /**
   * Paints through a buffer. Java2D paints into the buffer with the pipeline that it uses for the Swing back buffer of the
   * normal paint. Paints directly at a fractional scale when the pipeline of the editor is accelerated.
   */
  private void paintBuffered(Graphics2D graphics, Consumer<? super Graphics2D> painter) {
    Rectangle bounds = graphics.getClipBounds();
    createOrUpdateImageBuffer(myEditor.getComponent(), graphics, bounds.getSize());
    if (!PaintUtil.isFractionalScale(graphics.getTransform())) {
      paintWithDoubleBuffering(graphics, bounds, painter);
    }
    else if (isAccelerated(myImage)) {
      // the lines are not aligned to device pixels along the Y axis, so a buffer in user space shifts the text,
      // and a buffer in device pixels paints with the software pipeline
      painter.accept(graphics);
    }
    else {
      paintWithDeviceBuffering(graphics, painter);
    }
  }

  private void paintWithDoubleBuffering(Graphics2D graphics, Rectangle bounds, Consumer<? super Graphics2D> painter) {
    PaintUtil.use((Graphics2D)myImage.getGraphics(), imageGraphics -> {
      imageGraphics.translate(-bounds.x, -bounds.y);
      painter.accept(imageGraphics);
    });
    StartupUiUtil.drawImage(graphics, myImage, bounds.x, bounds.y, null);
  }

  /**
   * Paints into an opaque buffer in device pixels, and copies the buffer to {@code graphics}. Only the copy reaches
   * {@code graphics}. Java2D paints into the buffer with the software pipeline. It uses the same pipeline for the Swing back
   * buffer when the pipeline of the editor is not accelerated.
   */
  private void paintWithDeviceBuffering(Graphics2D graphics, Consumer<? super Graphics2D> painter) {
    AffineTransform transform = graphics.getTransform();
    Rectangle bounds = transform.createTransformedShape(graphics.getClip()).getBounds();
    if (myDeviceImage == null || !isLargeEnough(myDeviceImage, bounds.getSize())) {
      myDeviceImage = ImageUtil.createImage(
        ScaleContext.createIdentity(),
        bounds.width,
        bounds.height,
        BufferedImage.TYPE_INT_RGB,
        PaintUtil.RoundingMode.ROUND
      );
    }
    BufferedImage image = myDeviceImage;
    PaintUtil.use(image.createGraphics(), imageGraphics -> {
      imageGraphics.translate(-bounds.x, -bounds.y);
      imageGraphics.transform(transform);
      painter.accept(imageGraphics);
    });
    PaintUtil.useCopy(graphics, deviceGraphics -> {
      deviceGraphics.setTransform(new AffineTransform());
      deviceGraphics.drawImage(image, bounds.x, bounds.y, null);
    });
  }

  /**
   * Whether Java2D paints into {@code image} with an accelerated pipeline.
   */
  private static boolean isAccelerated(Image image) {
    return image instanceof VolatileImage volatileImage && volatileImage.getCapabilities().isAccelerated();
  }

  private void createOrUpdateImageBuffer(final JComponent component, final Graphics2D graphics, final Dimension size) {
    if (ApplicationManager.getApplication().isUnitTestMode()) {
      if (myImage == null || !isLargeEnough(myImage, size)) {
        int width = (int) Math.ceil(PaintUtil.alignToInt(size.width, graphics, PaintUtil.RoundingMode.CEIL));
        int height = (int) Math.ceil(PaintUtil.alignToInt(size.height, graphics, PaintUtil.RoundingMode.CEIL));
        myImage = ImageUtil.createImage(width, height, BufferedImage.TYPE_INT_RGB);
      }
    }
    else {
      if (myImage == null) {
        myImage = component.createVolatileImage(size.width, size.height);
      }
      else if (!isLargeEnough(myImage, size) || !ImageUtil.isVolatileImageValid((VolatileImage)myImage, component.getGraphicsConfiguration())) {
        myImage.flush();
        myImage = component.createVolatileImage(size.width, size.height);
      }
    }
  }

  private static boolean isLargeEnough(final Image image, final Dimension size) {
    final int width = image.getWidth(null);
    final int height = image.getHeight(null);
    if (width == -1 || height == -1) {
      throw new IllegalArgumentException("Image size is undefined");
    }
    return width >= size.width && height >= size.height;
  }

  private static void paintCaretBar(final Graphics2D g, final Rectangle2D r, final Color color) {
    double w = r.getWidth(), h = r.getHeight();
    double x = r.getX(), y = r.getY();

    var old = g.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g.setColor(color);

    var caretShape = new GeneralPath();
    float radius = IslandsState.Companion.isEnabled() ? (float)(r.getWidth() / 2) : 0.0f;

    caretShape.moveTo(r.getX(), r.getY() + radius);
    caretShape.quadTo(x, y, x + radius, y);
    caretShape.lineTo(x + w - radius, y);
    caretShape.quadTo(x + w, y, x + w, y + radius);
    caretShape.lineTo(x + w, y + h - radius);
    caretShape.quadTo(x + w, y + h, x + w - radius, y + h);
    caretShape.lineTo(x + radius, y + h);
    caretShape.quadTo(x, y + h, x, y + h - radius);

    caretShape.closePath();
    g.fill(caretShape);

    if (old != null) {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, old);
    }
  }

  private static void fillRect(final Graphics2D g, final Rectangle2D r, final Color color) {
    g.setColor(color);
    g.fill(r);
  }

  private static void drawChar(final Graphics2D g,
                               final char c,
                               final float x, final float y,
                               final Font font, final Color color) {
    g.setFont(font);
    g.setColor(color);
    g.drawString(String.valueOf(c), x, y);
  }

  private static Color getCaretColor(final Editor editor) {
    Color overriddenColor = editor.getCaretModel().getPrimaryCaret().getVisualAttributes().getColor();
    if (overriddenColor != null) return overriddenColor;
    final Color caretColor = editor.getColorsScheme().getColor(EditorColors.CARET_COLOR);
    return caretColor == null ? new JBColor(Gray._0, Gray._255) : caretColor;
  }

  private static AfterLineEnd updateAttributes(
    final EditorImpl editor,
    final int offset,
    final List<? extends TextAttributes> attributes,
    final Color defaultBackground
  ) {
    final List<RangeHighlighterEx> list1 = new ArrayList<>();
    final List<RangeHighlighterEx> list2 = new ArrayList<>();
    final List<RangeHighlighterEx> afterLineEndHighlighters = new ArrayList<>();

    final Processor<RangeHighlighterEx> processor = highlighter -> {
      if (!highlighter.isValid()) return true;

      final boolean isLineHighlighter = highlighter.getTargetArea() == HighlighterTargetArea.LINES_IN_RANGE;

      if (isLineHighlighter || highlighter.getEndOffset() > offset) {
        afterLineEndHighlighters.add(highlighter);
      }

      if (isLineHighlighter || highlighter.getStartOffset() < offset) {
        list1.add(highlighter);
      }

      if (isLineHighlighter || highlighter.getEndOffset() > offset ||
          (highlighter.getEndOffset() == offset && (highlighter.isGreedyToRight()))) {
        list2.add(highlighter);
      }

      return true;
    };

    editor.getFilteredDocumentMarkupModel().processRangeHighlightersOverlappingWith(Math.max(0, offset - 1), offset, processor);
    editor.getEditorModel().getEditorMarkupModel().processRangeHighlightersOverlappingWith(Math.max(0, offset - 1), offset, processor);

    updateAttributes(editor, attributes.get(0), list1, defaultBackground);
    updateAttributes(editor, attributes.get(1), list2, defaultBackground);
    var afterLineEndAttributes = new TextAttributes();
    updateAttributes(editor, afterLineEndAttributes, afterLineEndHighlighters, defaultBackground);
    boolean exactRangeBackground = false;
    for (RangeHighlighterEx highlighter : afterLineEndHighlighters) {
      if (highlighter.getTargetArea() == HighlighterTargetArea.EXACT_RANGE) {
        TextAttributes highlighterAttributes = highlighter.getTextAttributes(editor.getColorsScheme());
        if (highlighterAttributes != null && highlighterAttributes.getBackgroundColor() != null) {
          exactRangeBackground = true;
        }
      }
    }
    return new AfterLineEnd(afterLineEndAttributes.getBackgroundColor(), exactRangeBackground);
  }

  // TODO Unify with com.intellij.openapi.editor.impl.view.IterationState.setAttributes
  private static void updateAttributes(final EditorImpl editor,
                                       final TextAttributes attributes,
                                       final List<? extends RangeHighlighterEx> highlighters,
                                       final Color defaultBackground) {
    if (highlighters.size() > 1) {
      ContainerUtil.quickSort(highlighters, IterationState.createByLayerThenByAttributesComparator(editor.getColorsScheme()));
    }

    TextAttributes syntax = attributes;
    TextAttributes caretRow = editor.getCaretModel().getTextAttributes();

    final int size = highlighters.size();

    for (int i = 0; i < size; i++) {
      RangeHighlighterEx highlighter = highlighters.get(i);
      if (highlighter.getTextAttributes(editor.getColorsScheme()) == TextAttributes.ERASE_MARKER) {
        syntax = null;
      }
    }

    final List<TextAttributes> cachedAttributes = new ArrayList<>();
    FontSizeEm fontSizeEm = null; // only forced attributes support a font size in em now, see FontSizeEm

    for (int i = 0; i < size; i++) {
      RangeHighlighterEx highlighter = highlighters.get(i);

      if (caretRow != null && highlighter.getLayer() < HighlighterLayer.CARET_ROW) {
        cachedAttributes.add(caretRow);
        caretRow = null;
      }

      if (syntax != null && highlighter.getLayer() < HighlighterLayer.SYNTAX) {
        cachedAttributes.add(syntax);
        syntax = null;
      }

      TextAttributes textAttributes = highlighter.getTextAttributes(editor.getColorsScheme());
      if (textAttributes != null && textAttributes != TextAttributes.ERASE_MARKER) {
        cachedAttributes.add(textAttributes);
        if (fontSizeEm == null) {
          fontSizeEm = highlighter.getForcedFontSizeEm();
        }
      }
    }

    if (caretRow != null) cachedAttributes.add(caretRow);
    if (syntax != null) cachedAttributes.add(syntax);

    Color foreground = null;
    Color background = null;
    Color effect = null;
    EffectType effectType = null;
    int fontType = Font.PLAIN;
    FontFamilies fontFamilies = null;

    for (int i = 0; i < cachedAttributes.size(); i++) {
      TextAttributes attrs = cachedAttributes.get(i);

      if (foreground == null) {
        foreground = attrs.getForegroundColor();
      }

      if (background == null) {
        background = attrs.getBackgroundColor();
      }

      if (fontType == Font.PLAIN) {
        fontType = attrs.getFontType();
      }

      if (fontFamilies == null) {
        fontFamilies = attrs.getFontFamilies();
      }

      if (effect == null) {
        effect = attrs.getEffectColor();
        effectType = attrs.getEffectType();
      }
    }

    if (foreground == null) foreground = editor.getForegroundColor();
    if (background == null) background = defaultBackground;
    if (effectType == null) effectType = EffectType.BOXED;
    TextAttributes defaultAttributes = editor.getColorsScheme().getAttributes(HighlighterColors.TEXT);
    if (fontType == Font.PLAIN) fontType = defaultAttributes == null ? Font.PLAIN : defaultAttributes.getFontType();

    Objects.requireNonNull(attributes).setAttributes(foreground, background, effect, null, effectType, fontType);
    attributes.setFontFamilies(fontFamilies);
    attributes.setFontSizeEm(fontSizeEm);
  }

  private static void pause() {
    try {
      Thread.sleep(DEBUG_PAUSE_DURATION);
    }
    catch (InterruptedException e) {
      // ...
    }
  }
}
