// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.jcef;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.scale.TestScaleHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.JFrame;
import java.awt.BorderLayout;
import java.util.concurrent.atomic.AtomicInteger;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.disposableFixture;
import static com.intellij.ui.jcef.JBCefTestHelper.invokeAndWaitForLoad;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests IDEA-232594
 * A JS callback should not be called on page reload.
 *
 * @author tav
 */
@TestApplication
public class IDEA232594Test {
  static final AtomicInteger CALLBACL_COUNT = new AtomicInteger(0);

  private final TestFixture<Disposable> myDisposable = disposableFixture();

  @BeforeEach
  public void before() {
    TestScaleHelper.assumeStandalone();
    TestScaleHelper.assumeHeadful();
  }

  @AfterEach
  public void after() {
    TestScaleHelper.restoreProperties();
  }

  @Test
  public void test() {
    JBCefBrowser browser = new JBCefBrowser("chrome:version");

    JBCefJSQuery jsQuery = JBCefJSQuery.create((JBCefBrowserBase)browser);
    jsQuery.addHandler(result -> {
      CALLBACL_COUNT.incrementAndGet();
      String str = "JBCefJSQuery result: " + result;
      System.out.println(str);
      browser.loadHTML("<html><body>" + str + "</body></html>");
      return null;
    });

    invokeAndWaitForLoad(browser, () -> {
      JFrame frame = new JFrame(JBCefLoadHtmlTest.class.getName());
      Disposer.register(myDisposable.get(), () -> frame.removeNotify());
      frame.setSize(640, 480);
      frame.setLocationRelativeTo(null);
      frame.add(browser.getComponent(), BorderLayout.CENTER);
      frame.setVisible(true);
    });

    invokeAndWaitForLoad(browser,
      () -> browser.getCefBrowser().executeJavaScript(jsQuery.inject("'hello'"), "about:blank", 0));

    assertEquals(1, CALLBACL_COUNT.get(), "JS callback has been erroneously called on page reload");
  }
}
