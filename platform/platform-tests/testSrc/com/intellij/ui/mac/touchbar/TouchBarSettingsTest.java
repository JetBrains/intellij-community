// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ui.mac.touchbar;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.process.ProcessOutput;
import com.intellij.execution.util.ExecUtil;
import com.intellij.openapi.util.io.IoTestUtil;
import com.intellij.ui.mac.foundation.NSDefaults;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

public class TouchBarSettingsTest {
  @Test
  public void testGetProcessOutput() {
    assumeTrue(NST.isSupportedOS(), "NST-unsupported OS");

    final GeneralCommandLine cmdLine = new GeneralCommandLine("pgrep", "ser");
    try {
      final ProcessOutput out = ExecUtil.execAndGetOutput(cmdLine);
      assertNotNull(out, "ProcessOutput mustn't be null");
      assertNotNull(out.getStdout(), "ProcessOutput.getStdout() mustn't be null");
    } catch (ExecutionException e) {
      fail("pgrep failed with exception: " + e.getMessage());
    }

    // TODO:
    // 1. ensure that isTouchbarServerRunning() == true on some known models
    // for example MacBookPro14,3 (it's the model indentifier, don't mix with screen size)
    // 2. test that can restart server (i.e. pkill with sudo)
    // 3. check that 'isTouchbarServerRunning() == isSettingsDomainExists()'
  }

  @Test
  public void testSettingsRead() {
    IoTestUtil.assumeMacOS();

    final String sysVer = NSDefaults.readStringVal("loginwindow", "SystemVersionStampAsString");
    assertNotNull(sysVer);
    assertFalse(sysVer.isEmpty());
  }

  @Test
  public void testTouchBarSettingsWrite() {
    assumeTrue(NST.isSupportedOS(), "NST-unsupported OS");
    assertNull(NSDefaults.testTouchBarSettingsWrite());
  }
}
