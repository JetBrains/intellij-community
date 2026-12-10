// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.jcef;

import com.intellij.testFramework.junit5.SystemPropertyClassLevel;
import com.intellij.testFramework.junit5.TestApplication;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.ui.scale.TestScaleHelper.assumeStandalone;
import static com.intellij.ui.scale.TestScaleHelper.restoreProperties;
import static com.intellij.ui.scale.TestScaleHelper.setRegistryProperty;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Tests ide.browser.jcef.headless.enabled and ide.browser.jcef.testMode.enabled registry keys
 * in headless mode.
 *
 * @author tav
 */
@SystemPropertyClassLevel(propertyKey = "java.awt.headless", propertyValue = "true")
@TestApplication
public class JBCefTestModeTest {
  @BeforeEach
  public void before() {
    assumeStandalone();
  }

  @AfterEach
  public void after() {
    restoreProperties();
  }

  @Test
  public void test() {
    setRegistryProperty("ide.browser.jcef.headless.enabled", "false");
    setRegistryProperty("ide.browser.jcef.testMode.enabled", "false");

    assertFalse(JBCefApp.isSupported());

    try {
      JBCefApp.getInstance();
      fail();
    }
    catch (IllegalStateException ignore) {
    }

    setRegistryProperty("ide.browser.jcef.headless.enabled", "true");
    setRegistryProperty("ide.browser.jcef.testMode.enabled", "true");

    assertTrue(JBCefApp.isSupported());
    assertNotNull(JBCefApp.getInstance());
  }
}
