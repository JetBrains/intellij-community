package com.intellij.ui;

import com.intellij.openapi.wm.impl.status.TextPanel;
import org.junit.jupiter.api.Test;

import java.awt.Dimension;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class TextPanelTest {

  @Test
  public void testSetPreferredSizeSetExplicitSizeGetExplicitSize() {
    final Dimension preferredDimension = new Dimension(2345,678);
    final Dimension explicitDimension = new Dimension(4343,5554);

    TextPanel tp = new TextPanel() {};
    tp.setPreferredSize(preferredDimension);
    tp.setExplicitSize(explicitDimension);

    assertEquals(explicitDimension,
                        tp.getPreferredSize(), "Explicit dimension is more preferable");
  }
}
