// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.jcef;

import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.ui.scale.TestScaleHelper;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Tests IDEA-283718
 * 1) JCEFHtmlPanel should not additionally chain the new browser instance for disposal.
 * 2) JCEFHtmlPanel should be auto-disposed after its client.
 *
 * @author tav
 */
@TestApplication
public class IDEA283718Test {
  @BeforeEach
  public void before() {
    TestScaleHelper.assumeStandalone();
    TestScaleHelper.setSystemProperty("java.awt.headless", "false");
  }

  @AfterEach
  public void after() {
    TestScaleHelper.restoreProperties();
  }

  @Test
  public void test() {
    //
    // Try external JBCefClient.
    //
    doTest(JBCefApp.getInstance().createClient());

    //
    // Try default JBCefClient.
    //
    doTest(null);
  }

  private static void doTest(@Nullable JBCefClient client) {
    JBCefBrowserBase browser = null;
    try {
      browser = new JCEFHtmlPanel(client, "about:blank");
    }
    catch (RuntimeException ex) {
      fail("Exception occurred: " + ex.getMessage());
    }
    if (client == null) client = browser.getJBCefClient();
    assertFalse(browser.isDisposed());
    Disposer.dispose(client);
    assertTrue(browser.isDisposed());
  }
}
