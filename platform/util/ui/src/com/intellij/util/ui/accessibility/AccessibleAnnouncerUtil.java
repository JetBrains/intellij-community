// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.ui.accessibility;

import com.intellij.openapi.util.registry.Registry;
import com.intellij.util.ui.EdtInvocationManager;
import com.jetbrains.AccessibleAnnouncer;
import com.jetbrains.JBR;
import org.jetbrains.annotations.Nullable;

import javax.accessibility.Accessible;
import java.awt.KeyboardFocusManager;
import java.awt.Window;

public final class AccessibleAnnouncerUtil {
  private static final AccessibleAnnouncer announcer = JBR.getAccessibleAnnouncer();

  private AccessibleAnnouncerUtil() {}

  /**
   * This method makes an announcement with screen reader
   *
   * @param a         announce owner
   * @param str       message for announcing
   * @param interruptCurrentOutput  output interruption
   */
  public static void announce(final @Nullable Accessible a, final String str, final boolean interruptCurrentOutput) {
    KeyboardFocusManager focusManager = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    if (focusManager == null) return;

    Window activeWindow = focusManager.getActiveWindow();
    if (activeWindow == null) return;

    if (AtkWrapperAnnouncer.isAvailable()) {
      Accessible source = a != null ? a : activeWindow;
      // The wrapper reads the accessible context of the source, so the call runs on the EDT.
      EdtInvocationManager.invokeLaterIfNeeded(() -> {
        if (!AtkWrapperAnnouncer.announce(source, str, interruptCurrentOutput)) {
          announceWithJbr(a, str, interruptCurrentOutput);
        }
      });
      return;
    }

    announceWithJbr(a, str, interruptCurrentOutput);
  }

  private static void announceWithJbr(@Nullable Accessible a, String str, boolean interruptCurrentOutput) {
    if (announcer == null) return;

    announcer.announce(a, str, interruptCurrentOutput
                               ? AccessibleAnnouncer.ANNOUNCE_WITH_INTERRUPTING_CURRENT_OUTPUT
                               : AccessibleAnnouncer.ANNOUNCE_WITHOUT_INTERRUPTING_CURRENT_OUTPUT);
  }

  public static boolean isAnnouncingAvailable() {
    return ScreenReader.isActive()
           && JBR.isAccessibleAnnouncerSupported()
           && Registry.is("ide.accessibility.announcing.notifications.available", false);
  }
}
