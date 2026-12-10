// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.jcef;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.scale.TestScaleHelper;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.handler.CefLoadHandler;
import org.cef.network.CefRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.JFrame;
import java.util.concurrent.CountDownLatch;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.disposableFixture;
import static com.intellij.ui.jcef.JBCefTestHelper.await;
import static com.intellij.ui.jcef.JBCefTestHelper.invokeAndWaitForLoad;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests IDEA-259472
 * When two load requests are performed in a row, the second requests aborts the first one.
 * In that case the error page should not abort the second request.
 *
 * @author tav
 */
@TestApplication
public class IDEA259472Test {
  private final TestFixture<Disposable> disposable = disposableFixture();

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
  public void test() {
    CountDownLatch latch1 = new CountDownLatch(1);
    CountDownLatch latch2 = new CountDownLatch(1);

    JBCefBrowser jbCefBrowser = new JBCefBrowser("https://maps.google.com"); // we need some heavy website, taking time to load
    jbCefBrowser.setErrorPage(JBCefBrowserBase.ErrorPage.DEFAULT);

    jbCefBrowser.getJBCefClient().addLoadHandler(new CefLoadHandler() {
      @Override
      public void onLoadingStateChange(CefBrowser browser, boolean isLoading, boolean canGoBack, boolean canGoForward) {
        System.out.println("JBCefLoadHtmlTest.onLoadingStateChange: " + isLoading);
        if (!isLoading && latch1.getCount() < 1) {
          latch2.countDown();
        }
      }

      @Override
      public void onLoadStart(CefBrowser browser, CefFrame frame, CefRequest.TransitionType transitionType) {
        System.out.println("JBCefLoadHtmlTest.onLoadStart: " + frame.getURL());
        if (frame.getURL().contains("google")) {
          jbCefBrowser.loadURL("https://www.jetbrains.com"); // we need some heavy website, taking time to load
        }
      }

      @Override
      public void onLoadEnd(CefBrowser browser, CefFrame frame, int httpStatusCode) {
        System.out.println("JBCefLoadHtmlTest.onLoadEnd: " + frame.getURL());
        if (frame.getURL().contains("jetbrains")) {
          latch1.countDown();
        }
      }

      @Override
      public void onLoadError(CefBrowser browser, CefFrame frame, ErrorCode errorCode, String errorText, String failedUrl) {
        System.out.println("JBCefLoadHtmlTest.onLoadError: " + failedUrl);
      }
    }, jbCefBrowser.getCefBrowser());

    invokeAndWaitForLoad(jbCefBrowser, () -> {
      JFrame frame = new JFrame(JBCefLoadHtmlTest.class.getName());
      Disposer.register(disposable.get(), () -> frame.removeNotify());
      frame.setSize(640, 480);
      frame.setLocationRelativeTo(null);
      frame.add(jbCefBrowser.getComponent());
      frame.setVisible(true);
    });

    await(latch1, "waiting onLoadEnd");

    await(latch2, "waiting onLoadingStateChange");

    assertThat(jbCefBrowser.getCefBrowser().getURL()).contains("jetbrains");
  }
}
