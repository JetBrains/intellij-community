// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.documentation;

import com.intellij.lang.documentation.DocumentationImageResolver;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.colors.ColorKey;
import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.colors.EditorColorsUtil;
import com.intellij.openapi.options.FontSize;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBHtmlPane;
import com.intellij.ui.components.JBHtmlPaneConfiguration;
import com.intellij.ui.components.impl.JBHtmlPaneImageResolver;
import com.intellij.ui.scale.JBUIScale;
import com.intellij.ui.svg.AdaptiveImageView;
import com.intellij.util.ui.ExtendableHTMLViewFactory;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.accessibility.ScreenReader;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.ApiStatus.Internal;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import javax.swing.KeyStroke;
import javax.swing.text.AbstractDocument;
import javax.swing.text.BadLocationException;
import javax.swing.text.Document;
import javax.swing.text.Highlighter;
import javax.swing.text.StyledDocument;
import javax.swing.text.View;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLDocument;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Insets;
import java.awt.event.ActionListener;
import java.util.Map;
import java.util.function.Function;

import static com.intellij.codeInsight.documentation.DocumentationHtmlUtil.getDocPopupPreferredMaxWidth;
import static com.intellij.codeInsight.documentation.DocumentationHtmlUtil.getDocPopupPreferredMinWidth;
import static com.intellij.codeInsight.documentation.DocumentationHtmlUtil.getDocumentationIconResolver;
import static com.intellij.codeInsight.documentation.DocumentationHtmlUtil.getDocumentationPaneAdditionalCssRules;
import static com.intellij.lang.documentation.QuickDocHighlightingHelper.getDefaultDocStyleOptions;

@Internal
public abstract class DocumentationEditorPane extends JBHtmlPane implements Disposable {
  private static final Color BACKGROUND_COLOR = JBColor.lazy(() -> {
    ColorKey colorKey = EditorColors.DOCUMENTATION_COLOR;
    EditorColorsScheme scheme = EditorColorsUtil.getColorSchemeForBackground(null);
    Color color;
    color = scheme.getColor(colorKey);
    if (color != null) {
      return color;
    }
    color = colorKey.getDefaultColor();
    if (color != null) {
      return color;
    }
    return scheme.getDefaultBackground();
  });

  @Internal
  public static @NotNull Color getDefaultBackground() {
    return BACKGROUND_COLOR;
  }

  private Dimension myCachedPreferredSize = null;

  protected DocumentationEditorPane(
    @NotNull Map<KeyStroke, ActionListener> keyboardActions,
    @NotNull DocumentationImageResolver imageResolver,
    @NotNull Function<? super @NotNull String, ? extends @Nullable Icon> iconResolver
  ) {
    super(
      getDefaultDocStyleOptions(() -> EditorColorsManager.getInstance().getGlobalScheme(), false),
      JBHtmlPaneConfiguration.builder()
        .keyboardActions(keyboardActions)
        .imageResolverFactory(component -> new JBHtmlPaneImageResolver(component, it -> imageResolver.resolveImage(it)))
        .iconResolver(getDocumentationIconResolver(iconResolver))
        .customStyleSheetProvider(pane -> {
          return getDocumentationPaneAdditionalCssRules(num -> {
            if (pane instanceof DocumentationHintEditorPane hintEditorPane && hintEditorPane.isCustomSettingsEnabled()) {
              return 0;
            }
            return (int)(pane.getContentsScaleFactor() * num);
          }, ((DocumentationEditorPane)pane).isInPopup());
        })
        .extensions(
          CachingAdaptiveImageManagerService.isEnabled()
          ? ExtendableHTMLViewFactory.Extensions.FIT_TO_WIDTH_ADAPTIVE_IMAGE_EXTENSION
          : ExtendableHTMLViewFactory.Extensions.FIT_TO_WIDTH_IMAGES,
          DefinitionFadeExtension.INSTANCE
        )
        .build()
    );
    setBackground(BACKGROUND_COLOR);
  }

  protected boolean isInPopup() {
    return false;
  }

  @Override
  public void setText(@Nls String t) {
    myCachedPreferredSize = null;
    super.setText(t);
  }

