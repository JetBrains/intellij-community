// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.diagnostic.PluginException;
import com.intellij.ide.plugins.PluginManager;
import com.intellij.openapi.application.AccessToken;
import com.intellij.openapi.diagnostic.Attachment;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Caret;
import com.intellij.openapi.editor.CaretModel;
import com.intellij.openapi.editor.CustomFoldRegion;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.FoldRegion;
import com.intellij.openapi.editor.HighlighterColors;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.editor.InlayModel;
import com.intellij.openapi.editor.SelectionModel;
import com.intellij.openapi.editor.VisualPosition;
import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.colors.EditorFontType;
import com.intellij.openapi.editor.colors.FontPreferences;
import com.intellij.openapi.editor.ex.DocumentText;
import com.intellij.openapi.editor.ex.DocumentTextUtil;
import com.intellij.openapi.editor.ex.FoldingModelEx;
import com.intellij.openapi.editor.ex.MarkupIterator;
import com.intellij.openapi.editor.ex.MarkupModelEx;
import com.intellij.openapi.editor.ex.RangeHighlighterEx;
import com.intellij.openapi.editor.ex.util.EditorUtil;
import com.intellij.openapi.editor.ex.util.LexerEditorHighlighter;
import com.intellij.openapi.editor.highlighter.EditorHighlighter;
import com.intellij.openapi.editor.highlighter.HighlighterIterator;
import com.intellij.openapi.editor.impl.ClipDetector;
import com.intellij.openapi.editor.impl.EditorComponentImpl;
import com.intellij.openapi.editor.impl.EditorFilteringMarkupModelEx;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.openapi.editor.impl.EditorStateSnapshot;
import com.intellij.openapi.editor.impl.FocusModeModel;
import com.intellij.openapi.editor.impl.FoldingKeys;
import com.intellij.openapi.editor.impl.FontInfo;
import com.intellij.openapi.editor.impl.SettingsSnapshot;
import com.intellij.openapi.editor.impl.SoftWrapModelImpl;
import com.intellij.openapi.editor.impl.caret.model.CaretCursor;
import com.intellij.openapi.editor.impl.caret.model.CaretRectangle;
import com.intellij.openapi.editor.impl.TabCharacterPaintMode;
import com.intellij.openapi.editor.impl.TextDrawingCallback;
import com.intellij.openapi.editor.impl.caret.model.CaretRepaintMetrics;
import com.intellij.openapi.editor.impl.softwrap.SoftWrapDrawingType;
import com.intellij.openapi.editor.impl.softwrap.SoftWrapEx;
import com.intellij.openapi.editor.impl.view.animation.EditorAnimationCacheKey;
import com.intellij.openapi.editor.impl.view.animation.EditorPainterCache;
import com.intellij.openapi.editor.markup.CustomHighlighterRenderer;
import com.intellij.openapi.editor.markup.EffectType;
import com.intellij.openapi.editor.markup.FontFamilies;
import com.intellij.openapi.editor.markup.HighlighterTargetArea;
import com.intellij.openapi.editor.markup.LineSeparatorRenderer;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.editor.markup.SeparatorPlacement;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.editor.markup.TextAttributesEffectsBuilder;
import com.intellij.openapi.editor.markup.TextAttributesEffectsBuilder.EffectDescriptor;
import com.intellij.openapi.editor.registry.EditorRegistry;
import com.intellij.openapi.extensions.PluginDescriptor;
import com.intellij.openapi.options.advanced.AdvancedSettings;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.wm.impl.IdeBackgroundUtil;
import com.intellij.ui.ColorUtil;
import com.intellij.ui.JBColor;
import com.intellij.ui.JreHiDpiUtil;
import com.intellij.ui.paint.EffectPainter;
import com.intellij.ui.paint.LinePainter2D;
import com.intellij.ui.paint.PaintUtil;
import com.intellij.ui.scale.JBUIScale;
import com.intellij.ui.scale.ScaleContext;
import com.intellij.util.IntPair;
import com.intellij.util.ObjectUtils;
import com.intellij.util.Processor;
import com.intellij.util.SlowOperations;
import com.intellij.util.SmartList;
import com.intellij.util.ui.UIUtil;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.floats.FloatConsumer;
import it.unimi.dsi.fastutil.floats.FloatList;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.SwingUtilities;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.Stroke;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static com.intellij.diagnostic.ControlFlowExceptionsKt.rethrowControlFlowException;

public final class EditorPainter implements TextDrawingCallback {

  private static final Logger LOG = Logger.getInstance(EditorPainter.class);
  /**
   * Limits the first capacity of the list of text tasks. A larger paint grows its list as usual.
   */
  private static final int MAX_TEXT_TASKS_CAPACITY = 1 << 16;

  @ApiStatus.Internal
  public static final Stroke IME_COMPOSED_TEXT_UNDERLINE_STROKE = new BasicStroke(1, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 0, new float[]{0, 2, 0, 2}, 0);

  @ApiStatus.Internal
  public static final String EDITOR_TAB_PAINTING = "editor.tab.painting";

  @SuppressWarnings("unused") // public API in api-dump.txt: a plugin outside this repository can call it
  public static int getIndentGuideShift(@NotNull Editor editor) {
    return - Session.getTabGap(Session.getWhiteSpaceScale(editor)) / 2;
  }

  /**
   * Returns the result of {@link #getIndentGuideShift(Editor)} for an editor with the font size {@code editorFontSize}.
   */
  static int getIndentGuideShift(int editorFontSize) {
    return -Session.getTabGap((float)editorFontSize / FontPreferences.DEFAULT_FONT_SIZE) / 2;
  }

  @ApiStatus.Internal
  public static boolean isMarginShown(@NotNull Editor editor) {
    return isMarginShown(editor, editor.getSettings().isRightMarginShown(), EditorRegistry.current());
  }

  static boolean isMarginShown(@NotNull Editor editor, boolean rightMarginShown, @NotNull EditorRegistry registry) {
    return rightMarginShown &&
           editor.getColorsScheme().getColor(EditorColors.RIGHT_MARGIN_COLOR) != null &&
           (registry.isRightMarginShownInReadOnlyFiles() || editor.getDocument().isWritable());
  }

  /**
   * Returns {@code true} when a registry value that the painter uses differs between the two snapshots.
   */
  @ApiStatus.Internal
  public static boolean needsRepaint(@NotNull EditorRegistry oldRegistry, @NotNull EditorRegistry newRegistry) {
    return oldRegistry.isRightMarginShownInReadOnlyFiles() != newRegistry.isRightMarginShownInReadOnlyFiles() ||
           oldRegistry.isRightMarginAdjusted() != newRegistry.isRightMarginAdjusted() ||
           oldRegistry.isFoldingHighlighted() != newRegistry.isFoldingHighlighted() ||
           oldRegistry.isOldFullHorizontalSelectionEnabled() != newRegistry.isOldFullHorizontalSelectionEnabled() ||
           oldRegistry.isCaretLineHighlightedAtCustomFold() != newRegistry.isCaretLineHighlightedAtCustomFold();
  }

