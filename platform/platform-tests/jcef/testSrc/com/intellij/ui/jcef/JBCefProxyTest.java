// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.jcef;

import com.intellij.credentialStore.Credentials;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.scale.TestScaleHelper;
import com.intellij.util.net.ProxyConfiguration;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.handler.CefLoadHandlerAdapter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.JFrame;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.disposableFixture;
import static com.intellij.ui.jcef.JBCefTestHelper.await;
import static com.intellij.ui.jcef.JBCefTestHelper.invokeAndWaitForLoad;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@TestApplication
public class JBCefProxyTest {
  private static final String TEST_HOST = "captive.apple.com";

  private final TestFixture<Disposable> myDisposable = disposableFixture();

  @BeforeEach
  public void before() {
    TestScaleHelper.assumeStandalone();
    TestScaleHelper.assumeHeadful();

    var proxySettings = System.getProperty("idea.test.proxy.settings");
    assumeTrue(proxySettings != null, "'idea.test.proxy.settings' not set");

    var matcher = Pattern.compile("(\\w+):([^@]+)@([^:]+):(\\d+)").matcher(proxySettings);  // 'user:pass@host:port'
    assertTrue(matcher.matches() && matcher.groupCount() == 4, "cannot parse proxy settings: '" + proxySettings + "'");

    var proxyPort = Integer.parseInt(matcher.group(4));

    JBCefProxySettings.setTestInstance(
      ProxyConfiguration.proxy(ProxyConfiguration.ProxyProtocol.HTTP, matcher.group(3), proxyPort, ""),
      new Credentials(matcher.group(1), matcher.group(2))
    );
  }

  @AfterEach
  public void after() {
    TestScaleHelper.restoreSystemProperties();
  }

  @Test
  public void test() throws IOException {
    var latch = new CountDownLatch(1);
    var statusCode = new AtomicInteger(-1);

    var browser = new JBCefBrowser("https://" + TEST_HOST);
    browser.setErrorPage(JBCefBrowserBase.ErrorPage.DEFAULT);
    browser.getJBCefClient().addLoadHandler(new CefLoadHandlerAdapter() {
      @Override
      public void onLoadEnd(CefBrowser browser, CefFrame frame, int httpStatusCode) {
        System.out.println("JBCefProxyTest.onLoadEnd: " + browser.getURL() + ", status: " + httpStatusCode);
        if (frame.getURL().contains(TEST_HOST)) {
          statusCode.set(httpStatusCode);
          latch.countDown();
        }
      }

      @Override
      public void onLoadError(CefBrowser browser, CefFrame frame, ErrorCode errorCode, String errorText, String failedUrl) {
        System.out.println("JBCefProxyTest.onLoadError: " + failedUrl + ", error: " + errorText);
      }
    }, browser.getCefBrowser());

    invokeAndWaitForLoad(browser, () -> {
      var frame = new JFrame(JBCefLoadHtmlTest.class.getName());
      Disposer.register(myDisposable.get(), () -> frame.removeNotify());
      frame.setSize(640, 480);
      frame.setLocationRelativeTo(null);
      frame.add(browser.getComponent());
      frame.setVisible(true);
    });

    await(latch, "waiting onLoadEnd");

    assertEquals(200, statusCode.get());
  }
}
