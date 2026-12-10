// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ui.jcef;

import com.intellij.openapi.Disposable;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.scale.TestScaleHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.disposableFixture;

/**
 * Tests "ide.browser.jcef.jsQueryPoolSize" reg key.
 *
 * @author tav
 */
@TestApplication
public class JBCefJSQueryPoolSizeKeyTest {
  private final TestFixture<Disposable> myDisposable = disposableFixture();

  @BeforeEach
  public void before() {
    TestScaleHelper.assumeStandalone();
    TestScaleHelper.assumeHeadful();
    TestScaleHelper.setSystemProperty("ide.browser.jcef.jsQueryPoolSize", "1");
  }

  @AfterEach
  public void after() {
    TestScaleHelper.restoreProperties();
  }

  @Test
  public void test1() {
    JBCefJSQueryPoolSizePropTest.test(b -> null, myDisposable.get());
  }
}
