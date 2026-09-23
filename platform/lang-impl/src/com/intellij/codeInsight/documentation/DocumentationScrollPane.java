// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.documentation;

import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBViewport;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.accessibility.ScreenReader;
import org.jetbrains.annotations.ApiStatus.Internal;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Insets;
import java.awt.event.ActionListener;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

import static com.intellij.codeInsight.documentation.DocumentationHtmlUtil.getDocPopupMaxHeight;
import static com.intellij.codeInsight.documentation.DocumentationHtmlUtil.getDocPopupMaxWidth;
import static com.intellij.lang.documentation.ide.ui.UiKt.FORCED_WIDTH;
import static com.intellij.ui.scale.JBUIScale.scale;

@Internal
public final class DocumentationScrollPane extends JBScrollPane {

  public DocumentationScrollPane() {
    super(VERTICAL_SCROLLBAR_AS_NEEDED, HORIZONTAL_SCROLLBAR_AS_NEEDED);
    setBorder(JBUI.Borders.empty());
    setViewportBorder(null);
  }

  @Override
  public Dimension getPreferredSize() {
    Integer forcedWidth = UIUtil.getClientProperty(this, FORCED_WIDTH);
    int minWidth = forcedWidth == null ? getContentLayout().popupMinWidth() : forcedWidth;
    int maxWidth = forcedWidth == null ? scale(getDocPopupMaxWidth()) : forcedWidth;
    return getPreferredSize(minWidth, maxWidth, scale(getDocPopupMaxHeight()));
  }

  public void setViewportView(@NotNull DocumentationEditorPane editorPane,
                              @NotNull JLabel locationLabel) {
    JPanel panel = new JPanel(new BorderLayout()) {
      @Override
      public Dimension getPreferredSize() {
        JBViewport parent = (JBViewport)getParent();
        Dimension minimumSize = editorPane.getMinimumSize();
        Insets insets = getInsets();
        int insetWidth = insets.left + insets.right;
        int width = Math.max(Math.max(minimumSize.width, parent.getWidth() - insetWidth), scale(200));
        Dimension editorPaneSize = editorPane.getPackedSize(width, width);
        Dimension locationLabelSize = locationLabel.isVisible() ? locationLabel.getPreferredSize() : new Dimension();
        return new Dimension(width + insetWidth, editorPaneSize.height + locationLabelSize.height + insets.top + insets.bottom);
      }
    };
    panel.add(editorPane, BorderLayout.CENTER);
    panel.add(locationLabel, BorderLayout.SOUTH);
    setViewportView(panel);
  }

  private @NotNull DocumentationContentLayout getContentLayout() {
    Component view = getViewport().getView();
    if (view instanceof DocumentationEditorPane editorPane) {
      return editorPane.getContentLayout();
    }
    if (view instanceof JPanel panel &&
        panel.getComponentCount() > 0 &&
        panel.getComponent(0) instanceof DocumentationEditorPane editorPane) {
      return editorPane.getContentLayout();
    }
    return DocumentationContentLayout.DEFAULT;
  }

