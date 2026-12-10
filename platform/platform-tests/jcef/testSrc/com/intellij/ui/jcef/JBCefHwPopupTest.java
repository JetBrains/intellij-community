// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.jcef;

import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.ui.awt.RelativePoint;
import com.intellij.ui.scale.TestScaleHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.JFrame;
import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.Point;
import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.intellij.ui.jcef.JBCefTestHelper.invokeAndWaitForCondition;
import static com.intellij.ui.jcef.JBCefTestHelper.invokeAndWaitForLoad;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests IDEA-244182 JCEF heavyweight popup closes too early or always stays on top [Linux]
 *
 * @author tav
 */
@TestApplication
public class JBCefHwPopupTest {
  @BeforeEach
  public void before() {
    TestScaleHelper.assumeStandalone();
    TestScaleHelper.assumeHeadful();
  }

  @AfterEach
  public void after() {
    TestScaleHelper.restoreSystemProperties();
  }

  @Test
  public void test() throws InterruptedException, InvocationTargetException {
    JFrame frame = new JFrame(JBCefLoadHtmlTest.class.getName());
    frame.setSize(640, 480);
    frame.setLocationRelativeTo(null);
    invokeAndWaitForCondition(() -> frame.setVisible(true), () -> frame.isShowing(), "wait isShowing");

    var browser = new JBCefBrowser();
    browser.loadHTML("<html><body><h1>Hello World</h1></body></html>");
    var comp = browser.getComponent();
    comp.setPreferredSize(new Dimension(200, 100));

    var popup = JBPopupFactory.getInstance()
      .createComponentPopupBuilder(comp, comp)
      .setShowBorder(false)
      .setShowShadow(false)
      .setRequestFocus(true)
      .setCancelOnWindowDeactivation(true)
      .createPopup();

    invokeAndWaitForLoad(browser, () -> popup.show(new RelativePoint(frame, new Point(64, 48))));

    //
    // Check the popup has not closed immediately
    //
    var popupIsShowing = new AtomicBoolean(false);
    EventQueue.invokeAndWait(() -> {
      popupIsShowing.set(popup.getContent().isShowing());
    });

    assertTrue(popupIsShowing.get());
    EventQueue.invokeAndWait(popup::cancel);
    Disposer.dispose(browser);
    frame.removeNotify();
  }
}