  @ApiStatus.Internal
  public static void fillRectExact(Graphics2D g, Rectangle2D r, Color color) {
    var transform = g.getTransform();
    Point2D.Double topLeftPoint = new Point2D.Double(r.getX(), r.getY());
    Point2D.Double bottomRightPoint = new Point2D.Double(r.getX() + r.getWidth(), r.getY() + r.getHeight());
    Point2D topLeft = transform.transform(topLeftPoint, null);
    Point2D bottomRight = transform.transform(bottomRightPoint, null);
    int left   = (int) Math.floor(topLeft.getX());
    int top    = (int) Math.floor(topLeft.getY());
    int right  = (int) Math.ceil(bottomRight.getX());
    int bottom = (int) Math.ceil(bottomRight.getY());
    int pWidth  = right - left;
    int pHeight = bottom - top;
    if (pWidth <= 0 || pHeight <= 0) {
      return;
    }
    var oldAA = g.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
    g.setTransform(new AffineTransform());
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
    g.setColor(color);
    g.fillRect(left, top, pWidth, pHeight);
    g.setTransform(transform);
    if (oldAA != null) {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, oldAA);
    } else {
      g.getRenderingHints().remove(RenderingHints.KEY_ANTIALIASING);
    }
  }

  static float getBaseMarginWidth(@NotNull EditorViewSnapshot view, @NotNull SettingsSnapshot settings) {
    return settings.getRightMargin() * view.plainSpaceWidth();
  }

  private final EditorView myView;
  private final EditorCaretPainter myCaretPainter;
  private final EditorPainterCache myCache;
  /**
   * Shares the attributes of equal steps across the iterations of one paint. Each paint clears it at its end.
   */
  private final IterationState.AttributesCache myAttributesCache = new IterationState.AttributesCache();
  private final WhitespaceDots myWhitespaceDots = new WhitespaceDots(); // each paint starts it again
  /**
   * Gives the text tasks for each visual line of the last wide paint, rounded up, or zero before the first one.
   * The next wide paint sizes its list of text tasks with it.
   * <p>
   * A wide paint has a clip at least half as wide as the viewport. A paint of the viewport is wide, and so is a paint of
   * the lines that scrolling shows. A narrow paint, such as a caret repaint, queues only the fragments near its clip.
   * So it neither changes nor uses this value, and its list starts empty.
   */
  private int myTextTasksPerLine;

  EditorPainter(
    @NotNull EditorView view,
    @NotNull EditorCaretPainter caretPainter,
    @NotNull EditorPainterCache cache
  ) {
    myView = view;
    myCaretPainter = caretPainter;
    myCache = cache;
  }

  void paint(Graphics2D g) {
    boolean painted = myCache.paintFromCache(g);
    if (painted) {
      myCaretPainter.paintCaret(g, 0);
    } else {
      try {
        Session session = new Session(myView, myCache, myCaretPainter, myAttributesCache, myWhitespaceDots, myTextTasksPerLine, g);
        session.paint();
        myTextTasksPerLine = session.myTextTasksPerLine;
      }
      finally {
        myAttributesCache.clear();
      }
    }
  }

  void repaintCarets(@NotNull CaretCursor caretCursor) {
    myCaretPainter.repaintCarets(caretCursor);
  }

  void invalidateCache(@Nullable Rectangle clip) {
    myCache.invalidate(clip);
  }

  void prefetchCaretFrames(@NotNull List<CaretRectangle> locations, @NotNull CaretRepaintMetrics repaintMetrics, boolean forcePrefetch) {
    EditorAnimationCacheKey key = EditorAnimationCacheKey.of(locations);
    if (myCache.canCacheKey(key)) {
      List<Rectangle> rectangles = myCaretPainter.caretRectanglesForLocations(locations, repaintMetrics);
      myCache.cacheFrames(key, rectangles, forcePrefetch);
    }
  }

  @Override
  public void drawChars(
    @NotNull Graphics g,
    char @NotNull [] data,
    int start, int end, int x, int y,
    @NotNull Color color,
    @NotNull FontInfo fontInfo
  ) {
    g.setFont(fontInfo.getFont());
    g.setColor(color);
    g.drawChars(data, start, end - start, x, y);
  }

  private static final class Session {
    private final EditorView myView;
    private final EditorViewSnapshot myViewSnapshot;
    private final EditorPainterCache myCache;
    private final EditorCaretPainter myCaretPainter ;
    private final EditorImpl myEditor;
    private final EditorRegistry myRegistry;
    private final SettingsSnapshot mySettings;
    private final EditorStateSnapshot myState;
    private final DocumentText myDocument;
    private final MarkupModelEx myDocMarkup;
    private final MarkupModelEx myEditorMarkup;
    private final FoldingModelEx myFoldingModel;
    private final InlayModel myInlayModel;
    private final SelectionModel mySelectionModel;
    private final CaretModel myCaretModel;
    private final SoftWrapModelImpl mySoftWrapModel;
    private final FocusModeModel myFocusModeModel;
    private final XCorrector myCorrector;
    private final Graphics2D myGraphics;
    /**
     * The graphics that draws the text of the fragments, see {@link LcdFallback#textGraphics}.
     */
    private final Graphics2D myTextGraphics;
    private final Rectangle myClip;
    private final Insets myInsets;
    private final int myYShift;
    private final int myStartVisualLine;
    private final int myEndVisualLine;
    private final int myStartOffset;
    private final int myEndOffset;
    private final ClipDetector myClipDetector;
    private final CaretData myCaretData;
    /**
     * Gives the start and the end column of each caret selection that lies on one visual line, by that visual line.
     * The map covers the visual lines from {@link #myFirstVisitedLine} to {@link #myLastVisitedLine}.
     */
    private final Int2ObjectMap<IntPair> myVirtualSelectionMap;
    /**
     * The visual positions of the selection ends of the current caret. Without a selection, both are the caret position,
     * so a soft-wrapped line paints no selection.
     */
    private final VisualPosition myCurrentSelectionStart;
    private final VisualPosition myCurrentSelectionEnd;
    private final int myLineHeight;
    private final int myAscent;
    private final int myDescent;
    private final EditorColorsScheme myColorsScheme;
    private final DefaultBackgrounds myDefaultBackgrounds;
    private final Color myBackgroundColor;
    private final int myMarginColumns;
    private @Nullable ScaleContext myScaleContext; // null before the first pixel rounding
    private @Nullable ScaleContext myComponentScaleContext; // null before the first alignment of a width in a line
    private final Supplier<ScaleContext> myComponentScaleContextSupplier = this::componentScaleContext;
    private final CaretDataInView myCaretDataInView;
    private final boolean myRoundedHighlighting;
    /**
     * Says that the paint of the background also visits the visual line above the clip and the one below it.
     * Such a dry-run row paints nothing. It gives the corners of the first and the last row of the clip.
     * The rounded paint has dry-run rows, except on the sticky lines panel, which shows no neighbor line.
     */
    private final boolean myDryRunRows;
    /**
     * Gives the first visual line that the paint of the backgrounds visits: the first line of the clip, or the dry-run row
     * above it.
     */
    private final int myFirstVisitedLine;
    /**
     * Gives the last visual line that the paint of the backgrounds visits: the last line of the clip, or the dry-run row
     * below it.
     */
    private final int myLastVisitedLine;
    /**
     * Gives how far the paint of the backgrounds visits a visual line past each side of the clip.
     * While the editor rounds, it is twice the corner radius, rounded up. Otherwise, it is zero.
     * A row of a rounded shape then never ends so near the clip that the clip shows a changed corner.
     * A corner reaches one radius from its point, and the radius of a corner depends on the length of its two edges.
     */
    private final int myVisitMargin;
    private final boolean myHuggingHighlighting;
    /**
     * Gives the values of the editor that each iteration of this paint reads, see {@link #iterationState}.
     */
    private final IterationState.Appearance myIterationAppearance;
    /**
     * Shares the attributes of equal steps across the iterations of this paint, see {@link #iterationState}.
     */
    private final IterationState.AttributesCache myIterationAttributesCache;
    private final WhitespaceDots myWhitespaceDots; // the dots of the spaces, painted over all text tasks
    /**
     * Gives the text tasks for each visual line of the last wide paint, see {@link EditorPainter#myTextTasksPerLine}.
     * A wide paint changes it in {@link #paintBackgroundsAndQueueText}.
     */
    private int myTextTasksPerLine;
    private final int myFillStartX;
    private final int myFillEndX;
    /**
     * Gives the width of the stub. The stub shows that a hugging background covers a line break.
     * It is NaN before the first stub, see {@link #stubWidth}.
     */
    private float myStubWidth = Float.NaN;
    private final BackgroundFill myBackgroundFill;
    private final boolean myStickyLinePainting; // the sticky lines panel shows a tall line in a row of the regular height
    /**
     * Gives the background of the selection, or null when the selection sets no background.
     */
    private final @Nullable BackgroundLayer mySelectionLayer;
    /**
     * Holds the layers of one custom fold region while {@link #paintHuggingRegion} paints it.
     */
    private final List<BackgroundLayer> myRegionLayers = new ArrayList<>();
    /**
     * Iterates forward over the full-line backgrounds of the visited lines for {@link #fullLineLayersAt}.
     * It is null until the first call.
     */
    private @Nullable IterationState myFullLineState;
    private @Nullable IndentGuidePainter myIndentGuidePainter; // made at the first indent guide of the paint
    private boolean myBrokenFragmentRangeReported;

    Session(
      EditorView view,
      EditorPainterCache cache,
      EditorCaretPainter caretPainter,
      IterationState.AttributesCache attributesCache,
      WhitespaceDots whitespaceDots,
      int textTasksPerLine,
      Graphics2D g
    ) {
      myView = view;
      myCache = cache;
      myCaretPainter = caretPainter;
      myIterationAttributesCache = attributesCache;
      myWhitespaceDots = whitespaceDots;
      myTextTasksPerLine = textTasksPerLine;
      myEditor = myView.getEditor();
      myViewSnapshot = myView.getSnapshot();
      myRegistry = EditorRegistry.current();
      mySettings = myEditor.getSettingsSnapshot();
      myState = myEditor.getStateSnapshot();
      myDocument = myView.getDocument().getDocumentText();
      myDocMarkup = myView.getFilteredDocumentMarkupModel();
      myEditorMarkup = myView.getMarkupModel();
      myFoldingModel = myView.getFoldingModel();
      myInlayModel = myView.getInlayModel();
      mySelectionModel = myView.getSelectionModel();
      myCaretModel = view.getCaretModel();
      mySoftWrapModel = view.getSoftWrapModel();
      myFocusModeModel = view.getFocusModel();
      myInsets = myViewSnapshot.insets().toInsets();
      myCorrector = XCorrector.create(myView, myViewSnapshot, myState, myInsets, mySettings, myRegistry);
      myGraphics = g;
      myTextGraphics = LcdFallback.textGraphics(g);
      myClip = myGraphics.getClipBounds();
      myYShift = -myClip.y;
      myStartVisualLine = myView.yToVisualLine(myClip.y);
      myEndVisualLine = myView.yToVisualLine(myClip.y + myClip.height - 1);
      myStartOffset = myView.visualLineToOffset(myStartVisualLine);
      myEndOffset = myView.visualLineToOffset(myEndVisualLine + 1);
      myClipDetector = new ClipDetector(myView, myDocument, myFoldingModel, myClip, ClipDetector.isDisabled(myEditor));
      boolean selectionPainted = myEditor.isPaintSelection(myState);
      myCaretData = selectionPainted ? CaretData.createCaretData(myDocument, myCaretModel) : null;
      myLineHeight = myViewSnapshot.lineHeight();
      myAscent = myViewSnapshot.ascent();
      myDescent = myViewSnapshot.descent();
      myColorsScheme = myEditor.getColorsScheme();
      myBackgroundColor = myEditor.getBackgroundColor(myState);
      myDefaultBackgrounds = DefaultBackgrounds.of(myEditor, myBackgroundColor);
      myMarginColumns = mySettings.getRightMargin();
      myCaretDataInView = selectionPainted ? new CaretDataInView(myCaretModel, myStartOffset, myEndOffset) : null;
      myRoundedHighlighting = myEditor.isRoundedHighlighting();
      myStickyLinePainting = myEditor.isStickyLinePainting();
      myDryRunRows = myRoundedHighlighting && !myStickyLinePainting;
      myVisitMargin = myRoundedHighlighting ? (int)Math.ceil(2 * HighlighterVisualModel.cornerRadius(myLineHeight)) : 0;
      myFirstVisitedLine = myDryRunRows ? Math.max(0, myStartVisualLine - 1) : myStartVisualLine;
      myLastVisitedLine = myDryRunRows ? myEndVisualLine + 1 : myEndVisualLine;
      Caret currentCaret = myCaretModel.getCurrentCaret();
      if (currentCaret.hasSelection()) {
        myCurrentSelectionStart = currentCaret.getSelectionStartPosition();
        myCurrentSelectionEnd = currentCaret.getSelectionEndPosition();
      } else {
        myCurrentSelectionStart = currentCaret.getVisualPosition();
        myCurrentSelectionEnd = myCurrentSelectionStart;
      }
      myVirtualSelectionMap = createVirtualSelectionMap(myFirstVisitedLine, myLastVisitedLine, currentCaret);
      myHuggingHighlighting = myEditor.isHuggingHighlighting(myRegistry);
      myIterationAppearance = IterationState.Appearance.of(myEditor);
      myFillStartX = fillStartX();
      myFillEndX = fillEndX();
      if (myRoundedHighlighting) {
        myBackgroundFill = new HighlighterVisualModel(myYShift);
      } else {
        myBackgroundFill = new DirectBackgroundFill(myGraphics, myDefaultBackgrounds);
      }
      TextAttributes selectionAttributes = myIterationAppearance.selectionAttributes();
      Color selectionColor = selectionAttributes != null ? selectionAttributes.getBackgroundColor() : null;
      if (selectionColor != null) {
        mySelectionLayer = BackgroundLayer.selection(selectionColor, myRoundedHighlighting, myHuggingHighlighting);
      } else {
        mySelectionLayer = null;
      }
    }

    void paint() {
      if (!myCache.isCurrentlyBuildingCache()) {
        myCache.invalidate(myClip);
      }

      if (myEditor.getContentComponent().isOpaque()) {
        myGraphics.setColor(myBackgroundColor);
        myGraphics.fillRect(myClip.x, myClip.y, myClip.width, myClip.height);
      }

      myGraphics.translate(0, -myYShift);

      if (paintPlaceholderText()) {
        paintCaret();
        return;
      }

      HighlighterPass highlighterPass = paintHighlightersBeforeBackground();
      BackgroundPass backgroundPass = paintBackgroundsAndQueueText();
      paintRightMargin(backgroundPass.marginPositions());
      paintCustomRenderers(highlighterPass.afterBackground());
      paintLineMarkersSeparators();
      paintTextWithEffects(backgroundPass.textTasks());
      myWhitespaceDots.paint(IdeBackgroundUtil.getOriginalGraphics(myGraphics));
      backgroundPass.afterLineEndEffects().forEach(Runnable::run);
      paintBorderEffect(myView.getHighlighter());
      paintBorderEffects(highlighterPass.borderEffects());
      paintCustomRenderers(highlighterPass.afterText());
      paintBlockInlays(backgroundPass.betweenLinesAttributes());
      paintCaret();
      paintComposedTextDecoration();

      myGraphics.translate(0, myYShift);
    }

    /**
     * What the background pass gives the later steps of the paint.
     *
     * @param textTasks paints the text, the inlays, the effects, the whitespace other than the dots of the spaces, and the signs,
     *                  in the order of the list
     * @param afterLineEndEffects paints the effects of the highlighters after the end of a line
     * @param betweenLinesAttributes gives the attributes of the block inlay band above a visual line, by that visual line
     * @param marginPositions gives the positions of an adjusted right margin, or null for a straight margin
     */
    private record BackgroundPass(
      List<Consumer<Graphics2D>> textTasks,
      List<Runnable> afterLineEndEffects,
      Int2ObjectMap<TextAttributes> betweenLinesAttributes,
      @Nullable MarginPositions marginPositions
    ) {
    }

    /**
     * What the pass over the highlighters of the clip gives the later steps of the paint.
     *
     * @param afterBackground the highlighters whose custom renderers paint after the backgrounds
     * @param afterText the highlighters whose custom renderers paint after the text
     * @param borderEffects the border effects of the highlighters, in the order of their markup models and of the highlighters
     */
    private record HighlighterPass(
      List<RangeHighlighter> afterBackground,
      List<RangeHighlighter> afterText,
      List<BorderEffect> borderEffects
    ) {
    }

    /**
     * The border effect of a highlighter over its affected area.
     */
    private record BorderEffect(int startOffset, int endOffset, EffectDescriptor descriptor) {
    }

    /**
     * The line box of one visual line: the line paddings above, the text row and the line paddings below.
     * The backgrounds of the line fill it.
     * The line box of a custom fold region is its text row, and {@link #paintCustomFoldRegion} paints the rest of the region.
     *
     * @param top the top of the line box, above the text row by the line paddings above
     * @param height the height of the line box
     */
    private record LineBox(int top, int height) {
    }

    private boolean paintPlaceholderText() {
      CharSequence hintText = myState.getPlaceholder();
      EditorComponentImpl editorComponent = myEditor.getContentComponent();
      // An empty document puts every inline and after-line-end inlay on its single line, which is where the hint reads too.
      // What the line already carries says more than a hint asking for content does, so the line goes to the inlay.
      if (myDocument.length() > 0 || myInlayModel.hasInlineElements() || myInlayModel.hasAfterLineEndElements() ||
          hintText == null || hintText.isEmpty() ||
          KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner() == editorComponent &&
          !myState.getShowPlaceholderWhenFocused()) {
        return false;
      }

      EditorFontType fontType = EditorFontType.PLAIN;
      Color color = JBColor.namedColor("Component.infoForeground", myColorsScheme.getDefaultForeground());
      TextAttributes attributes = myState.getPlaceholderAttributes();
      if (attributes != null) {
        fontType = EditorFontType.forJavaStyle(attributes.getFontType());
        Color attColor = attributes.getForegroundColor();
        if (attColor != null) {
          color = attColor;
        }
      }
      myGraphics.setColor(color);
      String hintString = hintText.toString();
      myGraphics.setFont(UIUtil.getFontWithFallbackIfNeeded(myColorsScheme.getFont(fontType), hintString));
      String toDisplay = SwingUtilities.layoutCompoundLabel(
        myGraphics.getFontMetrics(), hintString, null,
        0, 0, 0, 0,
        SwingUtilities.calculateInnerArea(editorComponent, null), // account for insets
        new Rectangle(), new Rectangle(), 0
      );
      myGraphics.drawString(toDisplay, myInsets.left, myInsets.top + myAscent + myYShift);
      return true;
    }

    /**
     * Tells whether the vertical line of {@link LinePainter2D#paint(Graphics2D, double, double, double, double)} at {@code x}
     * paints no pixel of the clip. The line stays within the stroke width and one more pixel on either side of {@code x}.
     * That pixel is the larger of a user pixel and a device pixel.
     */
    private boolean isVerticalLineOutsideClip(int x) {
      if (!(myGraphics.getStroke() instanceof BasicStroke stroke)) {
        return false;
      }
      double reach = Math.ceil(stroke.getLineWidth()) + Math.max(1, devicePixel());
      return x + reach <= myClip.x || x - reach >= myClip.x + myClip.width;
    }

    /**
     * Gives the size of a device pixel in the user space. It is the value of {@link PaintUtil#devPixel}.
     */
    private double devicePixel() {
      return JreHiDpiUtil.isJreHiDPIEnabled() ? 1.0 / JBUIScale.sysScale(myGraphics) : 1;
    }

    private void paintRightMargin(@Nullable MarginPositions marginPositions) {
      if (myEditor.isStickyLinePainting()) {
        // suppress hard wrap and visual guides vertical lines on sticky lines panel
        return;
      }
      if (mySettings.isRightMarginShown()) {
        Color visualGuidesColor = myColorsScheme.getColor(EditorColors.VISUAL_INDENT_GUIDE_COLOR);
        if (visualGuidesColor != null) {
          myGraphics.setColor(visualGuidesColor);
          for (Integer marginX : myCorrector.softMarginsX()) {
            if (!isVerticalLineOutsideClip(marginX)) {
              LinePainter2D.paint(myGraphics, marginX, 0, marginX, myClip.height);
            }
          }
        }
      }

      if (!isMarginShown()) return;
      myGraphics.setColor(myColorsScheme.getColor(EditorColors.RIGHT_MARGIN_COLOR));
      float baseMarginWidth = getBaseMarginWidth(myViewSnapshot, mySettings);
      int baseMarginX = myCorrector.marginX(baseMarginWidth);
      if (marginPositions == null) {
        if (!isVerticalLineOutsideClip(baseMarginX)) {
          LinePainter2D.paint(myGraphics, baseMarginX, 0, baseMarginX, myClip.height);
        }
      }
      else {
        int displayedLinesCount = marginPositions.x().length - 1;
        for (int i = 0; i <= displayedLinesCount; i++) {
          float width = marginPositions.x()[i];
          int x = width == 0 ? baseMarginX : (int)width;
          int y = marginPositions.y()[i];
          if (i == 0 && y > myYShift) {
            myGraphics.fillRect(baseMarginX, myYShift, 1, y - myYShift);
            if (x != baseMarginX) {
              myGraphics.fillRect(Math.min(x, baseMarginX), y - 1, Math.abs(x - baseMarginX) + 1, 1);
            }
          }
          if (i < displayedLinesCount) {
            int lineBottom = y + marginPositions.height()[i];
            myGraphics.fillRect(x, y, 1, lineBottom - y);
            float nextWidth = marginPositions.x()[i + 1];
            int nextX = nextWidth == 0 ? baseMarginX : (int)nextWidth;
            int nextY = marginPositions.y()[i + 1];
            if (nextY > lineBottom) {
              if (x != baseMarginX) {
                myGraphics.fillRect(Math.min(x, baseMarginX), lineBottom - 1, Math.abs(x - baseMarginX) + 1, 1);
              }
              myGraphics.fillRect(baseMarginX, lineBottom, 1, nextY - lineBottom);
              if (baseMarginX != nextX) {
                myGraphics.fillRect(Math.min(nextX, baseMarginX), nextY - 1, Math.abs(nextX - baseMarginX) + 1, 1);
              }
            }
            else {
              if (x != nextX) {
                myGraphics.fillRect(Math.min(x, nextX), lineBottom - 1, Math.abs(x - nextX) + 1, 1);
              }
            }
          }
          else {
            myGraphics.fillRect(x, y, 1, myClip.y + myClip.height + myYShift - y);
          }
        }
      }
    }

    private void paintCaret() {
      if (!myCache.isCurrentlyBuildingCache()) {
        myCaretPainter.paintCaret(myGraphics, myYShift);
      }
    }

    private boolean isMarginShown() {
      return EditorPainter.isMarginShown(myEditor, mySettings.isRightMarginShown(), myRegistry);
    }

    private float visualLineEnd(int visualLine) {
      VisualLinesIterator iterator = new VisualLinesIterator(myDocument, myView, visualLine);
      int widthAtVisualLine = myView.getSizeManager().getVisualLineWidth(iterator, false);
      return myCorrector.startX(visualLine) + widthAtVisualLine;
    }

    private float stubWidth() {
      if (Float.isNaN(myStubWidth)) {
        // We need a singular width since otherwise end-of-line selections don't align
        // Choose `M` as it is generally considered the widest letter of the font
        // https://en.wikipedia.org/wiki/Em_(typography)
        myStubWidth = FontLayoutService.getInstance().charWidth2D(
          myEditor.getFontMetrics(Font.PLAIN),
          'M'
        );
      }
      return myStubWidth;
    }

    /**
     * Paints the backgrounds of the visual lines of the clip.
     * It gives the work of the later steps: the text, the inlays, the soft wrap signs and the line extensions to paint,
     * the effects after the line ends, the attributes of the block inlay bands and the margin positions.
     */
    private @NotNull BackgroundPass paintBackgroundsAndQueueText() {
      SelectionInlayQueries selectionInlayQueries = new SelectionInlayQueries(myEditor);

      int lineCount = myView.getVisibleLineCount(myDocument);
      boolean calculateMarginWidths = myRegistry.isRightMarginAdjusted() && isMarginShown() && myStartVisualLine < lineCount;
      MarginPositions marginPositions = calculateMarginWidths
                                        ? new MarginPositions(Math.min(myEndVisualLine, lineCount - 1) - myStartVisualLine + 2)
                                        : null;
      int clipLines = Math.max(1, myEndVisualLine - myStartVisualLine + 1);
      boolean widePaint = 2 * myClip.width >= myEditor.getScrollPane().getViewport().getWidth();
      int expectedTextTasks = widePaint ? (int)Math.min(MAX_TEXT_TASKS_CAPACITY, (long)clipLines * myTextTasksPerLine) : 0;
      List<Consumer<Graphics2D>> textTasks = expectedTextTasks > 10 ? new ArrayList<>(expectedTextTasks) : new ArrayList<>();
      List<Runnable> afterLineEndEffects = new ArrayList<>();
      Int2ObjectMap<TextAttributes> betweenLinesAttributes = new Int2ObjectOpenHashMap<>();
      LineWhitespacePaintingStrategy whitespacePaintingStrategy = new LineWhitespacePaintingStrategy(mySettings);
      boolean paintAllSoftWraps = mySettings.isAllSoftWrapsShown();
      var caretLogicalLine = myCaretModel.getLogicalPosition().line;
      float whiteSpaceScale = getWhiteSpaceScale(myEditor);
      final BasicStroke whiteSpaceStroke = new BasicStroke(calcFeatureSize(1, whiteSpaceScale));
      myWhitespaceDots.start(whiteSpaceScale, myColorsScheme.getColor(EditorColors.WHITESPACES_COLOR));

      StandaloneTextLayout prefixLayout = myView.getPrefixLayout();
      if (myStartVisualLine == 0 && prefixLayout != null) {
        float width = prefixLayout.getWidth();
        TextAttributes attributes = Objects.requireNonNull(myViewSnapshot.prefixAttributes());
        float x = myCorrector.startX(myStartVisualLine);
        int y = myYShift + myView.visualLineToY(0);
        paintPrefixBackground(attributes.getBackgroundColor(), x, lineBoxOf(0, y), width);
        textTasks.add(_ -> {
          paintStandaloneTextWithEffect(
            prefixLayout,
            myCorrector.startX(myStartVisualLine),
            myAscent + myYShift + myView.visualLineToY(0),
            attributes.getForegroundColor(),
            attributes.getEffectColor(),
            attributes.getEffectType()
          );
        });
      }

      int prevY = Math.max(myInsets.top, myClip.y) + myYShift;
      VisualLinesIterator visLinesIterator = new VisualLinesIterator(myDocument, myView, myFirstVisitedLine);
      while (!visLinesIterator.atEnd()) {
        int visualLine = visLinesIterator.getVisualLine();
        if (visualLine > myEndVisualLine + 1) {
          break;
        }
        boolean aboveClip = visualLine < myStartVisualLine;
        int y = visLinesIterator.getY() + myYShift;
        int headroom = myStickyLinePainting ? 0 : visLinesIterator.getHeadroom();
        int footroom = myStickyLinePainting ? 0 : visLinesIterator.getFootroom();
        LineBox lineBox = new LineBox(y - headroom, headroom + myLineHeight + footroom);
        if (calculateMarginWidths && !aboveClip) {
          marginPositions.y()[visualLine - myStartVisualLine] = lineBox.top();
          marginPositions.height()[visualLine - myStartVisualLine] = lineBox.height();
        }
        if (lineBox.top() > prevY && !aboveClip) {
          paintBetweenLines(
            selectionInlayQueries,
            visualLine,
            visLinesIterator.getVisualLineStartOffset(),
            prevY,
            lineBox.top(),
            betweenLinesAttributes
          );
        }
        boolean dryRun = aboveClip || visualLine > myEndVisualLine;
        if (dryRun && !calculateMarginWidths && !myDryRunRows) break;
        boolean collectBackgrounds = !dryRun || myDryRunRows;
        boolean paintSoftWraps = paintAllSoftWraps || caretLogicalLine == visLinesIterator.getDisplayedLogicalLine();
        int[] currentLogicalLine = new int[]{-1};
        paintLineFragments(visLinesIterator, y, new VisualLineFragmentPainter() {
          @Override
          public void paintBeforeLineStart(IterationState it, List<BackgroundLayer> backgroundLayers, SoftWrapEx softWrap, int columnEnd,
                                           float xEnd, int y) {
            if (!collectBackgrounds) {
              return;
            }
            if (visualLine == 0) xEnd -= myView.getPrefixTextWidthInPixels();
            if (myState.isRightAligned()) {
              paintLayeredBackground(IterationState.getFillingLayers(backgroundLayers), myFillStartX, lineBox, xEnd - myFillStartX);
              if (myHuggingHighlighting) {
                paintStub(backgroundLayers, xEnd, xEnd, lineBox.top(), lineBox.height());
              }
            } else {
              paintLayeredBackground(backgroundLayers, myFillStartX, lineBox, xEnd - myFillStartX);
            }
            if (softWrap == null) {
              return;
            }
            paintSelectionOnSecondSoftWrapLineIfNecessary(
              visualLine,
              columnEnd,
              xEnd,
              lineBox,
              myCurrentSelectionStart,
              myCurrentSelectionEnd
            );
            if (!dryRun && paintSoftWraps && softWrap.isPaintable()) {
              int x = (int)xEnd;
              textTasks.add(g -> {
                int symbolWidth = mySoftWrapModel.getMinDrawingWidthInPixels(SoftWrapDrawingType.AFTER_SOFT_WRAP);
                mySoftWrapModel.doPaint(g, SoftWrapDrawingType.AFTER_SOFT_WRAP, x - symbolWidth, y, myLineHeight);
              });
            }
          }

          @Override
          public void paint(VisualLineFragment fragment, int start, int end,
                            TextAttributes attributes, List<BackgroundLayer> backgroundLayers, float xStart, float xEnd, int y) {
            if (!collectBackgrounds) {
              return;
            }
            FoldRegion foldRegion = fragment.getFoldRegion();
            TextAttributes foldRegionInnerAttributes =
              foldRegion == null || !myRegistry.isFoldingHighlighted() ? null : getInnerHighlighterAttributes(foldRegion);
            if (foldRegionInnerAttributes == null ||
                !paintFoldingBackground(foldRegionInnerAttributes, xStart, lineBox, xEnd - xStart, foldRegion, dryRun, textTasks)) {
              paintLayeredBackground(backgroundLayers, xStart, lineBox, xEnd - xStart);
            }
            if (dryRun) {
              return;
            }
            Inlay<?> inlay = fragment.getInlay();
            if (inlay != null) {
              TextAttributes attrs = attributes.clone();
              textTasks.add(g -> {
                inlay.getRenderer().paint(inlay, g, new Rectangle2D.Double(xStart, y, xEnd - xStart, myLineHeight), attrs);
              });
            }
            else {
              if (foldRegionInnerAttributes != null) {
                attributes = TextAttributes.merge(attributes, foldRegionInnerAttributes);
              }
              if (attributes != null) {
                attributes.forEachEffect((type, color) -> textTasks.add(
                  _ -> paintTextEffect(xStart, xEnd, y + myAscent, color, type, foldRegion != null)
                ));
              }
              if (attributes != null) {
                Color foregroundColor = attributes.getForegroundColor();
                if (foregroundColor != null) {
                  if (attributes.getEffectType() == EffectType.FADED) {
                    foregroundColor = ColorUtil.editorFaded(foregroundColor, EditorColorsManager.getInstance().isDarkEditor());
                  }
                  Color color = foregroundColor;
                  textTasks.add(g -> g.setColor(color));
                  textTasks.add(textGraphicsTask(fragment.draw(xStart, y + myAscent, start, end)));
                }
              }
            }
            if (foldRegion == null) {
              int logicalLine = fragment.getStartLogicalLine();
              if (logicalLine != currentLogicalLine[0]) {
                whitespacePaintingStrategy.update(
                  myDocument.luckyChars(),
                  myDocument.lineStartOffset(logicalLine),
                  myDocument.lineEndOffset(logicalLine)
                );
                currentLogicalLine[0] = logicalLine;
              }
              paintWhitespace(xStart, y + myAscent, start, end, whitespacePaintingStrategy, fragment, whiteSpaceStroke, whiteSpaceScale, textTasks);
            }
          }

          @Override
          public void paintAfterLineEnd(IterationState it, int columnStart, float x, int y) {
            if (!collectBackgrounds) {
              return;
            }
            SoftWrapEx softWrap = visLinesIterator.getEndSoftWrap();
            boolean endsWithSoftWrap = softWrap != null;
            List<BackgroundLayer> breakLayers = it.getLineBreakLayers(endsWithSoftWrap);
            List<BackgroundLayer> layers = it.getPastLineEndBackgroundLayers(endsWithSoftWrap);
            TextAttributes backgroundAttributes = it.getPastLineEndBackgroundAttributes(layers).clone();
            CustomFoldRegion cfr = visLinesIterator.getCustomFoldRegion();
            if (cfr != null) {
              paintCustomFoldRegion(
                cfr,
                backgroundAttributes,
                layers,
                breakLayers,
                x,
                y,
                dryRun,
                textTasks
              );
              return;
            }
            paintLayeredBackground(layers, x, lineBox, myFillEndX - x);
            int offset = it.getEndOffset();
            if (softWrap == null) {
              if (dryRun) {
                paintStubPastLineEnd(breakLayers, x, lineBox);
                paintVirtualSelectionIfNecessary(visualLine, columnStart, x, lineBox);
                return;
              }
              int logicalLine = myDocument.lineNumber(offset);
              List<Inlay<?>> inlays = myInlayModel.getAfterLineEndElementsForLogicalLine(logicalLine);
              float extensionsStartX = getExtensionsStartX(x, inlays);
              List<LineExtensionLayout> lineExtensions = myEditor.getLineExtensions().getLayout(logicalLine);
              paintLineExtensionsBackground(lineExtensions, extensionsStartX, lineBox);
              paintStubPastLineEnd(breakLayers, x, lineBox);
              paintVirtualSelectionIfNecessary(visualLine, columnStart, x, lineBox);
              textTasks.add(g -> {
                paintAfterLineEndInlays(x, y, g, inlays, backgroundAttributes);
                paintLineExtensions(lineExtensions, visualLine, logicalLine, extensionsStartX, y + myAscent);
              });
            }
            else {
              paintStubPastLineEnd(breakLayers, x, lineBox);
              paintSelectionOnFirstSoftWrapLineIfNecessary(
                visualLine,
                columnStart,
                x,
                lineBox,
                myCurrentSelectionStart,
                myCurrentSelectionEnd
              );
              if (!dryRun && paintSoftWraps && softWrap.isPaintable()) {
                textTasks.add(g -> {
                  mySoftWrapModel.doPaint(g, SoftWrapDrawingType.BEFORE_SOFT_WRAP_LINE_FEED, (int)x, y, myLineHeight);
                });
              }
            }
          }
        }, calculateMarginWidths && !aboveClip && !visLinesIterator.endsWithSoftWrap() && !visLinesIterator.startsWithSoftWrap()
           ? width -> marginPositions.x()[visualLine - myStartVisualLine] = width : null);
        prevY = y + visLinesIterator.getLineHeight() + footroom;
        visLinesIterator.advance();
      }
      int visitedStartOffset = myFirstVisitedLine == myStartVisualLine ? myStartOffset : myView.visualLineToOffset(myFirstVisitedLine);
      int visitedEndOffset = myLastVisitedLine == myEndVisualLine ? myEndOffset : myView.visualLineToOffset(myLastVisitedLine + 1);
      addHighlightersAfterEndOfLine(myDocMarkup, visitedStartOffset, visitedEndOffset, afterLineEndEffects);
      addHighlightersAfterEndOfLine(myEditorMarkup, visitedStartOffset, visitedEndOffset, afterLineEndEffects);
      myBackgroundFill.paintCollected(myGraphics, myLineHeight);
      if (calculateMarginWidths && myEndVisualLine >= lineCount - 1) {
        int length = marginPositions.y().length;
        marginPositions.y()[length - 1] = marginPositions.y()[length - 2] + marginPositions.height()[length - 2];
      }
      if (widePaint) {
        myTextTasksPerLine = (textTasks.size() + clipLines - 1) / clipLines;
      }
      return new BackgroundPass(textTasks, afterLineEndEffects, betweenLinesAttributes, marginPositions);
    }

    /**
     * Paints the background of the band of block inlays above {@code visualLine}, from {@code top} to {@code bottom}.
     * It keeps the color of the band in {@code betweenLinesAttributes}, by {@code visualLine}.
     */
    private void paintBetweenLines(
      SelectionInlayQueries selectionInlayQueries,
      int visualLine,
      int visualLineStartOffset,
      int top,
      int bottom,
      Int2ObjectMap<TextAttributes> betweenLinesAttributes
    ) {
      boolean selection = selectionInlayQueries.isAllBlockInlaysAboveSelected(visualLine);
      BetweenLinesLayers layers = getBetweenLinesBackgroundLayers(selection, visualLineStartOffset);
      BackgroundLayer topLayer = layers.top();
      TextAttributes attributes = new TextAttributes();
      attributes.setBackgroundColor(topLayer == null ? null : topLayer.getColor());
      betweenLinesAttributes.put(visualLine, attributes);
      if (topLayer != null && topLayer.getHugs()) {
        paintBackgroundLayer(layers.filling(), myFillStartX, top, myFillEndX - myFillStartX, bottom - top);
        if (myDefaultBackgrounds.isDefault(topLayer.getColor())) {
          return;
        }
        for (Inlay<?> blockInlay : selectionInlayQueries.blockInlaysAbove(visualLine)) {
          Rectangle bounds = blockInlay.getBounds();
          if (bounds == null) {
            continue;
          }
          myBackgroundFill.fillBlock(withStub(bounds.x, bounds.x + bounds.width, bounds.y + myYShift, bounds.height), topLayer);
        }
      } else {
        paintBackgroundLayer(topLayer, myFillStartX, top, myFillEndX - myFillStartX, bottom - top);
      }
    }

    /**
     * Paints the background of a custom fold region at {@code x}.
     * The filling layers fill the row. A hugging background that contains the region covers the region, and the
     * renderer gets its color: the selection or a highlighter. In a left-aligned editor, a hugging layer of
     * {@code breakLayers} covers the stub after the region.
     * Unless the row is a dry run, it adds the painting of the region to {@code textTasks}.
     */
    private void paintCustomFoldRegion(
      CustomFoldRegion cfr,
      TextAttributes backgroundAttributes,
      List<BackgroundLayer> layers,
      List<BackgroundLayer> breakLayers,
      float x,
      int y,
      boolean dryRun,
      List<Consumer<Graphics2D>> textTasks
    ) {
      int width = cfr.getWidthInPixels();
      int height = cfr.getHeightInPixels();
      paintLayeredBackground(layers, myFillStartX, y, myFillEndX - myFillStartX, height);
      if (myHuggingHighlighting) {
        paintHuggingRegion(cfr, layers, backgroundAttributes, new Rectangle2D.Double(x, y, width, height));
        if (!myState.isRightAligned()) {
          paintStub(breakLayers, x + width, x + width, y, height);
        }
      }
      if (dryRun) {
        return;
      }
      textTasks.add(g -> {
        Rectangle2D bounds = new Rectangle2D.Double(x, y, cfr.getWidthInPixels(), cfr.getHeightInPixels());
        cfr.getRenderer().paint(cfr, g, bounds, backgroundAttributes);
      });
    }

    /**
     * Paints the hugging backgrounds that contain the custom fold region over {@code region}, above these filling
     * {@code layers}: the selection and the highlighters. When one of them is the top layer, {@code backgroundAttributes}
     * gets its color.
     */
    private void paintHuggingRegion(
      CustomFoldRegion cfr,
      List<BackgroundLayer> layers,
      TextAttributes backgroundAttributes,
      Rectangle2D region
    ) {
      List<BackgroundLayer> regionLayers = myRegionLayers;
      regionLayers.clear();
      if (mySelectionLayer != null && isSelected(cfr)) {
        regionLayers.add(mySelectionLayer);
      }
      collectHuggingLayers(cfr, myDocMarkup, regionLayers);
      collectHuggingLayers(cfr, myEditorMarkup, regionLayers);
      if (regionLayers.isEmpty()) {
        return;
      }
      regionLayers.addAll(layers);
      regionLayers.sort(Comparator.reverseOrder());
      int count = myDefaultBackgrounds.visibleCount(regionLayers);
      if (count > 0 && regionLayers.getFirst().getHugs()) {
        backgroundAttributes.setBackgroundColor(regionLayers.getFirst().getColor());
      }
      if (hasHuggingLayer(regionLayers, count)) {
        myBackgroundFill.fillStub(region, regionLayers, count);
      }
    }

    /**
     * Adds to {@code result} the layer of each hugging highlighter of this markup model that contains the custom fold
     * region and has a background.
     */
    private void collectHuggingLayers(CustomFoldRegion cfr, MarkupModelEx markupModel, List<BackgroundLayer> result) {
      int start = cfr.getStartOffset();
      int end = cfr.getEndOffset();
      markupModel.processRangeHighlightersOverlappingWith(start, start, highlighter -> {
        if (highlighter.getTargetArea() == HighlighterTargetArea.EXACT_RANGE &&
            highlighter.getAffectedAreaStartOffset() <= start &&
            highlighter.getAffectedAreaEndOffset() >= end) {
          TextAttributes attributes = highlighter.getTextAttributes(myColorsScheme);
          Color color = attributes == null ? null : attributes.getBackgroundColor();
          if (color != null) {
            result.add(BackgroundLayer.highlighter(highlighter, color, myRoundedHighlighting, myHuggingHighlighting));
          }
        }
        return true;
      });
    }

    private float getExtensionsStartX(float x, List<Inlay<?>> inlays) {
      if (inlays.isEmpty()) {
        return x;
      }
      return x + myViewSnapshot.plainSpaceWidth() + inlays.stream().mapToInt(Inlay::getWidthInPixels).sum();
    }

    private void paintAfterLineEndInlays(float x, int y, Graphics2D g, List<Inlay<?>> inlays, TextAttributes backgroundAttributes) {
      if (!inlays.isEmpty()) {
        double visitStartX = myClip.getMinX() - myVisitMargin;
        double visitEndX = myClip.getMaxX() + myVisitMargin;
        float curX = x + myViewSnapshot.plainSpaceWidth();
        for (Inlay<?> inlay : inlays) {
          if (curX > visitEndX) {
            return;
          }
          int width = inlay.getWidthInPixels();
          if (curX + width >= visitStartX) {
            inlay.getRenderer().paint(inlay, g, new Rectangle2D.Double(curX, y, width, myLineHeight), backgroundAttributes);
          }
          curX += width;
        }
      }
    }

    private boolean paintFoldingBackground(
      TextAttributes innerAttributes,
      float x,
      LineBox lineBox,
      float width,
      @NotNull FoldRegion foldRegion,
      boolean dryRun,
      List<Consumer<Graphics2D>> textTasks
    ) {
      Color background = innerAttributes.getBackgroundColor();
      if (background != null && !isSelected(foldRegion)) {
        BackgroundLayer layer = BackgroundLayer.foldPlaceholder(background, false);
        paintBackgroundLayer(layer, x, lineBox.top(), width, lineBox.height());
        Color borderColor = dryRun ? null : myColorsScheme.getColor(EditorColors.FOLDED_TEXT_BORDER_COLOR);
        if (borderColor != null) {
          Shape border = getBorderShape(x, lineBox.top(), width, lineBox.height(), 2, false);
          if (border != null) {
            textTasks.add(g -> {
              g.setColor(borderColor);
              g.fill(border);
            });
          }
        }
        return true;
      }
      else {
        return false;
      }
    }

    /**
     * Gives the x where a background that fills the line starts.
     * While a right-aligned editor rounds, it is the left side of the visible area, or the left side of the clip when the
     * clip starts further left. It is never left of the left inset.
     * In every other case, and without a visible area, it is the left inset.
     */
    private int fillStartX() {
      if (!myRoundedHighlighting || !myState.isRightAligned()) {
        return myInsets.left;
      }
      Rectangle visibleArea = myEditor.getScrollingModel().getVisibleArea();
      if (visibleArea.isEmpty()) {
        return myInsets.left;
      }
      int startX = Math.min(visibleArea.x, myClip.x);
      return Math.max(myInsets.left, startX);
    }

    /**
     * Gives the x where a background that fills the line ends.
     * While the editor rounds, it is the right side of the visible area, or the right side of the clip when the clip ends
     * further right. Without a visible area, it is the width of the component.
     * Without rounding, it is the right side of the clip.
     */
    private int fillEndX() {
      int clipEndX = myClip.x + myClip.width;
      if (!myRoundedHighlighting) {
        return clipEndX;
      }
      Rectangle visibleArea = myEditor.getScrollingModel().getVisibleArea();
      if (visibleArea.isEmpty()) {
        return myEditor.getContentComponent().getWidth();
      }
      return Math.max(visibleArea.x + visibleArea.width, clipEndX);
    }

    /**
     * Builds {@link #myVirtualSelectionMap}. The selection ends of {@code currentCaret} come from
     * {@link #myCurrentSelectionStart} and {@link #myCurrentSelectionEnd}.
     */
    private @NotNull Int2ObjectMap<IntPair> createVirtualSelectionMap(int startVisualLine, int endVisualLine, @NotNull Caret currentCaret) {
      Int2ObjectMap<IntPair> map = new Int2ObjectOpenHashMap<>();
      for (Caret caret : myCaretModel.getAllCarets()) {
        if (caret.hasSelection()) {
          VisualPosition selectionStart = caret == currentCaret ? myCurrentSelectionStart : caret.getSelectionStartPosition();
          VisualPosition selectionEnd = caret == currentCaret ? myCurrentSelectionEnd : caret.getSelectionEndPosition();
          if (selectionStart.line == selectionEnd.line) {
            int line = selectionStart.line;
            if (line >= startVisualLine && line <= endVisualLine) {
              map.put(line, new IntPair(selectionStart.column, selectionEnd.column));
            }
          }
        }
      }
      return map;
    }

    /**
     * Paints the stub past the line end of a left-aligned editor, where a hugging background covers the line break.
     * The caller paints it after the backgrounds of the line extensions, so the stub covers them.
     * {@code breakLayers} are the layers of the line break, see {@link IterationState#getLineBreakLayers(boolean)}.
     */
    private void paintStubPastLineEnd(List<BackgroundLayer> breakLayers, float x, LineBox lineBox) {
      if (myHuggingHighlighting && !myState.isRightAligned()) {
        paintStub(breakLayers, x, x, lineBox.top(), lineBox.height());
      }
    }

    /**
     * Paints the block from {@code start} to {@code end}, widened by the stub, with these layers of a line break, when one
     * of them hugs.
     */
    private void paintStub(List<BackgroundLayer> breakLayers, float start, float end, int y, int height) {
      int count = myDefaultBackgrounds.visibleCount(breakLayers);
      if (hasHuggingLayer(breakLayers, count)) {
        myBackgroundFill.fillStub(withStub(start, end, y, height), breakLayers, count);
      }
    }

    /**
     * Says that one of the first {@code count} of these layers hugs.
     */
    private static boolean hasHuggingLayer(List<BackgroundLayer> layers, int count) {
      for (int i = 0; i < count; i++) {
        if (layers.get(i).getHugs()) {
          return true;
        }
      }
      return false;
    }

    /**
     * Gives the block from {@code start} to {@code end}, widened by the stub on the side where a line ends.
     * In a right-aligned editor, that side is the left one.
     */
    private @NotNull Rectangle2D withStub(float start, float end, int y, int height) {
      float stubWidth = stubWidth();
      float left = myState.isRightAligned() ? start - stubWidth : start;
      return new Rectangle2D.Double(left, y, end - start + stubWidth, height);
    }

    private void paintVirtualSelectionIfNecessary(int visualLine, int columnStart, float xStart, LineBox lineBox) {
      IntPair selectionRange = myVirtualSelectionMap.get(visualLine);
      if (selectionRange == null || selectionRange.second <= columnStart) return;
      float startX = selectionRange.first <= columnStart
                     ? xStart
                     : (float)myView.visualPositionToXY(new VisualPosition(visualLine, selectionRange.first)).getX();

      float fillEndX = myFillEndX;
      if (myHuggingHighlighting) {
        fillEndX = Math.min(fillEndX, visualLineEnd(visualLine));
      }
      float endX = (float)Math.min(fillEndX, myView.visualPositionToXY(new VisualPosition(visualLine, selectionRange.second)).getX());
      paintSelectionBlock(new Rectangle2D.Double(startX, lineBox.top(), endX - startX, lineBox.height()));
    }

    private void paintSelectionOnSecondSoftWrapLineIfNecessary(int visualLine, int columnEnd, float xEnd, LineBox lineBox,
                                                               VisualPosition selectionStartPosition, VisualPosition selectionEndPosition) {
      if (selectionStartPosition.equals(selectionEndPosition) ||
          visualLine < selectionStartPosition.line ||
          visualLine > selectionEndPosition.line ||
          visualLine == selectionStartPosition.line && selectionStartPosition.column >= columnEnd) {
        return;
      }
      float startX = (selectionStartPosition.line == visualLine && selectionStartPosition.column > 0) ?
                     (float)myView.visualPositionToXY(selectionStartPosition).getX() : myCorrector.startX(visualLine);
      float endX = (selectionEndPosition.line == visualLine && selectionEndPosition.column < columnEnd) ?
                   (float)myView.visualPositionToXY(selectionEndPosition).getX() : xEnd;
      paintSelectionBlock(new Rectangle2D.Double(startX, lineBox.top(), endX - startX, lineBox.height()));
    }

    private void paintSelectionOnFirstSoftWrapLineIfNecessary(int visualLine,
                                                              int columnStart,
                                                              float xStart,
                                                              LineBox lineBox,
                                                              VisualPosition selectionStartPosition,
                                                              VisualPosition selectionEndPosition) {
      if (myEditor.isStickyLinePainting() || // suppress selection after line end on sticky lines panel IDEA-345708
          selectionStartPosition.equals(selectionEndPosition) ||
          visualLine < selectionStartPosition.line ||
          visualLine > selectionEndPosition.line ||
          visualLine == selectionEndPosition.line && selectionEndPosition.column <= columnStart) {
        return;
      }
      float startX = selectionStartPosition.line == visualLine && selectionStartPosition.column > columnStart ?
                     (float)myView.visualPositionToXY(selectionStartPosition).getX() : xStart;
      float fillEndX = myFillEndX;
      if (myHuggingHighlighting) {
        fillEndX = Math.min(fillEndX, visualLineEnd(visualLine));
      }
      float endX = selectionEndPosition.line == visualLine
                   ?
                   (float)myView.visualPositionToXY(selectionEndPosition).getX()
                   : fillEndX;

      paintSelectionBlock(new Rectangle2D.Double(startX, lineBox.top(), endX - startX, lineBox.height()));
    }

    /**
     * Paints these layers over {@code lineBox}, from {@code x}.
     */
    private void paintLayeredBackground(List<BackgroundLayer> layers, float x, LineBox lineBox, float width) {
      paintLayeredBackground(layers, x, lineBox.top(), width, lineBox.height());
    }

    private void paintLayeredBackground(List<BackgroundLayer> layers, float x, int y, float width, int height) {
      if (width <= 0) {
        return;
      }
      int count = myDefaultBackgrounds.visibleCount(layers);
      if (count == 0) {
        return;
      }
      myBackgroundFill.fillLayeredBlock(new Rectangle2D.Float(x, y, width, height), layers, count);
    }

    private void paintBackgroundLayer(@Nullable BackgroundLayer layer, float x, int y, float width, int height) {
      if (layer == null || width <= 0 || myDefaultBackgrounds.isDefault(layer.getColor())) {
        return;
      }
      myBackgroundFill.fillBlock(new Rectangle2D.Float(x, y, width, height), layer);
    }

    private void paintSelectionBlock(Rectangle2D block) {
      if (mySelectionLayer != null && block.getWidth() > 0 && !myDefaultBackgrounds.isDefault(mySelectionLayer.getColor())) {
        myBackgroundFill.fillBlock(block, mySelectionLayer);
      }
    }

    /**
     * Paints the background of the prefix text at once, with straight corners. It takes no part in the rounded shapes.
     */
    private void paintPrefixBackground(@Nullable Color color, float x, LineBox lineBox, float width) {
      if (width <= 0 || color == null || myDefaultBackgrounds.isDefault(color)) {
        return;
      }
      fillRectExact(myGraphics, new Rectangle2D.Float(x, lineBox.top(), width, lineBox.height()), color);
    }

    /**
     * Paints the custom renderers of the clip that paint before the background.
     * Gives the other custom renderers and the border effects of the highlighters.
     */
    private @NotNull HighlighterPass paintHighlightersBeforeBackground() {
      HighlighterPass pass = new HighlighterPass(new SmartList<>(), new SmartList<>(), new SmartList<>());
      paintHighlightersBeforeBackground(myDocMarkup, pass);
      paintHighlightersBeforeBackground(myEditorMarkup, pass);
      return pass;
    }

    private void paintHighlightersBeforeBackground(MarkupModelEx markupModel, HighlighterPass pass) {
      myGraphics.translate(0, myYShift);
      markupModel.processRangeHighlightersOverlappingWith(myStartOffset, myEndOffset, highlighter -> {
        CustomHighlighterRenderer customRenderer = highlighter.getCustomRenderer();
        if (customRenderer != null) {
          if (myClipDetector.rangeCanBeVisible(highlighter.getStartOffset(), highlighter.getEndOffset())) {
            switch (customRenderer.getOrder()) {
              case BEFORE_BACKGROUND -> paintCustomRenderer(highlighter, customRenderer);
              case AFTER_BACKGROUND -> pass.afterBackground().add(highlighter);
              case AFTER_TEXT -> pass.afterText().add(highlighter);
            }
          }
        }
        EffectDescriptor borderDescriptor = getBorderDescriptor(highlighter.getTextAttributes(myColorsScheme));
        if (borderDescriptor != null) {
          int start = highlighter.getAffectedAreaStartOffset();
          int end = highlighter.getAffectedAreaEndOffset();
          pass.borderEffects().add(new BorderEffect(start, end, borderDescriptor));
        }
        return true;
      });
      myGraphics.translate(0, -myYShift);
    }

    private void paintCustomRenderers(List<RangeHighlighter> highlighters) {
      if (!highlighters.isEmpty()) {
        myGraphics.translate(0, myYShift);
        for (RangeHighlighter highlighter : highlighters) {
          CustomHighlighterRenderer customRenderer = highlighter.getCustomRenderer();
          if (customRenderer != null) {
            paintCustomRenderer(highlighter, customRenderer);
          }
        }
        myGraphics.translate(0, -myYShift);
      }
    }

    /**
     * Paints the custom renderer of a highlighter on the graphics that the Y shift moves.
     * It logs an exception of the renderer as an error of the plugin of the renderer.
     * The indent guide painter of this paint paints the guides of the platform.
     */
    private void paintCustomRenderer(RangeHighlighter highlighter, CustomHighlighterRenderer customRenderer) {
      if (customRenderer instanceof IndentGuideHighlighterRenderer guideRenderer) {
        paintIndentGuide(highlighter, guideRenderer.isZombie());
        return;
      }
      try (AccessToken ignore = SlowOperations.reportOnceIfViolatedFor(customRenderer)) {
        PluginDescriptor descriptor = PluginManager.getPluginByClass(customRenderer.getClass());
        try {
          EditorComponentImpl.withStoredDescriptor(descriptor, () -> {
            customRenderer.paint(myEditor, highlighter, myGraphics);
          });
        }
        catch (Exception e) {
          rethrowControlFlowException(e);
          LOG.error(new PluginException("Failed to perform custom painting", e, descriptor != null ? descriptor.getPluginId() : null));
        }
      }
    }

    private void paintIndentGuide(RangeHighlighter highlighter, boolean zombie) {
      try {
        if (myIndentGuidePainter == null) {
          IndentGuidePainter.CaretGuideRule caretGuideRule = IndentGuidePainter.caretGuideRule(myEditor);
          myIndentGuidePainter = new IndentGuidePainter(
            myView,
            myViewSnapshot,
            myDocument,
            myColorsScheme,
            myClip,
            myStartVisualLine,
            myEndVisualLine,
            caretGuideRule
          );
        }
        myIndentGuidePainter.paint(myGraphics, highlighter.getStartOffset(), highlighter.getEndOffset(), zombie);
      } catch (Exception e) {
        rethrowControlFlowException(e);
        LOG.error("Failed to paint an indent guide", e);
      }
    }

    /**
     * Paints the line separators of the document markup, then the ones of the editor markup.
     * It finds the offsets around the clip only when a markup model has a line separator.
     */
    private void paintLineMarkersSeparators() {
      if (!hasLineSeparators(myDocMarkup) && !hasLineSeparators(myEditorMarkup)) {
        return;
      }
      int startOffset = DocumentTextUtil.getLineStartOffsetAt(myDocument, myView.visualLineToOffset(myStartVisualLine - 1));
      int endOffset = DocumentTextUtil.getLineEndOffsetAt(myDocument, myView.visualLineToOffset(myEndVisualLine + 2));
      paintLineMarkersSeparators(myDocMarkup, startOffset, endOffset);
      paintLineMarkersSeparators(myEditorMarkup, startOffset, endOffset);
    }

    /**
     * Says whether a markup model has a line separator.
     * For a filtered markup model, it also counts the line separators that the filter hides.
     */
    private static boolean hasLineSeparators(MarkupModelEx markupModel) {
      MarkupModelEx model = markupModel instanceof EditorFilteringMarkupModelEx filtering ? filtering.getDelegate() : markupModel;
      try (MarkupIterator<RangeHighlighterEx> iterator = model.overlappingLineSeparatorIterator(0, Integer.MAX_VALUE)) {
        return iterator.hasNext();
      }
    }

    private void paintLineMarkersSeparators(MarkupModelEx markupModel, int startOffset, int endOffset) {
      try (MarkupIterator<RangeHighlighterEx> iterator = markupModel.overlappingLineSeparatorIterator(startOffset, endOffset)) {
        while (iterator.hasNext()) {
          paintLineMarkerSeparator(iterator.next());
        }
      }
    }

    private void paintLineMarkerSeparator(RangeHighlighter marker) {
      Color separatorColor = marker.getLineSeparatorColor();
      LineSeparatorRenderer lineSeparatorRenderer = marker.getLineSeparatorRenderer();
      if (separatorColor == null && lineSeparatorRenderer == null) {
        return;
      }
      boolean isTop = marker.getLineSeparatorPlacement() == SeparatorPlacement.TOP;
      int edgeOffset = isTop
                       ? myDocument.lineStartOffset(myDocument.lineNumber(marker.getStartOffset()))
                       : myDocument.lineEndOffset(myDocument.lineNumber(marker.getEndOffset()));
      int visualLine = myView.offsetToVisualLine(edgeOffset, !isTop);
      int y = (isTop ? getVisualLineAreaStartY(visualLine) : getVisualLineAreaEndY(visualLine)) - 1 + myYShift;
      int startX = myCorrector.lineSeparatorStart(myClip.x);
      int endX = myCorrector.lineSeparatorEnd(myClip.x + myClip.width);
      myGraphics.setColor(separatorColor);
      if (lineSeparatorRenderer != null) {
        lineSeparatorRenderer.drawLine(myGraphics, startX, endX, y);
      }
      else {
        LinePainter2D.paint(myGraphics, startX, y, endX, y);
      }
    }

    private int getVisualLineAreaStartY(int visualLine) {
      return myView.visualLineToYRange(visualLine)[0] - EditorUtil.getInlaysHeight(myInlayModel, visualLine, true);
    }

    private int getVisualLineAreaEndY(int visualLine) {
      return myView.visualLineToYRange(visualLine)[1] + EditorUtil.getInlaysHeight(myInlayModel, visualLine, false);
    }

    private void paintTextWithEffects(List<Consumer<Graphics2D>> tasks) {
      for (int i = 0, size = tasks.size(); i < size; i++) {
        tasks.get(i).accept(myGraphics);
      }
      ComplexGlyphFragment.flushDrawingCache(myGraphics);
    }

    /**
     * Returns a task that runs {@code drawTask} with {@link #myTextGraphics}. The task replaces the graphics that it gets,
     * because {@link #paintTextWithEffects} runs each text task with {@link #myGraphics}, and {@link #myTextGraphics} wraps it.
     */
    private Consumer<Graphics2D> textGraphicsTask(Consumer<Graphics2D> drawTask) {
      if (myTextGraphics == myGraphics) {
        return drawTask;
      }
      return g -> {
        assert g == myGraphics;
        drawTask.accept(myTextGraphics);
      };
    }

    private @Nullable TextAttributes getInnerHighlighterAttributes(@NotNull FoldRegion region) {
      if (region.areInnerHighlightersMuted()) return null;
      List<RangeHighlighterEx> innerHighlighters = new ArrayList<>();
      collectVisibleInnerHighlighters(region, myEditorMarkup, innerHighlighters);
      collectVisibleInnerHighlighters(region, myDocMarkup, innerHighlighters);
      if (innerHighlighters.isEmpty()) return null;
      innerHighlighters.sort(IterationState.createByLayerThenByAttributesComparator(myColorsScheme));
      Color fgColor = null;
      Color bgColor = null;
      Color effectColor = null;
      EffectType effectType = null;
      for (RangeHighlighter h : innerHighlighters) {
        TextAttributes attrs = h.getTextAttributes(myColorsScheme);
        if (attrs == null) continue;
        if (fgColor == null && attrs.getForegroundColor() != null) fgColor = attrs.getForegroundColor();
        if (bgColor == null && attrs.getBackgroundColor() != null) bgColor = attrs.getBackgroundColor();
        if (effectColor == null && attrs.getEffectColor() != null) {
          EffectType type = attrs.getEffectType();
          if (type != null &&
              type != EffectType.BOXED &&
              type != EffectType.ROUNDED_BOX &&
              type != EffectType.SLIGHTLY_WIDER_BOX &&
              type != EffectType.STRIKEOUT) {
            effectColor = attrs.getEffectColor();
            effectType = type;
          }
        }
      }
      return new TextAttributes(fgColor, bgColor, effectColor, effectType, Font.PLAIN);
    }

    private static void collectVisibleInnerHighlighters(@NotNull FoldRegion region, @NotNull MarkupModelEx markupModel,
                                                        @NotNull List<? super RangeHighlighterEx> highlighters) {
      int startOffset = region.getStartOffset();
      int endOffset = region.getEndOffset();
      markupModel.processRangeHighlightersOverlappingWith(startOffset, endOffset, h -> {
        if (h.isVisibleIfFolded() && h.getAffectedAreaStartOffset() >= startOffset && h.getAffectedAreaEndOffset() <= endOffset) {
          highlighters.add(h);
        }
        return true;
      });
    }

    private float paintStandaloneTextWithEffect(StandaloneTextLayout layout, float x, float y, @Nullable Color color,
                                            @Nullable Color effectColor, @Nullable EffectType effectType) {
      paintTextEffect(x, x + layout.getWidth(), (int)y, effectColor, effectType, false);
      myGraphics.setColor(color);
      for (PositionedLineFragment fragment : layout.getFragmentsInVisualOrder(x)) {
        fragment.draw(myTextGraphics, fragment.getStartX(), y);
        x = fragment.getEndX();
      }
      return x;
    }

    private void paintTextEffect(float xFrom,
                                 float xTo,
                                 int y,
                                 @Nullable Color effectColor,
                                 @Nullable EffectType effectType,
                                 boolean allowBorder) {
      if (effectColor == null || effectType == EffectType.FADED) {
        return;
      }
      myGraphics.setColor(effectColor);
      int xStart = (int)xFrom;
      int xEnd = (int)xTo;
      Font font = myColorsScheme.getFont(EditorFontType.PLAIN);
      if (effectType == EffectType.LINE_UNDERSCORE) {
        EffectPainter.LINE_UNDERSCORE.paint(myGraphics, xStart, y, xEnd - xStart, myDescent, font);
      }
      else if (effectType == EffectType.BOLD_LINE_UNDERSCORE) {
        EffectPainter.BOLD_LINE_UNDERSCORE.paint(myGraphics, xStart, y, xEnd - xStart, myDescent, font);
      }
      else if (effectType == EffectType.STRIKEOUT) {
        EffectPainter.STRIKE_THROUGH.paint(myGraphics, xStart, y, xEnd - xStart, myViewSnapshot.charHeight(), font);
      }
      else if (effectType == EffectType.WAVE_UNDERSCORE) {
        EffectPainter.WAVE_UNDERSCORE.paint(myGraphics, xStart, y, xEnd - xStart, myDescent, font);
      }
      else if (effectType == EffectType.BOLD_DOTTED_LINE) {
        EffectPainter.BOLD_DOTTED_UNDERSCORE.paint(myGraphics, xStart, y, xEnd - xStart, myDescent, font);
      }
      else if (allowBorder && (effectType == EffectType.BOXED || effectType == EffectType.ROUNDED_BOX)) {
        drawSimpleBorder(xFrom, xTo, y - myAscent, effectType == EffectType.ROUNDED_BOX);
      }
    }

    private static int calcFeatureSize(int unscaledSize, float scale) {
      return Math.max(1, Math.round(scale * unscaledSize));
    }

    private float roundToPixelCenter(double value) {
      ScaleContext scaleContext = scaleContext();
      double devPixel = 1 / PaintUtil.devValue(1, scaleContext);
      return (float)(PaintUtil.alignToInt(value, scaleContext, PaintUtil.RoundingMode.FLOOR, null) + devPixel / 2);
    }

    private @NotNull ScaleContext scaleContext() {
      ScaleContext scaleContext = myScaleContext;
      if (scaleContext == null) {
        scaleContext = ScaleContext.create(myGraphics);
        myScaleContext = scaleContext;
      }
      return scaleContext;
    }

    /**
     * Gives the scale context of the editor component, which the line fragments of all visual lines of the paint share.
     */
    private ScaleContext componentScaleContext() {
      ScaleContext scaleContext = myComponentScaleContext;
      if (scaleContext == null) {
        scaleContext = ScaleContext.create(myEditor.getContentComponent());
        myComponentScaleContext = scaleContext;
      }
      return scaleContext;
    }

    private void paintWhitespace(
      float x,
      int y,
      int start,
      int end,
      LineWhitespacePaintingStrategy whitespacePaintingStrategy,
      VisualLineFragment fragment,
      BasicStroke stroke,
      float scale,
      List<Consumer<Graphics2D>> textTasks
    ) {
      if (!whitespacePaintingStrategy.showAnyWhitespace()) return;

      boolean restoreStroke = false;
      Stroke defaultStroke = myGraphics.getStroke();
      Color whitespacesColor = myColorsScheme.getColor(EditorColors.WHITESPACES_COLOR);
      Color tabsColor = myColorsScheme.getColor(EditorColors.TABS_COLOR);

      boolean isRtl = fragment.isRtl();
      int baseStartOffset = fragment.getStartOffset();
      int startOffset = isRtl ? baseStartOffset - start : baseStartOffset + start;
      int yToUse = y - 1;
      // making center point lie at the center of device pixel
      float dotY = roundToPixelCenter(yToUse + 1 - myAscent + myLineHeight / 2.) - scale / 2;

      CharSequence chars = myDocument.luckyChars();
      for (int i = start; i < end; i++) {
        int charOffset = isRtl ? baseStartOffset - i - 1 : baseStartOffset + i;
        char c = chars.charAt(charOffset);
        if (" \t\u3000".indexOf(c) >= 0 && whitespacePaintingStrategy.showWhitespaceAtOffset(charOffset, myCaretDataInView)) {
          float charStartX = fragment.offsetToX(x, startOffset, isRtl ? baseStartOffset - i : baseStartOffset + i);
          float charEndX = fragment.offsetToX(x, startOffset, isRtl ? baseStartOffset - i - 1 : baseStartOffset + i + 1);
          int startX = (int)charStartX;
          int endX = (int)charEndX;

          if (c == ' ') {
            myWhitespaceDots.add(roundToPixelCenter((charStartX + charEndX) / 2.) - scale / 2, dotY);
          }
          else if (c == '\t') {
            double strokeWidth = Math.max(scale, PaintUtil.devPixel(myGraphics));
            switch (AdvancedSettings.getEnum(EDITOR_TAB_PAINTING, TabCharacterPaintMode.class)) {
              case LONG_ARROW -> {
                int tabEndX = endX - (int)(myViewSnapshot.plainSpaceWidth() / 4);
                int height = myViewSnapshot.charHeight();
                Color tabColor = tabsColor == null ? null : ColorUtil.mix(myBackgroundColor, tabsColor, 0.7);
                textTasks.add(g -> {
                  int halfHeight = height / 2;
                  int yMid = yToUse - halfHeight;
                  int yTop = yToUse - height;
                  g.setColor(tabColor);
                  LinePainter2D.paint(g, startX, yMid, tabEndX, yMid, LinePainter2D.StrokeType.INSIDE, strokeWidth);
                  LinePainter2D.paint(g, tabEndX, yToUse, tabEndX, yTop, LinePainter2D.StrokeType.INSIDE, strokeWidth);
                  g.fillPolygon(new int[]{tabEndX - halfHeight, tabEndX - halfHeight, tabEndX}, new int[]{yToUse, yTop, yMid}, 3);
                });
              }
              case ARROW -> {
                int tabLineHeight = calcFeatureSize(4, scale);
                int tabLineWidth = Math.min(endX - startX, calcFeatureSize(3, scale));
                int xToUse = Math.min(endX - tabLineWidth, startX + tabLineWidth);
                textTasks.add(g -> {
                  g.setColor(tabsColor);
                  g.setStroke(stroke);
                  Object oldHint = g.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
                  g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                  g.drawLine(xToUse, yToUse, xToUse + tabLineWidth, yToUse - tabLineHeight);
                  g.drawLine(xToUse, yToUse - tabLineHeight * 2, xToUse + tabLineWidth, yToUse - tabLineHeight);
                  g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, oldHint);
                });
                restoreStroke = true;
              }
              default -> {
                int yMid = yToUse - myViewSnapshot.charHeight() / 2;
                int tabEndX = Math.max(startX + 1, endX - getTabGap(scale));
                textTasks.add(g -> {
                  g.setColor(tabsColor);
                  LinePainter2D.paint(g, startX, yMid, tabEndX, yMid, LinePainter2D.StrokeType.INSIDE, strokeWidth);
                });
              }
            }
          }
          else if (c == '\u3000') { // ideographic space
            int charHeight = myViewSnapshot.charHeight();
            int strokeWidth = Math.round(stroke.getLineWidth());
            textTasks.add(g -> {
              g.setColor(whitespacesColor);
              g.setStroke(stroke);
              g.drawRect(startX + JBUIScale.scale(2) + strokeWidth / 2, yToUse - charHeight + strokeWidth / 2,
                                  endX - startX - JBUIScale.scale(4) - (strokeWidth - 1), charHeight - (strokeWidth - 1));
            });
            restoreStroke = true;
          }
        }
      }
      if (restoreStroke) {
        textTasks.add((g) -> {
          g.setStroke(defaultStroke);
        });
      }
    }

    private static int getTabGap(float scale) {
      return calcFeatureSize(5, scale);
    }

    private static float getWhiteSpaceScale(@NotNull Editor editor) {
      int fontSize = editor instanceof EditorImpl editorImpl
                     ? editorImpl.getView().getEditorFontSize()
                     : editor.getColorsScheme().getEditorFontSize();
      return ((float)fontSize) / FontPreferences.DEFAULT_FONT_SIZE;
    }

    /**
     * Paints the backgrounds of the line extensions of this visual line.
     * The order is the same in both modes. They cover the highlighter backgrounds and the filling selection at the line end.
     * The virtual selection, the stub past the line end, the backgrounds after the end of a line and the right
     * margin cover them.
     */
    private void paintLineExtensionsBackground(List<LineExtensionLayout> lineExtensions, float x, LineBox lineBox) {
      for (LineExtensionLayout datum : lineExtensions) {
        float width = datum.layout().getWidth();
        paintLineExtensionBackground(datum.info().getBgColor(), x, lineBox, width);
        x += width;
      }
    }

    private void paintLineExtensionBackground(Color color, float x, LineBox lineBox, float width) {
      if (width > 0 && color != null && !myDefaultBackgrounds.isDefault(color)) {
        myBackgroundFill.fillLineExtensionBackground(new Rectangle2D.Float(x, lineBox.top(), width, lineBox.height()), color);
      }
    }

    private void paintLineExtensions(List<LineExtensionLayout> lineExtensions, int visualLine, int logicalLine, float x, int y) {
      if (lineExtensions.isEmpty()) {
        return;
      }
      for (LineExtensionLayout datum : lineExtensions) {
        x = paintStandaloneTextWithEffect(datum.layout(), x, y, datum.info().getColor(), datum.info().getEffectColor(), datum.info().getEffectType());
      }
      int currentLineWidth = myCorrector.lineWidth(visualLine, x);
      EditorSizeManager sizeManager = myView.getSizeManager();
      if (currentLineWidth > sizeManager.getMaxLineWithExtensionWidth()) {
        sizeManager.setMaxLineWithExtensionWidth(logicalLine, currentLineWidth);
        myEditor.getContentComponent().revalidate();
      }
    }

    /**
     * Adds the backgrounds and the effects after the end of a line, in one pass over the markup model.
     * In both modes, the backgrounds cover all other backgrounds, also the selection and the backgrounds of the line extensions.
     * Without rounding, it paints each background at once. While the editor rounds, the model fills each one as a box of
     * its own. {@code effects} gets the effects of the highlighters that start in the clip.
     * It also takes the backgrounds of the highlighters that start on the dry-run rows.
     * The offsets are the start of the first visited line and the start of the line after the last visited line.
     */
    private void addHighlightersAfterEndOfLine(
      MarkupModelEx markupModel,
      int startOffset,
      int endOffset,
      List<Runnable> effects
    ) {
      markupModel.processRangeHighlightersOverlappingWith(startOffset, endOffset, highlighter -> {
        addHighlighterAfterEndOfLine(highlighter, startOffset, effects);
        return true;
      });
    }

    private void addHighlighterAfterEndOfLine(RangeHighlighterEx highlighter, int minStartOffset, List<Runnable> effects) {
      AfterLineEndPosition position = getAfterEndOfLinePosition(highlighter, minStartOffset);
      if (position == null) return;
      TextAttributes attributes = highlighter.getTextAttributes(myColorsScheme);
      if (attributes == null) return;
      float x = position.x();
      int y = position.y();
      int startOffset = highlighter.getStartOffset();
      if (attributes.hasEffects() && startOffset >= myStartOffset && startOffset <= myEndOffset) {
        effects.add(() -> paintEffectsAfterEndOfLine(attributes, x, y));
      }
      Color color = attributes.getBackgroundColor();
      if (color == null || myDefaultBackgrounds.isDefault(color)) return;
      float width = myViewSnapshot.plainSpaceWidth();
      BackgroundLayer layer = BackgroundLayer.highlighter(highlighter, color, myRoundedHighlighting, myHuggingHighlighting);
      LineBox lineBox = lineBoxOf(position.visualLine(), y);
      myBackgroundFill.fillAfterLineEndBox(new Rectangle2D.Float(x, lineBox.top(), width, lineBox.height()), layer);
    }

    /**
     * Gives the line box of {@code visualLine}, whose text row starts at {@code y}.
     * A line of the sticky lines panel has no headroom and no footroom.
     */
    private LineBox lineBoxOf(int visualLine, int y) {
      if (myStickyLinePainting) {
        return new LineBox(y, myLineHeight);
      }
      LineRooms.VisualLineRoom room = myViewSnapshot.lineRooms().room(visualLine);
      int headroom = room.getHeadroom();
      return new LineBox(y - headroom, headroom + myLineHeight + room.getFootroom());
    }

    private void paintEffectsAfterEndOfLine(TextAttributes attributes, float x, int y) {
      float xTo = x + myViewSnapshot.plainSpaceWidth() - 1;
      int y1 = y + myAscent;
      attributes.forEachEffect(
        (type, color) -> paintTextEffect(x, xTo, y1, color, type, false)
      );
    }

    private @Nullable AfterLineEndPosition getAfterEndOfLinePosition(RangeHighlighterEx highlighter, int minStartOffset) {
      int startOffset = highlighter.getStartOffset();
      if (startOffset < minStartOffset || !highlighter.isAfterEndOfLine()) {
        return null;
      }
      int line = myDocument.lineNumber(startOffset);
      int lineEndOffset = myDocument.lineEndOffset(line);
      if (myFoldingModel.isOffsetCollapsed(lineEndOffset)) return null;
      Point2D lineEnd = myView.offsetToXY(lineEndOffset, true, false);
      int visualLine = myView.offsetToVisualLine(myDocument, lineEndOffset, line, false);
      return new AfterLineEndPosition((float)lineEnd.getX(), (int)lineEnd.getY() + myYShift, visualLine);
    }

    /**
     * The position after the end of a logical line, with the y shift of the paint, and the visual line of that position.
     * Thread-safe.
     */
    private record AfterLineEndPosition(float x, int y, int visualLine) {
    }

    private void paintBorderEffect(EditorHighlighter highlighter) {
      HighlighterIterator it = highlighter.createIterator(myStartOffset);
      var lexerIterator = it instanceof LexerEditorHighlighter.HighlighterIteratorImpl impl ? impl : null;
      // The last two attributes without a border. A lexer iterator moves at once over the next tokens with these attributes.
      TextAttributes withoutBorder = null;
      TextAttributes otherWithoutBorder = null;
      while (!it.atEnd() && it.getStart() < myEndOffset) {
        TextAttributes attributes = it.getTextAttributes();
        EffectDescriptor borderDescriptor = getBorderDescriptor(attributes);
        if (borderDescriptor != null) {
          paintBorderEffect(it.getStart(), it.getEnd(), borderDescriptor);
        }
        else if (lexerIterator != null && attributes != null) {
          if (attributes != withoutBorder) {
            otherWithoutBorder = withoutBorder;
            withoutBorder = attributes;
          }
          lexerIterator.advanceOverAttributes(withoutBorder, otherWithoutBorder != null ? otherWithoutBorder : withoutBorder, myEndOffset);
        }
        it.advance();
      }
    }

    private void paintBorderEffects(List<BorderEffect> effects) {
      for (BorderEffect effect : effects) {
        paintBorderEffect(effect.startOffset(), effect.endOffset(), effect.descriptor());
      }
    }

    /**
     * @return {@link EffectDescriptor descriptor} of border effect if attributes contains a border effect with not null color and
     *         null otherwise
     */
    @Contract("null -> null")
    private static @Nullable EffectDescriptor getBorderDescriptor(@Nullable TextAttributes attributes) {
      return attributes == null || !attributes.hasEffects()
             ? null
             : TextAttributesEffectsBuilder.create(attributes).getEffectDescriptor(TextAttributesEffectsBuilder.EffectSlot.FRAME_SLOT);
    }

    private void paintBorderEffect(int startOffset, int endOffset, EffectDescriptor borderDescriptor) {
      startOffset = DocumentTextUtil.alignToCodePointBoundary(myDocument, startOffset);
      endOffset = DocumentTextUtil.alignToCodePointBoundary(myDocument, endOffset);
      FoldRegion foldRegion = myFoldingModel.getCollapsedRegionAtOffset(startOffset);
      if (foldRegion != null && endOffset <= foldRegion.getEndOffset()) {
        return;
      }
      if (!myClipDetector.rangeCanBeVisible(startOffset, endOffset)) {
        return;
      }
      int startLine = myDocument.lineNumber(startOffset);
      int endLine = myDocument.lineNumber(endOffset);
      if (startLine + 1 == endLine &&
          startOffset == myDocument.lineStartOffset(startLine) &&
          endOffset == myDocument.lineStartOffset(endLine)) {
        // special case of line highlighters
        endLine--;
        endOffset = myDocument.lineEndOffset(endLine);
      }
      boolean rounded = borderDescriptor.effectType == EffectType.ROUNDED_BOX;
      int margin = borderDescriptor.effectType == EffectType.SLIGHTLY_WIDER_BOX ? 1 : 0;
      myGraphics.setColor(borderDescriptor.effectColor);
      int startVisualLine = myView.offsetToVisualLine(startOffset, false);
      int endVisualLine = myView.offsetToVisualLine(endOffset, true);
      if (startVisualLine == endVisualLine) {
        int y = myView.visualLineToY(startVisualLine) + myYShift;
        FloatList ranges = adjustedLogicalRangeToVisualRanges(startOffset, endOffset);
        for (int i = 0; i < ranges.size() - 1; i += 2) {
          float startX = myCorrector.singleLineBorderStart(ranges.getFloat(i));
          if (startX - margin >= myCorrector.startX(startVisualLine)) {
            startX -= margin;
          }
          float endX = myCorrector.singleLineBorderEnd(ranges.getFloat(i + 1)) + margin;
          drawSimpleBorder(startX, endX, y, rounded);
        }
      }
      else {
        FloatList leadingRanges = adjustedLogicalRangeToVisualRanges(
          startOffset, myView.visualPositionToOffset(new VisualPosition(startVisualLine, Integer.MAX_VALUE, true)));
        FloatList trailingRanges = adjustedLogicalRangeToVisualRanges(myView.visualLineToOffset(endVisualLine), endOffset);
        if (!leadingRanges.isEmpty() && !trailingRanges.isEmpty()) {
          int minX = Math.min(myCorrector.minX(startVisualLine, endVisualLine), (int)leadingRanges.getFloat(0));
          int maxX = Math.max(myCorrector.maxX(startVisualLine, endVisualLine), (int)trailingRanges.getFloat(trailingRanges.size() - 1));
          boolean containsInnerLines = endVisualLine > startVisualLine + 1;
          int lineHeight = myLineHeight - 1;
          int leadingTopY = myView.visualLineToY(startVisualLine) + myYShift;
          int leadingBottomY = leadingTopY + lineHeight;
          int trailingTopY = myView.visualLineToY(endVisualLine) + myYShift;
          int trailingBottomY = trailingTopY + lineHeight;
          float start = 0;
          float end = 0;
          float leftGap = leadingRanges.getFloat(0) - (containsInnerLines ? minX : trailingRanges.getFloat(0));
          int adjustY = leftGap == 0 ? 2 : leftGap > 0 ? 1 : 0; // avoiding 1-pixel gap between aligned lines
          for (int i = 0; i < leadingRanges.size() - 1; i += 2) {
            start = leadingRanges.getFloat(i);
            end = leadingRanges.getFloat(i + 1);
            if (i > 0) {
              drawLine(leadingRanges.getFloat(i - 1), leadingBottomY, start, leadingBottomY, rounded);
            }
            drawLine(start, leadingBottomY + (i == 0 ? adjustY : 0), start, leadingTopY, rounded);
            if ((i + 2) < leadingRanges.size()) {
              drawLine(start, leadingTopY, end, leadingTopY, rounded);
              drawLine(end, leadingTopY, end, leadingBottomY, rounded);
            }
          }
          end = Math.max(end, maxX);
          drawLine(start, leadingTopY, end, leadingTopY, rounded);
          drawLine(end, leadingTopY, end, trailingTopY - 1, rounded);
          float targetX = trailingRanges.getFloat(trailingRanges.size() - 1);
          drawLine(end, trailingTopY - 1, targetX, trailingTopY - 1, rounded);
          adjustY = end == targetX ? -2 : -1; // for lastX == targetX we need to avoid a gap when rounding is used
          for (int i = trailingRanges.size() - 2; i >= 0; i -= 2) {
            start = trailingRanges.getFloat(i);
            end = trailingRanges.getFloat(i + 1);

            drawLine(end, trailingTopY + (i == 0 ? adjustY : 0), end, trailingBottomY, rounded);
            drawLine(end, trailingBottomY, start, trailingBottomY, rounded);
            drawLine(start, trailingBottomY, start, trailingTopY, rounded);
            if (i > 0) {
              drawLine(start, trailingTopY, trailingRanges.getFloat(i - 1), trailingTopY, rounded);
            }
          }
          float lastX = start;
          if (containsInnerLines) {
            if (start != minX) {
              drawLine(start, trailingTopY, start, trailingTopY - 1, rounded);
              drawLine(start, trailingTopY - 1, minX, trailingTopY - 1, rounded);
              drawLine(minX, trailingTopY - 1, minX, leadingBottomY + 1, rounded);
            }
            else {
              drawLine(minX, trailingTopY, minX, leadingBottomY + 1, rounded);
            }
            lastX = minX;
          }
          targetX = leadingRanges.getFloat(0);
          if (lastX < targetX) {
            drawLine(lastX, leadingBottomY + 1, targetX, leadingBottomY + 1, rounded);
          }
          else {
            drawLine(lastX, leadingBottomY + 1, lastX, leadingBottomY, rounded);
            drawLine(lastX, leadingBottomY, targetX, leadingBottomY, rounded);
          }
        }
      }
    }

    private void drawSimpleBorder(float xStart, float xEnd, float y, boolean rounded) {
      Shape border = getBorderShape(xStart, y, xEnd - xStart, myLineHeight, 1, rounded);
      if (border != null) {
        Object old = myGraphics.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
        myGraphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        myGraphics.fill(border);
        myGraphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, old);
      }
    }

    private static Shape getBorderShape(float x, float y, float width, int height, int thickness, boolean rounded) {
      if (width <= 0 || height <= 0) return null;
      Shape outer = rounded
                    ? new RoundRectangle2D.Float(x, y, width, height, 2, 2)
                    : new Rectangle2D.Float(x, y, width, height);
      int doubleThickness = 2 * thickness;
      if (width <= doubleThickness || height <= doubleThickness) return outer;
      Shape inner = new Rectangle2D.Float(x + thickness, y + thickness, width - doubleThickness, height - doubleThickness);

      Path2D path = new Path2D.Float(Path2D.WIND_EVEN_ODD);
      path.append(outer, false);
      path.append(inner, false);
      return path;
    }

    private void drawLine(float x1, int y1, float x2, int y2, boolean rounded) {
      if (rounded) {
        UIUtil.drawLinePickedOut(myGraphics, (int)x1, y1, (int)x2, y2);
      }
      else {
        LinePainter2D.paint(myGraphics, (int)x1, y1, (int)x2, y2);
      }
    }

    /**
     * Returns ranges obtained from {@link #logicalRangeToVisualRanges(int, int)}, adjusted for painting range border - lines should
     * line inside target ranges (except for empty range). Target offsets are supposed to be located on the same visual line.
     */
    private FloatList adjustedLogicalRangeToVisualRanges(int startOffset, int endOffset) {
      FloatList ranges = logicalRangeToVisualRanges(startOffset, endOffset);
      for (int i = 0; i < ranges.size() - 1; i += 2) {
        float startX = ranges.getFloat(i);
        float endX = ranges.getFloat(i + 1);
        if (startX == endX) {
          if (startX > 0) {
            startX--;
          }
          else {
            endX++;
          }
        }
        else {
          endX--;
        }
        ranges.set(i, startX);
        ranges.set(i + 1, endX);
      }
      return ranges;
    }


    /**
     * Returns a list of pairs of x coordinates for visual ranges representing given logical range. If
     * {@code startOffset == endOffset}, a pair of equal numbers is returned, corresponding to target position. Target offsets are
     * supposed to be located on the same visual line.
     */
    private FloatList logicalRangeToVisualRanges(int startOffset, int endOffset) {
      assert startOffset <= endOffset;
      FloatList result = new FloatArrayList();
      if (myDocument.length() == 0) {
        int minX = myCorrector.emptyTextX();
        result.add(minX);
        result.add(minX);
      }
      else {
        float lastX = -1;
        var fragments = VisualLineFragmentsIterator.createAligned(
          myView,
          myViewSnapshot,
          startOffset,
          false,
          myState
        );
        for (var fragment : fragments) {
          int minOffset = fragment.getMinOffset();
          int maxOffset = fragment.getMaxOffset();
          if (startOffset == endOffset) {
            lastX = fragment.getEndX();
            Inlay<?> inlay = fragment.getInlay();
            if (inlay != null) {
              if (startOffset == minOffset && inlay.isRelatedToPrecedingText()) {
                float x = fragment.getStartX();
                result.add(x);
                result.add(x);
                break;
              }
              else {
                continue;
              }
            }
            if (startOffset >= minOffset && startOffset < maxOffset) {
              float x = fragment.offsetToX(startOffset);
              result.add(x);
              result.add(x);
              break;
            }
          }
          else if (startOffset < maxOffset && endOffset > minOffset) {
            float x1 = minOffset == maxOffset ? fragment.getStartX() : fragment.offsetToX(Math.max(minOffset, startOffset));
            float x2 = minOffset == maxOffset ? fragment.getEndX() : fragment.offsetToX(Math.min(maxOffset, endOffset));
            if (x1 > x2) {
              float tmp = x1;
              x1 = x2;
              x2 = tmp;
            }
            if (result.isEmpty() || x1 > result.getFloat(result.size() - 1)) {
              result.add(x1);
              result.add(x2);
            }
            else {
              result.set(result.size() - 1, x2);
            }
          }
        }
        if (startOffset == endOffset && result.isEmpty() && lastX >= 0) {
          result.add(lastX);
          result.add(lastX);
        }
      }
      return result;
    }

    private void paintComposedTextDecoration() {
      TextRange composedTextRange = myEditor.getComposedTextRange();
      if (composedTextRange != null) {
        Point2D p1 = myView.offsetToXY(Math.min(composedTextRange.getStartOffset(), myDocument.length()), true, false);
        Point2D p2 = myView.offsetToXY(Math.min(composedTextRange.getEndOffset(), myDocument.length()), false, true);

        int y = (int)p1.getY() + myAscent + 1 + myYShift;

        myGraphics.setStroke(IME_COMPOSED_TEXT_UNDERLINE_STROKE);
        myGraphics.setColor(myColorsScheme.getDefaultForeground());
        LinePainter2D.paint(myGraphics, (int)p1.getX(), y, (int)p2.getX(), y);
      }
    }

    private void paintBlockInlays(Int2ObjectMap<TextAttributes> betweenLinesAttributes) {
      if (!myInlayModel.hasBlockElements()) {
        return;
      }
      int startX = myInsets.left;
      int lineCount = myView.getVisibleLineCount(myDocument);
      VisualLinesIterator visLinesIterator = new VisualLinesIterator(myDocument, myView, myStartVisualLine);
      while (!visLinesIterator.atEnd()) {
        int visualLine = visLinesIterator.getVisualLine();
        if (visualLine > myEndVisualLine || visualLine >= lineCount) {
          break;
        }
        int y = visLinesIterator.getY() + myYShift;
        int headroom = myStickyLinePainting ? 0 : visLinesIterator.getHeadroom();
        int footroom = myStickyLinePainting ? 0 : visLinesIterator.getFootroom();

        int curY = y - headroom;
        List<Inlay<?>> inlaysAbove = visLinesIterator.getBlockInlaysAbove();
        if (!inlaysAbove.isEmpty()) {
          TextAttributes attributes = getInlayAttributes(betweenLinesAttributes, visualLine);
          for (Inlay<?> inlay : inlaysAbove) {
            if (curY <= myClip.y + myYShift) break;
            int height = inlay.getHeightInPixels();
            if (height > 0) {
              int newY = curY - height;
              inlay.getRenderer().paint(inlay, myGraphics, new Rectangle2D.Double(startX, newY, inlay.getWidthInPixels(), height),
                                        attributes);
              curY = newY;
            }
          }
        }
        curY = y + visLinesIterator.getLineHeight() + footroom;
        List<Inlay<?>> inlaysBelow = visLinesIterator.getBlockInlaysBelow();
        if (!inlaysBelow.isEmpty()) {
          TextAttributes attributes = getInlayAttributes(betweenLinesAttributes, visualLine + 1);
          for (Inlay<?> inlay : inlaysBelow) {
            if (curY >= myClip.y + myClip.height + myYShift) break;
            int height = inlay.getHeightInPixels();
            if (height > 0) {
              inlay.getRenderer().paint(inlay, myGraphics, new Rectangle2D.Double(startX, curY, inlay.getWidthInPixels(), height),
                                        attributes);
              curY += height;
            }
          }
        }
        visLinesIterator.advance();
      }
    }

    private static TextAttributes getInlayAttributes(Int2ObjectMap<TextAttributes> betweenLinesAttributes, int visualLine) {
      TextAttributes attributes = betweenLinesAttributes.get(visualLine);
      if (attributes != null) return attributes;
      // inlay shown below last document line
      return new TextAttributes();
    }

    /**
     * The backgrounds of a block inlay band: the top one, and the top one of those that fill the line.
     * Each is null when no such background crosses the band.
     */
    private record BetweenLinesLayers(@Nullable BackgroundLayer top, @Nullable BackgroundLayer filling) {
    }

    /**
     * Gives the backgrounds of the block inlay band above the bottom visual line: of a highlighter, or of the selection.
     * The band takes the style of the top background that crosses it.
     * So while the editor rounds, the band joins the shape of the visual lines above and below it.
     */
    private @NotNull BetweenLinesLayers getBetweenLinesBackgroundLayers(boolean selection, int bottomVisualLineStartOffset) {
      final class MyProcessor implements Processor<RangeHighlighterEx> {
        private @Nullable BackgroundLayer top;
        private @Nullable BackgroundLayer filling;

        private MyProcessor(boolean selection) {
          if (selection && mySelectionLayer != null) {
            top = mySelectionLayer;
            if (!top.getHugs()) {
              filling = top;
            }
          }
        }

        @Override
        public boolean process(RangeHighlighterEx highlighterEx) {
          int layer = highlighterEx.getLayer();
          boolean exactRange = highlighterEx.getTargetArea() == HighlighterTargetArea.EXACT_RANGE;
          boolean hugs = myHuggingHighlighting && exactRange;
          boolean aboveTop = layer > layerOf(top);
          boolean aboveFilling = !hugs && layer > layerOf(filling);
          if ((aboveTop || aboveFilling) &&
              highlighterEx.getAffectedAreaStartOffset() < bottomVisualLineStartOffset &&
              highlighterEx.getAffectedAreaEndOffset() > bottomVisualLineStartOffset - (exactRange ? 0 : 1)) {
            TextAttributes attributes = highlighterEx.getTextAttributes(myColorsScheme);
            Color backgroundColor = attributes == null ? null : attributes.getBackgroundColor();
            if (backgroundColor != null) {
              BackgroundLayer candidate =
                BackgroundLayer.highlighter(highlighterEx, backgroundColor, myRoundedHighlighting, myHuggingHighlighting);
              if (aboveTop) {
                top = candidate;
              }
              if (aboveFilling) {
                filling = candidate;
              }
            }
          }
          return true;
        }

      }
      MyProcessor processor = new MyProcessor(selection);
      myDocMarkup.processRangeHighlightersOverlappingWith(bottomVisualLineStartOffset, bottomVisualLineStartOffset, processor);
      myEditorMarkup.processRangeHighlightersOverlappingWith(bottomVisualLineStartOffset, bottomVisualLineStartOffset, processor);
      return new BetweenLinesLayers(processor.top, processor.filling);
    }

    /**
     * Gives the layer index of {@code layer}, or the lowest index for no layer.
     */
    private static int layerOf(@Nullable BackgroundLayer layer) {
      return layer == null ? Integer.MIN_VALUE : layer.getLayer();
    }

    /**
     * Gives an iteration over the attributes from {@code start} to {@code end}, with all highlighters and no fold region.
     */
    private @NotNull IterationState iterationState(int start, int end, @Nullable CaretData caretData, boolean backwards) {
      return new IterationState(
        myEditor,
        myDocument,
        myView.getHighlighter(),
        start,
        end,
        caretData,
        false,
        false,
        false,
        backwards,
        myIterationAppearance,
        myIterationAttributesCache
      );
    }

    private void paintLineFragments(VisualLinesIterator visLineIterator,
                                    int y,
                                    VisualLineFragmentPainter painter,
                                    @Nullable FloatConsumer marginWidthConsumer) {
      int visualLine = visLineIterator.getVisualLine();
      float x = myCorrector.startX(visualLine) + (visualLine == 0 ? myView.getPrefixTextWidthInPixels() : 0);
      int offset = visLineIterator.getVisualLineStartOffset();
      int visualLineEndOffset = visLineIterator.getVisualLineEndOffset();
      IterationState it = null;
      int prevEndOffset = -1;
      boolean firstFragment = true;
      int maxColumn = 0;
      int endLogicalLine = visLineIterator.getEndLogicalLine();
      boolean marginReached = false;
      double visitStartX = myClip.getMinX() - myVisitMargin;
      double visitEndX = myClip.getMaxX() + myVisitMargin;
      var fragments = VisualLineFragmentsIterator.createAligned(
        myView,
        myViewSnapshot,
        visLineIterator,
        myState,
        myComponentScaleContextSupplier
      );
      for (var fragment : fragments) {
        int fragmentStartOffset = fragment.getStartOffset();
        int start = fragmentStartOffset;
        int end = fragment.getEndOffset();
        x = fragment.getStartX();
        if (firstFragment) {
          firstFragment = false;
          SoftWrapEx softWrap = visLineIterator.getStartSoftWrap();
          if (softWrap != null || myState.isRightAligned()) {
            prevEndOffset = offset;
            int previousOffset = offset == 0 ? 0 : DocumentTextUtil.getPreviousCodePointOffset(myDocument, offset);
            it = iterationState(previousOffset, visualLineEndOffset, myCaretData, false);
            if (it.getEndOffset() <= offset) {
              it.advance();
            }
            if (x >= visitStartX) {
              List<BackgroundLayer> layers;
              if (it.getStartOffset() == offset) {
                layers = it.getBreakBackgroundLayers(false);
              } else {
                layers = it.getBackgroundLayers();
              }
              painter.paintBeforeLineStart(it, layers, softWrap, fragment.getStartVisualColumn(), x, y);
            }
          }
        }
        FoldRegion foldRegion = fragment.getFoldRegion();
        if (foldRegion == null) {
          if (start != prevEndOffset) {
            it = iterationState(start, fragment.isRtl() ? offset : visualLineEndOffset, myCaretData, fragment.isRtl());
          }
          prevEndOffset = end;
          assert it != null;
          if (start == end) { // special case of inlays
            if (start == it.getEndOffset() && !it.atEnd()) {
              it.advance();
            }
            float xNew = fragment.getEndX();
            if (xNew >= visitStartX) {
              boolean atBreak = it.getStartOffset() == start;
              List<BackgroundLayer> layers = atBreak ? it.getBreakBackgroundLayers(false) : it.getBackgroundLayers();
              TextAttributes attributes = atBreak ? it.getBreakAttributes() : it.getMergedAttributes();
              painter.paint(fragment, 0, 0, attributes, layers, x, xNew, y);
            }
            x = xNew;
          }
          else {
            while (fragment.isRtl() ? start > end : start < end) {
              if (fragment.isRtl() ? it.getEndOffset() >= start : it.getEndOffset() <= start) {
                if (it.atEnd()) {
                  // The iteration state cannot cover the rest of the fragment, and advance() would not move it.
                  reportBrokenFragmentRange(fragment, it, fragmentStartOffset, start, it.getEndOffset(), end, visualLineEndOffset);
                  break;
                }
                it.advance();
              }
              int curEnd = fragment.isRtl() ? Math.max(it.getEndOffset(), end) : Math.min(it.getEndOffset(), end);
              if (fragment.isRtl() ? curEnd >= start : curEnd <= start) {
                reportBrokenFragmentRange(fragment, it, fragmentStartOffset, start, curEnd, end, visualLineEndOffset);
                break;
              }
              float xNew = fragment.offsetToX(x, start, curEnd);
              if (xNew >= visitStartX) {
                TextAttributes attributes = it.getMergedAttributes();
                List<BackgroundLayer> layers = it.getBackgroundLayers();
                painter.paint(fragment,
                              fragment.isRtl() ? fragmentStartOffset - start : start - fragmentStartOffset,
                              fragment.isRtl() ? fragmentStartOffset - curEnd : curEnd - fragmentStartOffset,
                              attributes, layers, x, xNew, y);
              }
              x = xNew;
              start = curEnd;
            }
            if (marginWidthConsumer != null && fragment.getEndLogicalLine() == endLogicalLine &&
                fragment.getStartLogicalColumn() <= myMarginColumns && fragment.getEndLogicalColumn() > myMarginColumns) {
              marginWidthConsumer.accept(fragment.visualColumnToX(fragment.logicalToVisualColumn(myMarginColumns)));
              marginReached = true;
            }
          }
        }
        else if (foldRegion instanceof CustomFoldRegion) {
          break; // real painting happens in paintAfterLineEnd
        }
        else {
          float xNew = fragment.getEndX();
          if (xNew >= visitStartX) {
            TextAttributes attributes = getFoldRegionAttributes(foldRegion);
            List<BackgroundLayer> layers = getFoldRegionBackgroundLayers(foldRegion);
            painter.paint(fragment, 0, fragment.getVisualLength(), attributes, layers, x, xNew, y);
          }
          x = xNew;
          prevEndOffset = -1;
          it = null;
        }
        if (x > visitEndX) return;
        maxColumn = fragment.getEndVisualColumn();
      }
      if (firstFragment && myState.isRightAligned()) {
        it = iterationState(offset, visualLineEndOffset, myCaretData, false);
        if (it.getEndOffset() <= offset) {
          it.advance();
        }
        painter.paintBeforeLineStart(it, it.getBreakBackgroundLayers(false), null, maxColumn, x, y);
      }
      if (it == null || it.getEndOffset() != visualLineEndOffset) {
        int lastOffset = visualLineEndOffset == offset
                         ? visualLineEndOffset
                         : DocumentTextUtil.getPreviousCodePointOffset(myDocument, visualLineEndOffset);
        boolean omitCaretRowData = visLineIterator.isCustomFoldRegionLine() && !myRegistry.isCaretLineHighlightedAtCustomFold();
        it = iterationState(lastOffset, visualLineEndOffset, CaretData.copyOf(myCaretData, omitCaretRowData), false);
      }
      if (!it.atEnd()) {
        it.advance();
      }
      assert it.atEnd();
      painter.paintAfterLineEnd(it, maxColumn, x, y);
      if (marginWidthConsumer != null && !marginReached &&
          (visualLine == myCaretModel.getVisualPosition().line || x > myMarginColumns * myViewSnapshot.plainSpaceWidth())) {
        int endLogicalColumn = myView.offsetToLogicalPosition(visualLineEndOffset).column;
        if (endLogicalColumn <= myMarginColumns) {
          marginWidthConsumer.accept(x + (myMarginColumns - endLogicalColumn) * myViewSnapshot.plainSpaceWidth());
        }
      }
    }

    /**
     * Reports an invalid text fragment range, and keeps the painting alive. See IJPL-176182.
     * <p>
     * A fragment offset comes from {@link VisualLineFragmentsIterator}, and an attribute offset comes from
     * {@link IterationState}. The two agree only while every editor model matches the document. A model that
     * updates late makes the range invalid. A fragment such as {@code SimpleGlyphFragment} then draws a negative
     * number of characters, and the graphics rejects the range. The caller drops the rest of the fragment instead.
     * <p>
     * The report holds the editor state, because this state has no known reproduction.
     * One report per paint keeps the log readable.
     */
    private void reportBrokenFragmentRange(
      VisualLineFragment fragment,
      IterationState it,
      int fragmentStartOffset,
      int start,
      int curEnd,
      int end,
      int visualLineEndOffset
    ) {
      if (myBrokenFragmentRangeReported) {
        return;
      }
      myBrokenFragmentRangeReported = true;
      String state;
      try {
        state = myEditor.dumpState();
      }
      catch (Throwable e) {
        // The models are already inconsistent, so the dump itself can fail. It must not replace the report.
        state = "the editor state is not available: " + e;
      }
      LOG.error(
        "Invalid text fragment range, the rest of the fragment is not painted" +
        ": rtl=" + fragment.isRtl() +
        ", fragmentStart=" + fragmentStartOffset +
        ", start=" + start +
        ", curEnd=" + curEnd +
        ", end=" + end +
        ", iterationStart=" + it.getStartOffset() +
        ", iterationEnd=" + it.getEndOffset() +
        ", iterationAtEnd=" + it.atEnd() +
        ", visualLineEnd=" + visualLineEndOffset,
        new Attachment("editorState.txt", state)
      );
    }

    private TextAttributes getFoldRegionAttributes(FoldRegion foldRegion) {
      TextAttributes selectionAttributes = isSelected(foldRegion) ? mySelectionModel.getTextAttributes() : null;
      TextAttributes defaultAttributes = getDefaultAttributes();
      if (myFocusModeModel.isInFocusMode(foldRegion)) {
        return ObjectUtils.notNull(myEditor.getUserData(FocusModeModel.FOCUS_MODE_ATTRIBUTES), getDefaultAttributes());
      }
      TextAttributes foldAttributes = myView.getPlaceholderAttributes(foldRegion);
      if (foldAttributes != null) {
        foldAttributes = debugZombieFoldRegion(foldRegion, foldAttributes);
      }
      TextAttributes result = mergeAttributes(mergeAttributes(selectionAttributes, foldAttributes), defaultAttributes);
      if (selectionAttributes == null && FoldingKeys.PLACEHOLDER_ATTRIBUTES.isIn(foldRegion)) {
        result = result.clone();
        result.setBackgroundColor(ObjectUtils.notNull(getFoldedTextBackground(foldRegion), defaultAttributes.getBackgroundColor()));
      }
      return result;
    }

    private @NotNull List<BackgroundLayer> getFoldRegionBackgroundLayers(FoldRegion foldRegion) {
      boolean rounded = myRoundedHighlighting;
      if (myFocusModeModel.isInFocusMode(foldRegion)) {
        TextAttributes focusModeAttributes = myEditor.getUserData(FocusModeModel.FOCUS_MODE_ATTRIBUTES);
        Color color = focusModeAttributes == null ? null : focusModeAttributes.getBackgroundColor();
        if (color == null) return List.of();
        return List.of(BackgroundLayer.syntax(color, rounded, false));
      }
      List<BackgroundLayer> layers = new ArrayList<>(2);
      boolean selected = isSelected(foldRegion);
      if (selected && mySelectionLayer != null) {
        layers.add(mySelectionLayer);
      }
      Color placeholderColor;
      if (FoldingKeys.PLACEHOLDER_ATTRIBUTES.isIn(foldRegion)) {
        placeholderColor = selected ? null : getFoldedTextBackground(foldRegion);
      }
      else {
        TextAttributes placeholderAttributes = myFoldingModel.getPlaceholderAttributes();
        placeholderColor = placeholderAttributes == null ? null : placeholderAttributes.getBackgroundColor();
      }
      if (placeholderColor != null) {
        layers.add(BackgroundLayer.foldPlaceholder(placeholderColor, rounded));
      }
      if (rounded) {
        addStraightLayersAtStart(foldRegion, layers);
      }
      return layers;
    }

    /**
     * Adds the straight backgrounds at the start of {@code foldRegion} below the {@code layers} of its placeholder.
     * These are the caret row and the line highlighters.
     */
    private void addStraightLayersAtStart(FoldRegion foldRegion, List<BackgroundLayer> layers) {
      List<BackgroundLayer> startLayers = fullLineLayersAt(foldRegion.getStartOffset());
      for (int i = 0; i < startLayers.size(); i++) {
        BackgroundLayer layer = startLayers.get(i);
        if (!layer.isRounded()) {
          layers.add(layer);
        }
      }
    }

    /**
     * Gives the backgrounds at {@code offset} of the selection, the caret row and the line highlighters.
     * The calls are cheap while their offsets grow.
     */
    private @NotNull List<BackgroundLayer> fullLineLayersAt(int offset) {
      IterationState state = myFullLineState;
      if (state == null || offset < state.getStartOffset() || state.atEnd()) {
        int end = Math.max(offset, myView.visualLineToOffset(myLastVisitedLine + 1));
        state = new IterationState(
          myEditor,
          myDocument,
          myView.getHighlighter(),
          offset,
          end,
          myCaretData,
          true,
          false,
          false,
          false,
          myIterationAppearance,
          myIterationAttributesCache
        );
        myFullLineState = state;
      }
      while (state.getEndOffset() <= offset && !state.atEnd()) {
        state.advance();
      }
      return state.getBackgroundLayers();
    }

    private @Nullable Color getFoldedTextBackground(FoldRegion foldRegion) {
      IterationState state = iterationState(foldRegion.getStartOffset(), foldRegion.getEndOffset(), myCaretData, false);
      return state.getMergedAttributes().getBackgroundColor();
    }

    @SuppressWarnings("UseJBColor")
    private TextAttributes getDefaultAttributes() {
      TextAttributes attributes = myColorsScheme.getAttributes(HighlighterColors.TEXT);
      if (attributes.getForegroundColor() == null) attributes.setForegroundColor(Color.black);
      if (attributes.getBackgroundColor() == null) attributes.setBackgroundColor(Color.white);
      return attributes;
    }

    private boolean isSelected(FoldRegion foldRegion) {
      int regionStart = foldRegion.getStartOffset();
      int regionEnd = foldRegion.getEndOffset();
      int[] selectionStarts = mySelectionModel.getBlockSelectionStarts();
      int[] selectionEnds = mySelectionModel.getBlockSelectionEnds();
      for (int i = 0; i < selectionStarts.length; i++) {
        int start = selectionStarts[i];
        int end = selectionEnds[i];
        if (regionStart >= start && regionEnd <= end) return true;
      }
      return false;
    }

    private static TextAttributes mergeAttributes(TextAttributes primary, TextAttributes secondary) {
      if (primary == null) return secondary;
      if (secondary == null) return primary;
      TextAttributes result =
        new TextAttributes(primary.getForegroundColor() == null ? secondary.getForegroundColor() : primary.getForegroundColor(),
                           primary.getBackgroundColor() == null ? secondary.getBackgroundColor() : primary.getBackgroundColor(),
                           null, null,
                           primary.getFontType() == Font.PLAIN ? secondary.getFontType() : primary.getFontType());
      FontFamilies fontFamilies = primary.getFontFamilies();
      result.setFontFamilies(fontFamilies != null ? fontFamilies : secondary.getFontFamilies());

      return TextAttributesEffectsBuilder.create(secondary).coverWith(primary).applyTo(result);
    }

    // local copy of com.intellij.codeInsight.folding.impl.CodeFoldingManagerImpl.FRONTEND_CREATED
    // to avoid circular dependency.
    private static final Key<Boolean> FRONTEND_CREATED = Key.create("FRONTEND_CREATED");
    private TextAttributes debugZombieFoldRegion(@NotNull FoldRegion region, @NotNull TextAttributes foldAttributes) {
      if (myRegistry.isMarkupCacheDebugEnabled() && region.getUserData(FoldingKeys.ZOMBIE_REGION_KEY) != null) {
        TextAttributes zombieAttr = foldAttributes.clone();
        zombieAttr.setEffectType(EffectType.STRIKEOUT);
        if (FRONTEND_CREATED.isIn(region)) {
          zombieAttr.setEffectColor(JBColor.MAGENTA);
        } else {
          zombieAttr.setEffectColor(JBColor.DARK_GRAY);
        }
        return zombieAttr;
      }
      return foldAttributes;
    }
  }
}
