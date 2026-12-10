// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ui.jcef;

import com.intellij.testFramework.junit5.SystemPropertyClassLevel;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.ui.scale.TestScaleHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.ui.jcef.JBCefTestHelper.invokeAndWaitForLoad;

/**
 * Tests headless mode for an OSR browser.
 *
 * @author tav
 */
@SystemPropertyClassLevel(propertyKey = "java.awt.headless", propertyValue = "true")
@TestApplication
public class JBCefHeadlessOsrTest {
  @BeforeEach
  public void before() {
    TestScaleHelper.assumeStandalone();
    TestScaleHelper.setRegistryProperty("ide.browser.jcef.headless.enabled", "true");
    TestScaleHelper.setRegistryProperty("ide.browser.jcef.osr.enabled", "true");
  }

  @AfterEach
  public void after() {
    TestScaleHelper.restoreProperties();
  }

  @Test
  public void test() {
    JBCefBrowser browser = JBCefBrowser.createBuilder()
      .setOffScreenRendering(true)
      .setOSRHandlerFactory(new JBCefOSRHandlerFactory() {
      })
      .setUrl("chrome:version")
      .build();

    invokeAndWaitForLoad(browser, () -> browser.getCefBrowser().createImmediately());
  }
}
