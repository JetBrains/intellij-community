// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.xdebugger;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.xdebugger.XBreakpointsFixture.MyBreakpointProperties;
import com.intellij.xdebugger.impl.breakpoints.XLineBreakpointImpl;
import org.junit.jupiter.api.Test;

import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.intellij.xdebugger.XBreakpointsFixtureKt.xBreakpointsFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * IJPL-265029: {@code BackendXBreakpointApi.updatePosition} resets the cached position of a line breakpoint on its own
 * thread, so {@link XLineBreakpointImpl#getSourcePosition()} must return the position it computed, not read the cache
 * again after a reset may have cleared it.
 */
@TestApplication
public class XLineBreakpointSourcePositionTest {
  private final TestFixture<XBreakpointsFixture> breakpointsFixture = xBreakpointsFixture();

  @Test
  public void testSourcePositionIsNotLostToAConcurrentReset() throws Exception {
    XBreakpointsFixture fixture = breakpointsFixture.get();
    VirtualFile file = fixture.createFile("a.txt");
    XLineBreakpointImpl<?> breakpoint =
      (XLineBreakpointImpl<?>)fixture.addLineBreakpoint(file.getUrl(), 0, new MyBreakpointProperties("position"));
    AtomicBoolean stop = new AtomicBoolean();
    Future<?> resets = AppExecutorUtil.getAppExecutorService().submit(() -> {
      while (!stop.get()) {
        breakpoint.resetSourcePosition(-1);
      }
    });
    try {
      // With the field read again after it was assigned, a read returned null within milliseconds
      long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
      while (System.nanoTime() < end) {
        assertNotNull(ApplicationManager.getApplication().runReadAction((Computable<XSourcePosition>)breakpoint::getSourcePosition));
      }
    }
    finally {
      stop.set(true);
      resets.get(10, TimeUnit.SECONDS);
    }
  }
}