  private @NotNull Dimension getPreferredSize(int minWidth, int maxWidth, int maxHeight) {
    Component view = getViewport().getView();
    Dimension paneSize;

    JScrollBar hBar = getHorizontalScrollBar();
    JScrollBar vBar = getVerticalScrollBar();
    int insetWidth = 0;
    if (view instanceof DocumentationEditorPane editorPane) {
      paneSize = editorPane.getPackedSize(minWidth, maxWidth);
    }
    else if (view instanceof JPanel panel) {
      Component[] components = panel.getComponents();
      Insets viewInsets = panel.getInsets();
      insetWidth = viewInsets.left + viewInsets.right;
      DocumentationEditorPane editorPane = (DocumentationEditorPane)components[0];
      Dimension editorPaneSize = editorPane.getPackedSize(minWidth, maxWidth);
      int locationLabelSizeHeight = components.length > 1 && panel.getComponents()[1].isVisible()
                                    ? panel.getComponents()[1].getPreferredSize().height
                                    : editorPane.getContentLayout().bottomPadding();
      paneSize = new Dimension(editorPaneSize.width + vBar.getPreferredSize().width + insetWidth,
                               editorPaneSize.height + locationLabelSizeHeight + viewInsets.top + viewInsets.bottom);
    }
    else {
      throw new IllegalStateException(view.getClass().getName());
    }
    boolean hasHBar = paneSize.width - vBar.getPreferredSize().width - insetWidth > maxWidth && hBar.isOpaque();
    int hBarHeight = hasHBar ? hBar.getPreferredSize().height : 0;

    boolean hasVBar = paneSize.height + hBarHeight > maxHeight && vBar.isOpaque();
    int vBarWidth = hasVBar ? vBar.getPreferredSize().width : 0;

    Insets insets = getInsets();
    int preferredWidth = paneSize.width + vBarWidth + insets.left + insets.right;
    int preferredHeight = paneSize.height + hBarHeight + insets.top + insets.bottom;
    return new Dimension(
      Math.min(preferredWidth, maxWidth),
      Math.min(preferredHeight, maxHeight)
    );
  }

  public static @NotNull Map<KeyStroke, ActionListener> keyboardActions(@NotNull JScrollPane target) {
    return keyboardActions(() -> target);
  }

  public static @NotNull Map<KeyStroke, ActionListener> keyboardActions(@NotNull Supplier<? extends @Nullable JScrollPane> target) {
    if (ScreenReader.isActive()) {
      // With screen readers, we want the default keyboard behavior inside
      // the document text editor, i.e. the caret moves with cursor keys, etc.
      return Collections.emptyMap();
    }
    Map<KeyStroke, ActionListener> result = new HashMap<>(10);
    result.put(KeyStroke.getKeyStroke(KeyEvent.VK_UP, 0), scroll(target, true, bar -> bar.getValue() - bar.getUnitIncrement(-1)));
    result.put(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0), scroll(target, true, bar -> bar.getValue() + bar.getUnitIncrement(+1)));
    result.put(KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, 0), scroll(target, false, bar -> bar.getValue() - bar.getUnitIncrement(-1)));
    result.put(KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, 0), scroll(target, false, bar -> bar.getValue() + bar.getUnitIncrement(+1)));
    result.put(KeyStroke.getKeyStroke(KeyEvent.VK_PAGE_UP, 0), scroll(target, true, bar -> bar.getValue() - bar.getBlockIncrement(-1)));
    result.put(KeyStroke.getKeyStroke(KeyEvent.VK_PAGE_DOWN, 0), scroll(target, true, bar -> bar.getValue() + bar.getBlockIncrement(+1)));
    result.put(KeyStroke.getKeyStroke(KeyEvent.VK_HOME, 0), scroll(target, false, JScrollBar::getMinimum));
    result.put(KeyStroke.getKeyStroke(KeyEvent.VK_END, 0), scroll(target, false, JScrollBar::getMaximum));
    result.put(KeyStroke.getKeyStroke(KeyEvent.VK_HOME, InputEvent.CTRL_DOWN_MASK), scroll(target, true, JScrollBar::getMinimum));
    result.put(KeyStroke.getKeyStroke(KeyEvent.VK_END, InputEvent.CTRL_DOWN_MASK), scroll(target, true, JScrollBar::getMaximum));
    return result;
  }

  private static @NotNull ActionListener scroll(@NotNull Supplier<? extends @Nullable JScrollPane> target,
                                                boolean vertical,
                                                @NotNull ToIntFunction<JScrollBar> value) {
    return _ -> {
      JScrollPane scrollPane = target.get();
      if (scrollPane == null) return;
      JScrollBar scrollBar = vertical ? scrollPane.getVerticalScrollBar() : scrollPane.getHorizontalScrollBar();
      scrollBar.setValue(Math.clamp(value.applyAsInt(scrollBar), 0, scrollBar.getMaximum()));
    };
  }
}
