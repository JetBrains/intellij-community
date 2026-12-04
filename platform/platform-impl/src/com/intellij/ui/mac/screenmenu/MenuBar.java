// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.mac.screenmenu;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JFrame;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.event.WindowListener;
import java.util.Arrays;
import java.util.Objects;

public final class MenuBar extends Menu {
  private static long[] ourLastMenuBarPeers;

  private @Nullable Window myFrame;
  private final boolean myFrameless;
  private final WindowListener myListener = new WindowAdapter() {
    @Override
    public void windowActivated(WindowEvent e) {
      refillIfNeeded();
    }
  };

  public MenuBar(@Nullable String title, @NotNull JFrame frame) {
    this(title, frame, false);
  }

  /**
   * @param frameless {@code true} for a menu bar whose frame never shows.
   *                  Such a menu bar installs its items into the system menu while its frame is not active.
   *                  A frame that becomes active later installs the items of its own menu bar in their place.
   */
  @ApiStatus.Internal
  public MenuBar(@Nullable String title, @NotNull JFrame frame, boolean frameless) {
    super(title);
    myFrameless = frameless;
    setFrame(frame);
  }

  public synchronized void setFrame(@Nullable Window frame) {
    Objects.requireNonNull(myListener);
    if (myFrame != null) {
      myFrame.removeWindowListener(myListener);
    }
    myFrame = frame;
    if (myFrame != null) {
      myFrame.addWindowListener(myListener);
    }
  }

  /** @noinspection NonPrivateFieldAccessedInSynchronizedContext*/
  private synchronized void refillIfNeeded() {
    if (Arrays.equals(myCachedPeers, ourLastMenuBarPeers)) {
      return;
    }
    refillImpl(true);
  }

  /** @noinspection NonPrivateFieldAccessedInSynchronizedContext, AssignmentToStaticFieldFromInstanceMethod */
  @Override
  synchronized void refillImpl(boolean onAppKit) {
    if (myCachedPeers != null && myFrame != null && (myFrameless || myFrame.isActive())) {
      ourLastMenuBarPeers = myCachedPeers;
      nativeRefill(0, myCachedPeers, onAppKit);
    }
  }

  @Override
  public synchronized void dispose() {
    setFrame(null);
    super.dispose();
  }
}