  @Override
  public void setDocument(@NotNull Document doc) {
    if (CachingAdaptiveImageManagerService.isEnabled()) {
      doc.putProperty(AdaptiveImageView.ADAPTIVE_IMAGES_MANAGER_PROPERTY, CachingAdaptiveImageManagerService.getInstance());
    }
    super.setDocument(doc);
    myCachedPreferredSize = null;
  }

  @Override
  public void invalidate() {
    myCachedPreferredSize = null;
    super.invalidate();
  }

  @Internal
  public @NotNull Dimension getPackedSize(int minWidth, int maxWidth) {
    int width = getPackedWidth(minWidth, maxWidth);
    int height = getPreferredHeightByWidth(width);
    return new Dimension(width, height);
  }

  @Internal
  public int getPackedWidth(int minWidth, int maxWidth) {
    int width = Math.min(
      Math.max(Math.max(contentsPreferredWidth(), getMinimumSize().width), minWidth),
      maxWidth
    );
    int forcedMinWidth = getForcedMinWidth();
    if (width < forcedMinWidth) {
      width = forcedMinWidth;
    }
    return width;
  }

  private int getPreferredHeightByWidth(int width) {
    if (myCachedPreferredSize != null && myCachedPreferredSize.width == width) {
      return myCachedPreferredSize.height;
    }
    setSize(width, Short.MAX_VALUE);
    Dimension result = getPreferredSize();
    // Add extra height to prevent bottom clipping
    int extraHeight = getExtraHeight(result.height, contentsPreferredWidth(), width);
    myCachedPreferredSize = new Dimension(width, result.height + extraHeight);
    return myCachedPreferredSize.height;
  }

  /**
   * The preferred height of the pane at {@code width}, read from the root view of the text.
   * Unlike {@link #getPackedSize}, it does not resize the pane.
   */
  @Internal
  public int getPackedHeight(int width) {
    Document document = getDocument();
    AbstractDocument abstractDocument = document instanceof AbstractDocument ? (AbstractDocument)document : null;
    if (abstractDocument != null) abstractDocument.readLock();
    int height;
    try {
      Insets insets = getInsets();
      View rootView = getUI().getRootView(this);
      rootView.setSize(Math.max(width - insets.left - insets.right, 1), Short.MAX_VALUE - insets.top - insets.bottom);
      height = (int)Math.min((long)rootView.getPreferredSpan(View.Y_AXIS) + insets.top + insets.bottom, Integer.MAX_VALUE);
    }
    finally {
      if (abstractDocument != null) abstractDocument.readUnlock();
    }
    return height + getExtraHeight(height, contentsPreferredWidth(), width);
  }

  @Internal
  @ApiStatus.Experimental
  protected int getExtraHeight(int height, int contentPreferredWidth, int expectedWidth) {
    return 0;
  }

  int getPreferredWidth() {
    int definitionPreferredWidth = contentsPreferredWidth();
    return definitionPreferredWidth < 0 ? getPreferredSize().width
                                        : Math.max(definitionPreferredWidth, getMinimumSize().width);
  }

  private int contentsPreferredWidth() {
    int elementsPreferredWidth = new DocumentationPanePreferredWidthProvider(getUI().getRootView(this)).get();
    int preferredContentWidth = getPreferredContentWidth(getDocument().getLength());
    return myContentLayout.contentsPreferredWidth(elementsPreferredWidth, preferredContentWidth);
  }

  private @NotNull DocumentationContentLayout myContentLayout = DocumentationContentLayout.DEFAULT;

  @Internal
  public void setContentLayout(@NotNull DocumentationContentLayout contentLayout) {
    myContentLayout = contentLayout;
    myCachedPreferredSize = null;
  }

  @Internal
  public @NotNull DocumentationContentLayout getContentLayout() {
    return myContentLayout;
  }

  @Internal
  protected int getForcedMinWidth() {
    return 0;
  }

