// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ui.scale;

import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.junit5.fixture.TestFixtures;
import com.intellij.ui.paint.PaintUtil.RoundingMode;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.JBValue;
import com.intellij.util.ui.JBValue.JBValueGroup;
import kotlin.Unit;
import org.junit.jupiter.api.Test;

import javax.swing.UIManager;

import static com.intellij.ui.UiTestUtilKt.restoreScaleFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests {@link JBValue}.
 *
 * @author tav
 */
@TestFixtures
public class JBValueTest {
  private static final TestFixture<Unit> manageState = restoreScaleFixture();

  @Test
  public void testSeparateValue() {
    JBUIScale.setUserScaleFactor((float)1);

    JBValue value1 = JBUI.value(2);
    JBValue value2 = JBUI.value(2.6f);
    JBValue value3 = JBUI.value(2.9f);

    JBUIScale.setUserScaleFactor((float)2);

    assertEquals(JBUIScale.scale(2), value1.get());
    assertEquals(Math.round(JBUIScale.scale(2.6f)), value2.get());
    assertEquals(JBUIScale.scale(2.6f), value2.getFloat());
    assertEquals((int)Math.ceil(JBUIScale.scale(2.6f)), value2.get(RoundingMode.CEIL));
    assertEquals((int)Math.floor(JBUIScale.scale(2.6f)), value3.get(RoundingMode.FLOOR));
  }

  @Test
  public void testGroup() {
    JBUIScale.setUserScaleFactor((float)1);

    JBValueGroup group = new JBValueGroup();
    JBValue value1 = group.value(1);
    JBValue value2 = group.value(2);
    JBValue value3 = group.value(3.6f);

    JBUIScale.setUserScaleFactor((float)2);

    assertEquals(JBUIScale.scale(1), value1.get());
    assertEquals(JBUIScale.scale(2), value2.get());
    assertEquals(Math.round(JBUIScale.scale(3.6f)), value3.get());
    assertEquals(JBUIScale.scale(3.6f), value3.getFloat());

    group.dispose();

    int scale = JBUIScale.scale(1);
    JBUIScale.setUserScaleFactor((float)1);

    assertEquals(scale, value1.get());
    assertEquals(scale * 2, value2.get());
    assertEquals(Math.round(scale * 3.6f), value3.get());
    assertEquals(scale * 3.6f, value3.getFloat());
  }

  @Test
  public void testUIInteger() {
    JBUIScale.setUserScaleFactor((float)1);
    String key = "JBValue.int";
    String absentKey = "JBValue.absent";
    UIManager.put(key, 2);

    JBValue value1 = JBUI.uiIntValue(key, 1);
    JBValue value2 = JBUI.uiIntValue(absentKey, 1);

    JBUIScale.setUserScaleFactor((float)2);

    assertEquals(JBUIScale.scale(2), value1.get());
    assertEquals(JBUIScale.scale(1), value2.get());

    UIManager.put(key, 3);

    assertEquals(JBUIScale.scale(3), value1.get());

    UIManager.put(key, null);
  }
}
