// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hint;

import com.intellij.ide.TooltipEvent;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.util.NlsContexts.Tooltip;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.ColorUtil;
import com.intellij.ui.ExperimentalUI;
import com.intellij.ui.HintHint;
import com.intellij.ui.LightweightHint;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.update.ComparableObject;
import com.intellij.xml.util.XmlStringUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Point;
import java.util.List;

public class LineTooltipRenderer extends ComparableObject.Impl implements TooltipRenderer {

  public static final int CONTENT_PADDING = 20;

  @ApiStatus.Internal
  public static final String DESCRIPTION_CLASS = "tooltip-description";

  @ApiStatus.Internal
  public static final String DESCRIPTION_TITLE_CLASS = "tooltip-description-title";

  /**
   * Html-like text for showing
   * Please note that the tooltip size is calculated dynamically based on the html so
   * if the html content doesn't allow soft line breaks the tooltip can be too big for showing
   * e.g.
   * <br>
   * very nbsp; long nbsp; text nbsp; with nbsp; 'nbsp;' as spaces cannot be break
   */
  protected @Tooltip @Nullable String myText;

  //mostly is used as a marker that we are in popup with description
  protected final int myCurrentWidth;

  @FunctionalInterface
  public interface TooltipReloader {
    void reload(boolean toExpand);
  }

  public LineTooltipRenderer(@Nullable @Tooltip String text, Object @NotNull [] comparable) {
    this(text, 0, comparable);
  }

  public LineTooltipRenderer(@Nullable @Tooltip String text, int width, Object @NotNull [] comparable) {
    super(comparable);
    myCurrentWidth = width;
    myText = text;
  }

  @Override
  public LightweightHint show(@NotNull Editor editor,
                              @NotNull Point p,
                              boolean alignToRight,
                              @NotNull TooltipGroup group,
                              @NotNull HintHint hintHint) {
    LightweightHint hint = createHint(editor, p, alignToRight, group, hintHint, true, true,
                                      null);
    if (hint != null) {
      HintManagerImpl.getInstanceImpl().showEditorHint(hint, editor, p, HintManager.HIDE_BY_ANY_KEY |
                                                                        HintManager.HIDE_BY_TEXT_CHANGE |
                                                                        HintManager.HIDE_BY_OTHER_HINT |
                                                                        HintManager.HIDE_BY_SCROLLING, 0, false, hintHint);
    }
    return hint;
  }

  public LightweightHint createHint(@NotNull Editor editor,
                                    @NotNull Point p,
                                    boolean alignToRight,
                                    @SuppressWarnings("unused") @NotNull TooltipGroup group,
                                    @NotNull HintHint hintHint,
                                    @SuppressWarnings("unused") boolean highlightActions,
                                    @SuppressWarnings("unused") boolean limitWidthToScreen,
                                    @SuppressWarnings("unused") @Nullable TooltipReloader tooltipReloader) {
    if (!editor.getComponent().isShowing()) return null;

    boolean expanded = myCurrentWidth > 0;
    TooltipContent content = getContent(editor, expanded);
    if (content == null) return null;

    hintHint.setContentActive(content.getActive());
    if (!ExperimentalUI.isNewUI()) {
      hintHint.setComponentBorder(JBUI.Borders.empty());
      hintHint.setBorderInsets(JBUI.emptyInsets());
    }

    return LineTooltipHintFactory.getInstance().createHint(this, content, expanded, editor, p, alignToRight, hintHint, this::canAutoHideOn);
  }

  @ApiStatus.Internal
  public @Nullable TooltipContent getContent(@NotNull Editor editor, boolean expanded) {
    if (myText == null) return null;

    String tooltipPreText = myText.replaceAll(String.valueOf(UIUtil.MNEMONIC), "");
    String dressedText = dressDescription(editor, tooltipPreText, expanded);
    String textToDisplay = colorizeSeparators(dressedText);

    return createContent(textToDisplay, expanded && !dressedText.equals(tooltipPreText), isContentAction(dressedText));
  }

  @ApiStatus.Internal
  protected @NotNull TooltipContent createContent(@NotNull @Tooltip String html, boolean expanded, boolean active) {
    return new TooltipContent(html, expanded, active);
  }

  // Java text components don't support specifying color for 'hr' tag, so we need to replace it with something else,
  // if we need a separator with custom color
  @Contract(pure = true)
  private static @NotNull String colorizeSeparators(@NotNull String html) {
    String body = UIUtil.getHtmlBody(html);
    List<String> parts = StringUtil.split(body, UIUtil.BORDER_LINE, true, false);
    if (parts.size() <= 1) return html;
    StringBuilder b = new StringBuilder();
    for (String part : parts) {
      boolean addBorder = !b.isEmpty();
      b.append("<div");
      if (addBorder) {
        b.append(" style='margin-top:6; padding-top:6; border-top: thin solid #");
        b.append(ColorUtil.toHex(UIUtil.getTooltipSeparatorColor()));
        b.append("'");
      }
      b.append("'>").append(part).append("</div>");
    }
    return XmlStringUtil.wrapInHtml(b.toString());
  }

  protected boolean isContentAction(@NotNull String dressedText) {
    return isActiveHtml(dressedText);
  }

  protected boolean canAutoHideOn(@NotNull TooltipEvent event) {
    return true;
  }

  public @NotNull LineTooltipRenderer createRenderer(@Tooltip @Nullable String text, int width) {
    return new LineTooltipRenderer(text, width, getEqualityObjects());
  }

  protected @NotNull @Tooltip String dressDescription(@NotNull Editor editor, @NotNull @Tooltip String tooltipText, boolean expanded) {
    return tooltipText;
  }

  protected static boolean isActiveHtml(@NotNull String html) {
    return html.contains("</a>");
  }

  public void addBelow(@NotNull String text) {
    @NonNls String newBody;
    if (myText == null) {
      newBody = UIUtil.getHtmlBody(text);
    }
    else {
      String html1 = UIUtil.getHtmlBody(myText);
      String html2 = UIUtil.getHtmlBody(text);
      newBody = html1 + UIUtil.BORDER_LINE + html2;
    }
    myText = XmlStringUtil.wrapInHtml(newBody);
  }

  public @Nullable @Tooltip String getText() {
    return myText;
  }
}