  private static int getPreferredContentWidth(int textLength) {
    // Heuristics to calculate popup width based on the amount of the content.
    // The proportions are set for 4 chars/1px in range between 200 and 1000 chars.
    // 200 chars and less is 300px, 1000 chars and more is 500px.
    // These values were calculated based on experiments with varied content and manual resizing to comfortable width.
    final int contentLengthPreferredSize;
    if (textLength < 200) {
      contentLengthPreferredSize = getDocPopupPreferredMinWidth();
    }
    else if (textLength > 200 && textLength < 1000) {
      contentLengthPreferredSize = getDocPopupPreferredMinWidth() +
                                   (textLength - 200) * (getDocPopupPreferredMaxWidth() - getDocPopupPreferredMinWidth()) / (1000 - 200);
    }
    else {
      contentLengthPreferredSize = getDocPopupPreferredMaxWidth();
    }
    return JBUIScale.scale(contentLengthPreferredSize);
  }

  private FontSize myFontSize;

  @Internal
  public void applyFontProps(@NotNull FontSize size) {
    Document document = getDocument();
    if (!(document instanceof StyledDocument)) {
      return;
    }

    myFontSize = size;

    // changing font will change the doc's CSS as myEditorPane has JEditorPane.HONOR_DISPLAY_PROPERTIES via UIUtil.getHTMLEditorKit
    setFont(UIUtil.getFontWithFallback(getFontName(), Font.PLAIN, JBUIScale.scale(size.getSize())));
  }

  @Internal
  public String getFontName() {
    String fontName = Registry.is("documentation.component.editor.font")
                      ? EditorColorsManager.getInstance().getGlobalScheme().getEditorFontName()
                      : getFont().getFontName();
    return fontName;
  }

  @Override
  public float getContentsScaleFactor() {
    return myFontSize != null ? ((float)myFontSize.getSize()) / FontSize.SMALL.getSize() : 1f;
  }

  @Internal
  public static final String HIGHLIGHTED_LINK_PROPERTY = "documentation.highlightedLink";

  private Object myHighlightedTag;
  private int myHighlightedLink = -1;

  private @Nullable HTMLDocument.Iterator getLink(int n) {
    if (n >= 0) {
      HTMLDocument document = (HTMLDocument)getDocument();
      int linkCount = 0;
      for (HTMLDocument.Iterator it = document.getIterator(HTML.Tag.A); it.isValid(); it.next()) {
        if (it.getAttributes().isDefined(HTML.Attribute.HREF) && linkCount++ == n) {
          return it;
        }
      }
    }
    return null;
  }

  void highlightLink(int n) {
    Highlighter highlighter = getHighlighter();
    HTMLDocument.Iterator link = getLink(n);
    if (link != null) {
      int startOffset = link.getStartOffset();
      int endOffset = link.getEndOffset();
      try {
        if (myHighlightedTag == null) {
          myHighlightedTag = highlighter.addHighlight(startOffset, endOffset, DocumentationLinkHighlightPainter.INSTANCE);
        }
        else {
          highlighter.changeHighlight(myHighlightedTag, startOffset, endOffset);
        }
        setCaretPosition(startOffset);
        if (!ScreenReader.isActive()) {
          // scrolling to target location explicitly, as we've disabled auto-scrolling to caret
          //noinspection deprecation
          scrollRectToVisible(modelToView(startOffset));
        }
      }
      catch (BadLocationException e) {
        Logger.getInstance(DocumentationEditorPane.class).warn("Error highlighting link", e);
      }
    }
    else if (myHighlightedTag != null) {
      highlighter.removeHighlight(myHighlightedTag);
      myHighlightedTag = null;
    }
    int oldLink = myHighlightedLink;
    myHighlightedLink = n;
    firePropertyChange(HIGHLIGHTED_LINK_PROPERTY, oldLink, n);
  }

  @Nullable
  String getLinkHref(int n) {
    HTMLDocument.Iterator link = getLink(n);
    return link != null
           ? (String)link.getAttributes().getAttribute(HTML.Attribute.HREF)
           : null;
  }

  int getLinkCount() {
    HTMLDocument document = (HTMLDocument)getDocument();
    int linkCount = 0;
    for (HTMLDocument.Iterator it = document.getIterator(HTML.Tag.A); it.isValid(); it.next()) {
      if (it.getAttributes().isDefined(HTML.Attribute.HREF)) linkCount++;
    }
    return linkCount;
  }
}
