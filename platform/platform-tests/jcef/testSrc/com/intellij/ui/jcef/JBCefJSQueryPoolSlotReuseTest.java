// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.jcef;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.scale.TestScaleHelper;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.disposableFixture;
import static com.intellij.ui.jcef.JBCefTestHelper.invokeAndWaitForLatch;
import static com.intellij.ui.jcef.JBCefTestHelper.showAndWaitForLoad;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * IDEA-286693 a pool slot is not freed after JBCefJSQuery gets disposed
 *
 * @author tav
 */
@TestApplication
public class JBCefJSQueryPoolSlotReuseTest {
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
    var client = JBCefApp.getInstance().createClient();
    client.setProperty(JBCefClient.Properties.JS_QUERY_POOL_SIZE, 1);

    var browser = new JBCefBrowserBuilder().setUrl("about:blank").setClient(client).build();
    showAndWaitForLoad(browser, JBCefJSQueryPoolSlotReuseTest.class.getSimpleName(), myDisposable.get());

    /*
     * Create and use a JS query.
     */
    var jsQuery1 = JBCefJSQuery.create((JBCefBrowserBase)browser);
    var funcName = jsQuery1.getFuncName();
    doTest(browser, jsQuery1);
    Disposer.dispose(jsQuery1); // should return the query function to the free slot

    /*
     * Make sure the query is invalid.
     */
    boolean isIllegal = false;
    try {
      jsQuery1.inject("");
    } catch (IllegalStateException ex) {
      isIllegal = true;
    }
    assertTrue(isIllegal);

    /*
     * Create and use a JS query again and make sure it reuses the same function under the hood.
     */
    var jsQuery2 = JBCefJSQuery.create((JBCefBrowserBase)browser);
    assertEquals(funcName, jsQuery2.getFuncName());
    doTest(browser, jsQuery2);

    Disposer.dispose(client);
  }

  void doTest(@NotNull JBCefBrowserBase browser, @NotNull JBCefJSQuery jsQuery) {
    var latch = new CountDownLatch(1);
    var expectedResult = "query hash is " + jsQuery.hashCode();

    jsQuery.addHandler(result -> {
      System.out.println("JBCefJSQuery result: " + result);
      assertEquals(expectedResult, result);
      latch.countDown();
      return null;
    });

    invokeAndWaitForLatch(latch, "executeJavaScript -> wait js callback", () -> {
      String code = jsQuery.inject("'" + expectedResult + "'");
      System.out.println("Executing JBCefJSQuery: " + code);
      browser.getCefBrowser().executeJavaScript(code, browser.getCefBrowser().getURL(), 0);
    });
  }
}
