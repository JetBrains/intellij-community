// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide;

import com.intellij.concurrency.ExecutionInitiator;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.impl.TestOnlyThreading;
import com.intellij.openapi.diagnostic.DefaultLogger;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.extensions.ExtensionNotApplicableException;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.util.EmptyRunnable;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.LoggedErrorProcessor;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestLoggerKt;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import com.intellij.util.ExceptionUtil;
import com.intellij.util.ReflectionUtil;
import com.intellij.util.TestTimeOut;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.concurrency.EdtExecutorService;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import java.awt.AWTEvent;
import java.awt.EventQueue;
import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.InvocationEvent;
import java.awt.event.KeyEvent;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class IdeEventQueueTest {
  private static final Logger LOG = Logger.getInstance(IdeEventQueueTest.class);

  @PerformanceUnitTest
  @Test
  public void testManyEventsStressPerformance() {
    EdtTestUtil.runInEdtAndWait(() -> {
      int N = 100000;
      Benchmark.newBenchmark("Event queue dispatch", () -> {
        UIUtil.dispatchAllInvocationEvents();
        AtomicInteger count = new AtomicInteger();
        for (int i = 0; i < N; i++) {
          SwingUtilities.invokeLater(count::incrementAndGet);
        }
        UIUtil.dispatchAllInvocationEvents();
        assertEquals(N, count.get());
      }).runAsStressTest().start(IdeEventQueueTest.class.getName() + ".testManyEventsStressPerformance - Event queue dispatch");
    });
  }

  @Test
  public void testKeyboardEventsAreDetected(@TestDisposable Disposable disposable) throws InterruptedException {
    EdtTestUtil.runInEdtAndWait(() -> {
      assertTrue(EventQueue.isDispatchThread());
      IdeEventQueue ideEventQueue = IdeEventQueue.getInstance();
      assertSame(ideEventQueue, Toolkit.getDefaultToolkit().getSystemEventQueue());
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
      Set<AWTEvent> isDispatched = new HashSet<>();
      ideEventQueue.addDispatcher(e -> {
        isDispatched.add(e);
        LOG.debug("dispatch: "+e);
        return false;
      }, disposable);
      ideEventQueue.addPostprocessor(e -> {
        LOG.debug("post dispatch: "+e);
        return false;
      }, disposable);
      ideEventQueue.addPostEventListener(e -> {
        LOG.debug("post event hook: "+e);
        return false;
      }, disposable);

      int posted = ideEventQueue.keyboardEventPosted.get();
      int dispatched = ideEventQueue.keyboardEventDispatched.get();
      KeyEvent pressX = new KeyEvent(new JLabel("myKeyPress"), KeyEvent.KEY_PRESSED, 1, InputEvent.ALT_DOWN_MASK | InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK, 11, 'x');
      postCarefully(pressX);
      assertEquals(posted+1, ideEventQueue.keyboardEventPosted.get());
      assertEquals(dispatched, ideEventQueue.keyboardEventDispatched.get());
      dispatchAllInvocationEventsUntilOtherEvent();
      // either it's dispatched by this method or the f*@$ing VCSRefresh activity stomped in, started modal progress and consumed all events via IdeEventQueue.pumpEventsForHierarchy
      assertTrue(isDispatched.contains(pressX) || isConsumed(pressX));

      assertEquals(posted+1, ideEventQueue.keyboardEventPosted.get());
      assertEquals(dispatched+1, ideEventQueue.keyboardEventDispatched.get());

      // do not react to other events
      AWTEvent ev2 = new ActionEvent(new JLabel(), ActionEvent.ACTION_PERFORMED, "myCommand");
      postCarefully(ev2);

      assertEquals(posted+1, ideEventQueue.keyboardEventPosted.get());
      assertEquals(dispatched+1, ideEventQueue.keyboardEventDispatched.get());
      dispatchAllInvocationEventsUntilOtherEvent();
      // either it's dispatched by this method or the f*@$ing VCSRefresh activity stomped in, started modal progress and dispatched all events via IdeEventQueue.pumpEventsForHierarchy by itself
      assertTrue(isDispatched.contains(ev2));

      assertEquals(posted+1, ideEventQueue.keyboardEventPosted.get());
      assertEquals(dispatched+1, ideEventQueue.keyboardEventDispatched.get());

      KeyEvent keyRelease = new KeyEvent(new JLabel("myKeyRelease"), KeyEvent.KEY_RELEASED, 1, InputEvent.ALT_DOWN_MASK | InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK, 11, 'x');
      postCarefully(keyRelease);

      assertEquals(posted+2, ideEventQueue.keyboardEventPosted.get());
      assertEquals(dispatched+1, ideEventQueue.keyboardEventDispatched.get());

      dispatchAllInvocationEventsUntilOtherEvent();
      // either it's dispatched by this method or the f*@$ing VCSRefresh activity stomped in, started modal progress and consumed all events via IdeEventQueue.pumpEventsForHierarchy
      assertTrue(isDispatched.contains(keyRelease) || isConsumed(keyRelease));

      assertEquals(posted+2, ideEventQueue.keyboardEventPosted.get());
      assertEquals(dispatched+2, ideEventQueue.keyboardEventDispatched.get());
    });
  }

  @Test
  public void testInputEventIsAttributedToUser(@TestDisposable Disposable disposable) {
    EdtTestUtil.runInEdtAndWait(() -> {
      IdeEventQueue eventQueue = IdeEventQueue.getInstance();
      AtomicReference<ExecutionInitiator> initiator = new AtomicReference<>();
      KeyEvent inputEvent = new KeyEvent(new JLabel(), KeyEvent.KEY_PRESSED, 1, 0, KeyEvent.VK_X, 'x');
      eventQueue.addPreprocessor(event -> {
        if (event == inputEvent) {
          initiator.set(ExecutionInitiator.Companion.currentOrNull());
        }
        return false;
      }, disposable);

      eventQueue.dispatchEvent(inputEvent);

      assertSame(ExecutionInitiator.Companion.getUSER(), initiator.get());
      assertNull(ExecutionInitiator.Companion.currentOrNull());
    });
  }

  @Test
  public void testInvocationEventIsNotAttributedToUser() {
    EdtTestUtil.runInEdtAndWait(() -> {
      AtomicReference<ExecutionInitiator> initiator = new AtomicReference<>();
      InvocationEvent invocationEvent = new InvocationEvent(this, () -> initiator.set(ExecutionInitiator.Companion.currentOrNull()));

      IdeEventQueue.getInstance().dispatchEvent(invocationEvent);

      assertNull(initiator.get());
      assertNull(ExecutionInitiator.Companion.currentOrNull());
    });
  }

  private static void postCarefully(AWTEvent event) {
    LOG.debug("posting " + event);
    IdeEventQueue ideEventQueue = IdeEventQueue.getInstance();
    boolean posted = ideEventQueue.doPostEvent(event, false);
    assertTrue(posted, "Was not posted: "+event);
    boolean mustBeConsumed = event.getID() == ActionEvent.ACTION_PERFORMED;
    assertEquals(mustBeConsumed, ReflectionUtil.getField(AWTEvent.class, event, boolean.class, "consumed").booleanValue());
    assertTrue(ReflectionUtil.getField(AWTEvent.class, event, boolean.class, "isPosted"));
  }
  private static boolean isConsumed(InputEvent event) {
    return event.isConsumed();
  }

  // need this because everybody can post some crazy stuff to IdeEventQueue, so we have to filter InvocationEvents out
  private static void dispatchAllInvocationEventsUntilOtherEvent() throws InterruptedException {
    while (true) {
      AWTEvent event = PlatformTestUtil.dispatchNextEventIfAny();
      LOG.debug("event dispatched in dispatchAll() "+event+"; -"+(event instanceof InvocationEvent ? "continuing" : "returning"));
      if (!(event instanceof InvocationEvent)) break;
    }
  }

  private static class MyException extends RuntimeException {
  }
  private static void throwMyException() {
    throw new MyException();
  }

  private static void checkMyExceptionThrownImmediately() {
    TestTimeOut t = TestTimeOut.setTimeout(10, TimeUnit.SECONDS);
    while (true) {
      try {
        UIUtil.dispatchAllInvocationEvents();
      }
      catch (Throwable e) {
        assertTrue(ExceptionUtil.causedBy(e, MyException.class), e.toString());
        break;
      }
      assertFalse(t.timedOut());
    }
  }

  @Test
  public void testExceptionInInvokeLateredRunnableMustThrowImmediatelyInTests() {
    EdtTestUtil.runInEdtAndWait(() -> {
      SwingUtilities.invokeLater(() -> throwMyException());
      checkMyExceptionThrownImmediately();
    });
  }

  @Test
  public void testAppInvokeLateredRunnableMustThrowImmediatelyInTests() {
    EdtTestUtil.runInEdtAndWait(() -> {
      SwingUtilities.invokeLater(()->ApplicationManager.getApplication().invokeLater(()->throwMyException()));
      checkMyExceptionThrownImmediately();
    });
  }

  @Test
  public void testEdtExecutorRunnableMustThrowImmediatelyInTests() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ApplicationManager.getApplication().invokeLater(() -> throwMyException(), ModalityState.nonModal());
      checkMyExceptionThrownImmediately();
    });
  }

  @Test
  public void testEdtScheduledExecutorRunnableMustThrowImmediatelyInTests() throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      TestLoggerKt.rethrowLoggedErrorsIn(() -> {
        EdtExecutorService.getScheduledExecutorInstance().schedule(() -> throwMyException(), 1, TimeUnit.MILLISECONDS);
        checkMyExceptionThrownImmediately();
      });
    });
  }

  @Test
  public void testNoExceptionEvenCreatedByThanosExtensionNotApplicableExceptionMustKillEDT(@TestDisposable Disposable disposable) {
    EdtTestUtil.runInEdtAndWait(() -> {
      assertTrue(SwingUtilities.isEventDispatchThread());
      DefaultLogger.disableStderrDumping(disposable);
      throwInIdeEventQueueDispatch(ExtensionNotApplicableException.create(), null); // ControlFlowException silently ignored
      throwInIdeEventQueueDispatch(new ProcessCanceledException(), null);  // ControlFlowException silently ignored
      Error error = new Error();
      throwInIdeEventQueueDispatch(error, error);
    });
  }

  private void throwInIdeEventQueueDispatch(@NotNull Throwable toThrow, Throwable expectedToBeLogged) {
    AtomicBoolean run = new AtomicBoolean();
    InvocationEvent event = new InvocationEvent(this, () -> {
      run.set(true);
      ExceptionUtil.rethrow(toThrow);
    });
    Runnable runnable = () -> {
      IdeEventQueue ideEventQueue = IdeEventQueue.getInstance();
      ideEventQueue.executeInProductionModeEvenThoughWeAreInTests(() -> ideEventQueue.dispatchEvent(event));
    };
    
    Throwable error;
    if (expectedToBeLogged != null) {
      error = LoggedErrorProcessor.executeAndReturnLoggedError(runnable);
    }
    else {
      runnable.run();
      error = null;
    }
    assertTrue(run.get());
    assertSame(expectedToBeLogged, error);
  }

  @Test
  public void testPumpEventsForHierarchyMustExitOnIsFutureDoneCondition() {
    EdtTestUtil.runInEdtAndWait(() -> {
      assertTrue(SwingUtilities.isEventDispatchThread());
      var ideEventQueue = IdeEventQueue.getInstance();
      var future = new CompletableFuture<>();
      var cancelEventTime = TestTimeOut.setTimeout(2, TimeUnit.SECONDS);
      var component = new JLabel();
      AppExecutorUtil.getAppScheduledExecutorService().schedule(() -> SwingUtilities.invokeLater(EmptyRunnable.getInstance()), 100, TimeUnit.MILLISECONDS);
      var start = System.nanoTime();
      ideEventQueue.pumpEventsForHierarchy(component, future, _ -> {
        if (cancelEventTime.isTimedOut()) {
          future.complete(null);
        }
        // post InvocationEvent to give getNextEvent work to do
        SwingUtilities.invokeLater(EmptyRunnable.getInstance());
      });
      var elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
      // check that first, we did exit the pumpEventsForHierarchy and second, at the right moment
      assertTrue(cancelEventTime.isTimedOut(), String.valueOf(elapsedMs));
    });
  }

  @Test
  public void testNonLockedEventDispatcherHasNoWriteIntentAccess(@TestDisposable Disposable disposable) {
    EdtTestUtil.runInEdtAndWait(() -> {
      TestOnlyThreading.releaseTheAcquiredWriteIntentLockThenExecuteActionAndTakeWriteIntentLockBack(() -> {
        assertFalse(ApplicationManager.getApplication().isWriteIntentLockAcquired());
        var ideEventQueue = IdeEventQueue.getInstance();
        var threadingSupport = ApplicationManager.getApplication().getThreadingSupport();
        var hasWriteIntentAccess = new AtomicBoolean(false);
        var dispatcherCalled = new AtomicBoolean(false);

        // Create a NonLockedEventDispatcher that tries to check for write intent access
        IdeEventQueue.NonLockedEventDispatcher dispatcher = e -> {
          dispatcherCalled.set(true);
          // This should not have write intent access
          hasWriteIntentAccess.set(threadingSupport.isWriteIntentReadAccessAllowed());
          return false;
        };

        ideEventQueue.addDispatcher(dispatcher, disposable);

        // Post a test event to trigger the dispatcher
        var testEvent = new ActionEvent(new JLabel(), ActionEvent.ACTION_PERFORMED, "test");
        postCarefully(testEvent);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertTrue(dispatcherCalled.get(), "NonLockedEventDispatcher should have been called");
        assertFalse(hasWriteIntentAccess.get(), "NonLockedEventDispatcher should not have write intent access");
      });
    });
  }

  @Test
  public void testRegularEventDispatcherHasWriteIntentAccess(@TestDisposable Disposable disposable) {
    EdtTestUtil.runInEdtAndWait(() -> {
      TestOnlyThreading.releaseTheAcquiredWriteIntentLockThenExecuteActionAndTakeWriteIntentLockBack(() -> {
        assertFalse(ApplicationManager.getApplication().isWriteIntentLockAcquired());

        var ideEventQueue = IdeEventQueue.getInstance();
        var threadingSupport = ApplicationManager.getApplication().getThreadingSupport();
        var hasWriteIntentAccess = new AtomicBoolean(false);
        var dispatcherCalled = new AtomicBoolean(false);

        // Create a regular EventDispatcher to verify it has write intent access (for comparison)
        @SuppressWarnings("deprecation")
        IdeEventQueue.EventDispatcher dispatcher = e -> {
          dispatcherCalled.set(true);
          // Regular dispatchers should have write intent access
          hasWriteIntentAccess.set(threadingSupport.isWriteIntentReadAccessAllowed());
          return false;
        };

        ideEventQueue.addDispatcher(dispatcher, disposable);

        // Post a test event to trigger the dispatcher
        var testEvent = new ActionEvent(new JLabel(), ActionEvent.ACTION_PERFORMED, "test");
        postCarefully(testEvent);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertTrue(dispatcherCalled.get(), "Regular EventDispatcher should have been called");
        assertTrue(hasWriteIntentAccess.get(), "Regular EventDispatcher should have write intent access");
      });
    });
  }
}
