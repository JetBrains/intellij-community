// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.util.concurrency;

import com.intellij.util.WaitFor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class WaitForTest {
  private long myStarted;

  @BeforeEach
  public void setUp() {
    myStarted = System.currentTimeMillis();
  }

  @Test
  public void testWaitFor() {

    WaitFor waitFor = new WaitFor() {
      @Override
      public boolean condition() {
        return System.currentTimeMillis() > myStarted + 2000;
      }
    };

    assertTrue(System.currentTimeMillis() > myStarted + 2000, "Condition isn't met");
    assertTrue(waitFor.isConditionRealized());
    assertFalse(waitFor.isInterrupted());
  }

  @Test
  public void testInterrupt() throws Exception {
    final WaitFor[] waitFor = new WaitFor[1];
    Thread thread = new Thread("wat for test") {
      @Override
      public void run() {
        waitFor[0] = new WaitFor() {
          @Override
          protected boolean condition() {
            interrupt();
            return false;
          }
        };
      }
    };
    thread.start();
    thread.join();

    assertFalse(waitFor[0].isConditionRealized());
    assertTrue(waitFor[0].isInterrupted());
  }

  @Test
  public void testWaitWithTimeout() throws Exception {
    WaitFor waitFor = new WaitFor(100) {
      @Override
      public boolean condition() {
        return System.currentTimeMillis() > myStarted + 2000;
      }
    };

    Thread.sleep(5);
    final long end = System.currentTimeMillis();
    assertTrue(end < myStarted + 2000, "Condition is met");
    assertFalse(waitFor.isConditionRealized());
    assertFalse(waitFor.isInterrupted());
    assertTrue(end >= myStarted + 100, "Timeout should occur:" + (end - myStarted - 100));
  }

  @Test
  public void testWaitWithActionRun() throws Exception {
    final AtomicLong toStore = new AtomicLong();
    final WaitFor waitFor = new WaitFor(5 * 1000, () -> toStore.set(System.currentTimeMillis())) {
      @Override
      public boolean condition() {
        return System.currentTimeMillis() - myStarted > 2000;
      }
    };

    assertTrue(new WaitFor(3000) {
      @Override
      protected boolean condition() {
        return waitFor.isConditionRealized();
      }
    }.isConditionRealized());

    assertTrue(waitFor.isConditionRealized());

    waitFor.join();

    long stamp = toStore.get();
    assertTrue(stamp - myStarted > 2000, "Runnable was not run when condition becomes true:" + (stamp - myStarted));
  }
}
