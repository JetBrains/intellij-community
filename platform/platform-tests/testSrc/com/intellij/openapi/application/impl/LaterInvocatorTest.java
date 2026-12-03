// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.impl;

import com.intellij.idea.IgnoreJUnit3;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.diagnostic.DefaultLogger;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Conditions;
import com.intellij.openapi.util.EmptyRunnable;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.LeakHunter;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.SkipInHeadlessEnvironment;
import com.intellij.testFramework.TestLoggerKt;
import com.intellij.testFramework.UITestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import com.intellij.util.ObjectUtils;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.intellij.util.ref.GCWatcher;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.Container;
import java.awt.Dialog;
import java.awt.Frame;
import java.awt.GraphicsEnvironment;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import static com.intellij.openapi.application.impl.UtilKt.assertReferenced;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@SkipInHeadlessEnvironment
@TestApplication
public class LaterInvocatorTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  private final List<String> myOrder = new ArrayList<>();

  private Container myWindow1;
  private Container myWindow2;

  private final Runnable LEAVE_MODAL = new Runnable() {
    @Override
    public void run() {
      LaterInvocator.leaveModal(myWindow1);
    }
    @Override
    public String toString() {
      return "leave modal later";
    }

  };
  private final Runnable ENTER_MODAL = new Runnable() {
    @Override
    public void run() {
      LaterInvocator.enterModal(myWindow1);
    }

    @Override
    public String toString() {
      return "enter modal later";
    }
  };

  @BeforeEach
  void setUp() {
    myWindow1 = new Container() {
      @Override
      public String toString() {
        return "Window1";
      }
    };
    myWindow2 = new Container() {
      @Override
      public String toString() {
        return "Window2";
      }
    };
    EdtTestUtil.runInEdtAndWait(() -> {
      Object[] modalEntities = LaterInvocator.getCurrentModalEntities();
      assertThat(Arrays.asList(modalEntities))
        .as("Probably some of the previous tests didn't left their entries, Expect no modal entries but got: " +
            Arrays.toString(modalEntities))
        .isEmpty();
    });
    EdtTestUtil.runInEdtAndWait(() -> assertFalse(LaterInvocator.isInModalContext(), "Can't run test " + ModalityState.current()));

    flushSwingQueue();
  }

  @AfterEach
  void tearDown() {
    myOrder.clear();
    flushSwingQueue();
    UIUtil.invokeAndWaitIfNeeded(() -> LaterInvocator.leaveAllModals());
  }

  @Test
  public void testReorder() {
    UIUtil.invokeAndWaitIfNeeded(() -> {
      LaterInvocator.enterModal(myWindow1);
      synchronized (this) {
        blockSwingThread();
        ApplicationManager.getApplication().invokeLater(new MyRunnable("1"), ModalityState.nonModal());
        SwingUtilities.invokeLater(ENTER_MODAL);
        LaterInvocator.leaveModal(myWindow1);
        SwingUtilities.invokeLater(LEAVE_MODAL);
        ApplicationManager.getApplication().invokeLater(new MyRunnable("2"), ModalityState.nonModal());
      }
      flushSwingQueue();
      checkOrder(2);
    });
  }

  @Test
  public void testTrueReorder() {
    SwingUtilities.invokeLater(() -> {
      LaterInvocator.enterModal(myWindow1);
      ApplicationManager.getApplication().invokeLater(new MyRunnable("1"), ModalityState.nonModal());
      SwingUtilities.invokeLater(ENTER_MODAL);
      LaterInvocator.leaveModal(myWindow1);
      SwingUtilities.invokeLater(LEAVE_MODAL);
      ApplicationManager.getApplication().invokeLater(new MyRunnable("2"), ModalityState.nonModal());
    });
    flushSwingQueue();
    flushSwingQueue();
    checkOrder(2);
  }

  @Test
  public void testNonModalOrder() {
    UIUtil.invokeAndWaitIfNeeded(() -> {
      var queue = new ArrayDeque<Integer>();
      var n = 10_000;

      for (int i = 0; i < n; i++) {
        var capturedValue = i;
        ApplicationManager.getApplication().invokeLater(() -> {
          queue.add(capturedValue);
        }, ModalityState.nonModal());

        if (i % 1000 == 0) {
          LaterInvocator.enterModal(myWindow1);
          flushSwingQueue();
          assertTrue(queue.isEmpty());
          LaterInvocator.leaveModal(myWindow1);
        }
      }

      flushSwingQueue();

      assertEquals(n, queue.size());
      var counter = 0;
      for (int i = 0; i < n; i++) {
        var item = (int)queue.poll();
        assertEquals(counter++, item);
      }
    });
  }

  @Test
  public void testEverInvoked() {
    UIUtil.invokeAndWaitIfNeeded(() -> {
      LaterInvocator.enterModal(myWindow1);
      ApplicationManager.getApplication().invokeLater(ENTER_MODAL, ModalityState.nonModal());
      ApplicationManager.getApplication().invokeLater(new MyRunnable("1"), ModalityState.nonModal());
      LaterInvocator.leaveModal(myWindow1);
      flushSwingQueue();
      flushSwingQueue();
      checkOrder(0);
      SwingUtilities.invokeLater(LEAVE_MODAL);
      flushSwingQueue();
      flushSwingQueue();
      checkOrder(1);
    });
  }

  @Test
  public void testDoesNotInvokeWhenModal() {
    UIUtil.invokeAndWaitIfNeeded(() -> {
      LaterInvocator.enterModal(myWindow1);

      ApplicationManager.getApplication().invokeLater(ENTER_MODAL, ModalityState.nonModal());
      ApplicationManager.getApplication().invokeLater(new MyRunnable("1"), ModalityState.nonModal());
      LaterInvocator.leaveModal(myWindow1);
      flushSwingQueue();
      checkOrder(0);
      LaterInvocator.leaveModal(myWindow1);
      flushSwingQueue();
      checkOrder(1);
    });
  }

  @Test
  public void testStress() {
    ApplicationManagerEx.runInStressTest(true, () -> {
      UIUtil.invokeAndWaitIfNeeded(() -> {
        int N = 1000;
        for (int i = 0; i < N; i++) {
          assertThat(LaterInvocator.getCurrentModalEntities()).isEmpty();
          LaterInvocator.enterModal(myWindow2);
          //some weird things like MyFireIdleRequest may still sneak in
          //assertEquals(null, LaterInvocator.dumpQueue());
          assertTrue(LaterInvocator.isInModalContext());
          assertEquals(1, LaterInvocator.getCurrentModalEntities().length);

          LaterInvocator.invokeLater(ModalityState.nonModal(), Conditions.alwaysFalse(), new Runnable() {
            @Override
            public void run() {
              assertFalse(LaterInvocator.isInModalContext());
            }

            @Override
            public String toString() {
              return "ass2";
            }
          });
          LaterInvocator.invokeLater(ModalityState.nonModal(), Conditions.alwaysFalse(), ENTER_MODAL);

          LaterInvocator.invokeLater(ModalityState.nonModal(), Conditions.alwaysFalse(), new MyRunnable("1"));

          //some weird things like MyFireIdleRequest may still sneak in
          //java.util.List<Object> dump = LaterInvocator.dumpQueue();
          //assertEquals(dump.toString(), 3, dump.size());

          LaterInvocator.leaveModal(myWindow2);
          PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
          assertTrue(LaterInvocator.isInModalContext());

          checkOrder(0);

          SwingUtilities.invokeLater(LEAVE_MODAL);
          flushSwingQueue();
          assertFalse(LaterInvocator.isInModalContext());

          PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
          checkOrder(1);

          LaterInvocator.leaveAllModals();
          myOrder.clear();
          flushSwingQueue();
        }
      });
    });
  }


  @Test
  public void testOrderWithSwingInvokeLater2() {
    UIUtil.invokeAndWaitIfNeeded(() -> {
      LaterInvocator.enterModal(myWindow1);
      synchronized (this) {
        blockSwingThread();
        ApplicationManager.getApplication().invokeLater(new MyRunnable("2"), ModalityState.nonModal());
        SwingUtilities.invokeLater(LEAVE_MODAL);
        SwingUtilities.invokeLater(new MyRunnable("1"));
        ApplicationManager.getApplication().invokeLater(new MyRunnable("3"), ModalityState.nonModal());
      }
      flushSwingQueue();
      checkOrder(3);
    });
  }

  @Test
  public void testOrderWithSwingInvokeLater3() {
    UIUtil.invokeAndWaitIfNeeded(() -> {
      LaterInvocator.enterModal(myWindow1);
      synchronized (this) {
        blockSwingThread();
        SwingUtilities.invokeLater(new MyRunnable("1"));
        ApplicationManager.getApplication().invokeLater(() -> ApplicationManager.getApplication().invokeLater(new MyRunnable("3"), ModalityState.nonModal()), ModalityState.nonModal());
        SwingUtilities.invokeLater(LEAVE_MODAL);
        ApplicationManager.getApplication().invokeLater(new MyRunnable("2"), ModalityState.nonModal());
      }
      flushSwingQueue();
      checkOrder(3);
    });
  }

  @Test
  public void testExpired() {
    UIUtil.invokeAndWaitIfNeeded(new Runnable() {
      @Override
      public void run() {
        ArrayList<String> consumed = new ArrayList<>();
        synchronized (LaterInvocatorTest.this) {
          blockSwingThread();
          ApplicationManager.getApplication().invokeLater(new Runnable() {
            @Override
            public void run() {
              ApplicationManager.getApplication().invokeLater(new MyRunnable("1") {
                @Override
                public void run() {
                  super.run();
                  fail("Should not be executed");
                }
              }, Conditions.alwaysTrue());
              consumed.add("1");
            }
          }, ModalityState.nonModal());
          ApplicationManager.getApplication().invokeLater(() -> {
            new MyRunnable("2").run();
            consumed.add("2");
          }, ModalityState.nonModal());
        }
        flushSwingQueue();

        assertThat(consumed).hasSize(2);
      }
    });
  }

  @Test
  public void testOrderWithSwingInvokeLater4() {
    UIUtil.invokeAndWaitIfNeeded(() -> {
      SwingUtilities.invokeLater(ENTER_MODAL);
      flushSwingQueue();
      synchronized (this) {
        blockSwingThread();
        SwingUtilities.invokeLater(new MyRunnable("1"));
        ApplicationManager.getApplication().invokeLater(new MyRunnable("3"), ModalityState.nonModal());
        SwingUtilities.invokeLater(LEAVE_MODAL);
        SwingUtilities.invokeLater(ENTER_MODAL);
        SwingUtilities.invokeLater(() -> {
          SwingUtilities.invokeLater(new MyRunnable("2"));
          ApplicationManager.getApplication().invokeLater(new MyRunnable("5"), ModalityState.nonModal());
        });
        ApplicationManager.getApplication().invokeLater(new MyRunnable("4"), ModalityState.nonModal());
      }
      flushSwingQueue();
      SwingUtilities.invokeLater(LEAVE_MODAL);
      flushSwingQueue();
      checkOrder(5);
    });
  }

  @Test
  public void testDeadLock() throws InterruptedException, ExecutionException {
    Object lock = new Object();
    boolean[] started = { false };
    AtomicReference<Future<?>> thread = new AtomicReference<>();

    UIUtil.invokeAndWaitIfNeeded(() -> {
      synchronized (this) {
        blockSwingThread();
        ApplicationManager.getApplication().invokeLater(() -> {
          thread.set(ApplicationManager.getApplication().executeOnPooledThread(() -> {
            synchronized (lock) {
              started[0] = true;
              ApplicationManager.getApplication().invokeLater(new MyRunnable("1"), ModalityState.nonModal());
              lock.notifyAll();
            }
          }));
          while (!started[0]) {
            try {
              //noinspection BusyWait
              Thread.sleep(5);
            }
            catch (InterruptedException e) {
              fail(e.getMessage());
            }
          }
          synchronized (lock) {
            checkOrder(0);
          }
        }, ModalityState.nonModal());
      }
      flushSwingQueue();
      flushSwingQueue();
      checkOrder(1);
    });
    thread.get().get();
  }

  static void flushSwingQueue() {
    if (SwingUtilities.isEventDispatchThread()) {
      UIUtil.dispatchAllInvocationEvents();
    }
    else {
      UIUtil.pump();
    }
    //some weird things like MyFireIdleRequest may still sneak in
    //assertEquals(null, Toolkit.getDefaultToolkit().getSystemEventQueue().peekEvent());
  }

  private void blockSwingThread() {
    ThreadingAssertions.assertEventDispatchThread();
    SwingUtilities.invokeLater(new Lock(this));
  }

  private void checkOrder(int count) {
    synchronized(myOrder) {
      String order = printOrder();
      if (count != myOrder.size()) {
        fail(order + "Expected " + count + " items but was " + myOrder.size());
      }
      for (int i = 1; i <= count; i++)
        if (!String.valueOf(i).equals(myOrder.get(i - 1))) {
          //System.out.println("Count: " + count);
          fail(order + "Bad order");
        }
    }
  }

  private String printOrder() {
    StringBuilder out = new StringBuilder("Order: ");
    for (String order : myOrder) {
      out.append(order).append(" ");
    }
    out.append('\n');
    return out.toString();
  }

  private class MyRunnable implements Runnable {
    private final String myId;

    MyRunnable(@NotNull String id) {
      myId = id;
    }

    @Override
    public void run() {
      //System.out.println("executed: " + myId);
      synchronized(myOrder) {
        myOrder.add(myId);
      }
    }

    @Override
    public String toString() {
      return "run #" + myId;
    }
  }

  private static class Lock implements Runnable {
    private final Object myLock;

    Lock(Object lock) {
      myLock = lock;
    }

    @Override
    public void run() {
      //noinspection EmptySynchronizedStatement
      synchronized (myLock) {
        //System.out.print("");
      }
    }
  }

  @Test
  public void testInvokeLaterWithNonexistentModalityStateIsInvokedInLowerModalityState() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      LaterInvocator.enterModal(myWindow2);
      ModalityState window2State = ModalityState.current();
      LaterInvocator.leaveModal(myWindow2);
      LaterInvocator.invokeLater(window2State, Conditions.alwaysFalse(), new MyRunnable("1"));

      LaterInvocator.enterModal(myWindow1);
      flushSwingQueue();
      checkOrder(0);

      LaterInvocator.leaveModal(myWindow1);
      flushSwingQueue();
      checkOrder(1);

      LaterInvocator.invokeLater(window2State, Conditions.alwaysFalse(), new MyRunnable("2"));
      flushSwingQueue();
      checkOrder(2);
    });
  }

  @Test
  public void testModalityStateStaysTheSameBetweenInvocations() {
    UIUtil.invokeAndWaitIfNeeded(() -> {
      Object modal1 = new Object();
      Object modal2 = new Object();

      LaterInvocator.enterModal(modal1);
      ModalityState modalityState1 = ModalityState.current();
      assertSame(modalityState1, ModalityState.current());

      LaterInvocator.enterModal(modal2);
      assertNotSame(modalityState1, ModalityState.current());
      LaterInvocator.leaveModal(modal2);

      assertSame(modalityState1, ModalityState.current());
    });
  }

  @Test
  public void testNonNestedModalityState() { //happens with per-project modality
    Object modal1 = ObjectUtils.sentinel("modal1");
    Object modal2 = ObjectUtils.sentinel("modal2");
    UIUtil.invokeAndWaitIfNeeded(() -> {
      LaterInvocator.enterModal(modal1); // [modal1]
      ModalityState ms_1 = ModalityState.current();
      ApplicationManager.getApplication().invokeLater(new MyRunnable("m1"), ms_1);

      LaterInvocator.enterModal(modal2); //[modal1, modal2]
      ModalityState ms_12 = ModalityState.current();
      assertNotSame(ms_1, ms_12);
      assertFalse(ms_12.accepts(ms_1));

      UIUtil.dispatchAllInvocationEvents();
      assertThat(myOrder).isEmpty();

      ApplicationManager.getApplication().invokeLater(new MyRunnable("m12"), ms_12);


      LaterInvocator.leaveModal(modal1); // [modal2]
      assertThat(myOrder).isEmpty();
      UIUtil.dispatchAllInvocationEvents();
      assertThat(myOrder).containsExactly("m12");

      ModalityState ms_2 = ModalityState.current();
      assertSame(ms_12, ms_2);
      assertFalse(ms_2.accepts(ms_1));

      ApplicationManager.getApplication().invokeLater(new MyRunnable("m1x"), ms_1);
      ApplicationManager.getApplication().invokeLater(new MyRunnable("m2"), ms_2);
      UIUtil.dispatchAllInvocationEvents();
      assertThat(myOrder).containsExactly("m12", "m2");


      LaterInvocator.leaveModal(modal2); // NON_MODAL
      UIUtil.dispatchAllInvocationEvents();
      assertThat(myOrder).containsExactly("m12", "m2", "m1", "m1x");
    });
  }

  @Test
  public void testModalityStateCurrentAllowedOnlyFromEDT(@TestDisposable Disposable testDisposable) throws Exception {
    DefaultLogger.disableStderrDumping(testDisposable);
    TestLoggerKt.rethrowLoggedErrorsIn(() -> {
      Future<ModalityState> future = ApplicationManager.getApplication().executeOnPooledThread(() -> ModalityState.current());
      try {
        future.get(1000, TimeUnit.MILLISECONDS);
        fail("should fail");
      }
      catch (ExecutionException e) {
        assertThat(e.getMessage()).contains("EventQueue.isDispatchThread()=false");
      }
    });
  }

  @Test
  public void testDispatchInvocationEventsWorksForJustSubmitted() {
    Application app = ApplicationManager.getApplication();
    app.invokeAndWait(() -> {
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
      app.invokeLater(() -> {
        myOrder.add("1");
        assertThat(myOrder).containsExactly("1");
        UIUtil.dispatchAllInvocationEvents();
        assertThat(myOrder).containsExactly("1", "2");
      });
      app.invokeLater(new MyRunnable("2"));
      UIUtil.dispatchAllInvocationEvents();
    });
    assertThat(myOrder).containsExactly("1", "2");
  }

  @Test
  public void testDispatchInvocationEventsVsInvokeLaterFromBgThreadRace() {
    Application app = ApplicationManager.getApplication();
    app.invokeAndWait(() -> {
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
      for (int i = 0; i < 20; i++) {
        AtomicBoolean executed = new AtomicBoolean();
        app.executeOnPooledThread(() -> app.invokeLater(EmptyRunnable.INSTANCE));
        app.invokeLater(() -> executed.set(true));
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertTrue(executed.get(), "The EDT invocation did not run");
      }
    });

  }

  @SuppressWarnings("StringOperationCanBeSimplified")
  @Test
  public void testDifferentStatesAreNotEqualAfterGc() {
    String s1 = new String("foo");
    String s2 = new String("bar");
    ModalityStateEx state1 = new ModalityStateEx(Arrays.asList("common", s1));
    ModalityStateEx state2 = new ModalityStateEx(Arrays.asList("common", s2));
    assertNotEquals(state1, state2);

    GCWatcher watcher = GCWatcher.tracking(s1, s2);
    //noinspection UnusedAssignment
    s1 = s2 = null;
    watcher.ensureCollected();
    assertNotEquals(state1, state2);
  }

  @Test
  public void testStateForComponentIdentity() {
    ApplicationManager.getApplication().invokeAndWait(() -> {
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
      UITestUtil.runWithHeadlessProperty(false, () -> {
        myWindow1 = new Frame();
        myWindow2 = new Frame();
        JPanel panel = new JPanel();
        myWindow1.add(panel);
        LaterInvocator.enterModal(myWindow1);

        ModalityState state1 = ModalityState.stateForComponent(myWindow1);
        assertSame(state1, ModalityState.stateForComponent(myWindow1));
        assertSame(state1, ModalityState.stateForComponent(panel));

        LaterInvocator.enterModal(myWindow1);
        assertSame(state1, ModalityState.stateForComponent(panel));
        assertNotSame(state1, ModalityState.stateForComponent(myWindow2));
      });
      }
    );
  }

  @Test
  public void testProgressModality() {
    ApplicationManager.getApplication().invokeAndWait(() -> ProgressManager.getInstance().run(new Task.Modal(projectFixture.get(), "", false) {
      @Override
      public void run(@NotNull ProgressIndicator indicator) {
        ModalityState state = indicator.getModalityState();
        assertSame(state, ModalityState.defaultModalityState());
        ApplicationManager.getApplication().invokeAndWait(() -> assertSame(state, ModalityState.defaultModalityState()), state);
      }
    }));
  }

  @IgnoreJUnit3
  @PerformanceUnitTest
  @Test
  public void testSwingThroughIdeEventQueuePerformance(TestInfo testInfo) {
    int N = 1_000_000;

    AtomicInteger counter = new AtomicInteger();
    Runnable r = () -> counter.incrementAndGet();

    Benchmark.newBenchmark(testInfo.getTestMethod().orElseThrow().getName().substring("test".length()), () -> {
      for (int i = 0; i < N; i++) {
        if (i % 8192 == 0) {
          // decrease GC pressure, we're not measuring that
          SwingUtilities.invokeAndWait(EmptyRunnable.getInstance());
        }
        SwingUtilities.invokeLater(r);
      }
      SwingUtilities.invokeAndWait(EmptyRunnable.getInstance());
      assertEquals(N, counter.getAndSet(0));
    }).runAsStressTest().start();
  }

  @IgnoreJUnit3
  @PerformanceUnitTest
  @Test
  public void testApplicationInvokeLaterPerformance(TestInfo testInfo) {
    int N = 1_000_000;
    AtomicInteger counter = new AtomicInteger();
    Runnable r = () -> counter.incrementAndGet();
    Benchmark.newBenchmark(testInfo.getTestMethod().orElseThrow().getName().substring("test".length()), () -> {
      Application application = ApplicationManager.getApplication();
      for (int i = 0; i < N; i++) {
        if (i % 8192 == 0) {
          // decrease GC pressure, we're not measuring that
          application.invokeAndWait(EmptyRunnable.getInstance());
        }
        application.invokeLater(r);
      }
      application.invokeAndWait(EmptyRunnable.getInstance());
      assertEquals(N, counter.getAndSet(0));
    }).runAsStressTest().start();
  }

  @IgnoreJUnit3
  @PerformanceUnitTest
  @Test
  public void testApplicationInvokeLaterInModalContextPerformance(TestInfo testInfo) {
    int N = 1_000_000;
    AtomicInteger counter = new AtomicInteger();
    Runnable r = () -> counter.incrementAndGet();
    Application application = ApplicationManager.getApplication();
    application.invokeAndWait(r);
    Benchmark.newBenchmark(testInfo.getTestMethod().orElseThrow().getName().substring("test".length()), () -> {
      counter.set(0);
      UIUtil.invokeAndWaitIfNeeded(() -> LaterInvocator.enterModal(myWindow1));
      for (int i = 0; i < N; i++) {
        application.invokeLater(r);
      }
      assertEquals(0, counter.get());
      UIUtil.invokeAndWaitIfNeeded(() -> LaterInvocator.leaveModal(myWindow1));
      application.invokeAndWait(EmptyRunnable.getInstance());
      assertEquals(N, counter.get());
    }).runAsStressTest().start();
  }

  private JDialog myModalDialog;

  /**
   * A real {@link java.awt.Window} cannot be instantiated in a headless environment, and doing that in a field initializer
   * breaks the very discovery of this class (before {@link SkipInHeadlessEnvironment} has a chance to skip it),
   * so the dialog is created lazily.
   */
  private void initModalDialog() {
    if (myModalDialog == null) {
      myModalDialog = new JDialog((Dialog)null, true);
    }
  }

  @Test
  public void testModalityStateForNonDisplayedDialogGetsActualizedWhenItIsDisplayed() {
    initModalDialog();
    ApplicationManager.getApplication().invokeAndWait(() -> {
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
      ModalityState state = ModalityState.stateForComponent(myModalDialog);
      AtomicBoolean invoked = new AtomicBoolean();
      ApplicationManager.getApplication().invokeLater(() -> invoked.set(true), state);
      
      LaterInvocator.enterModal("some object");

      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
      assertFalse(invoked.get());
      
      LaterInvocator.enterModal(myModalDialog);

      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
      assertTrue(invoked.get());
    });
  }

  @Test
  public void testModalityStateWorksImmediately() {
    initModalDialog();
    ApplicationManager.getApplication().invokeAndWait(() -> {
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
      ModalityState state = ModalityState.stateForComponent(myModalDialog);
      AtomicBoolean invoked = new AtomicBoolean();
      ApplicationManager.getApplication().invokeLater(() -> invoked.set(true), state);
      
      UIUtil.dispatchAllInvocationEvents();
      assertTrue(invoked.get());
    });
  }

  @Test
  public void testInvokeLaterGoesIntoTransparentModality() {
    ApplicationManager.getApplication().invokeAndWait(() -> {
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
      AtomicBoolean invoked = new AtomicBoolean();
      ApplicationManager.getApplication().invokeLater(() -> invoked.set(true), ModalityState.nonModal());
      LaterInvocator.enterModal(myWindow1);

      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
      assertFalse(invoked.get());

      LaterInvocator.markTransparent(ModalityState.current());
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
      assertTrue(invoked.get());
    });
  }

  @Test
  public void testInvokeLaterGoesIntoModalityDeclaredTransparentBeforeEntering() {
    initModalDialog();
    ApplicationManager.getApplication().invokeAndWait(() -> {
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
      AtomicBoolean invoked = new AtomicBoolean();
      LaterInvocator.markTransparent(ModalityState.stateForComponent(myModalDialog));
      ApplicationManager.getApplication().invokeLater(() -> invoked.set(true), ModalityState.nonModal());
      LaterInvocator.enterModal(myModalDialog);
      UIUtil.dispatchAllInvocationEvents();
      assertTrue(invoked.get());
    });
  }

  @Test
  public void testInvokeAndWaitIsCancellable() {
    ApplicationManager.getApplication().invokeAndWait(() -> {
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
      AtomicBoolean executed = new AtomicBoolean();
      Runnable testRunnable = () -> {
        executed.set(true);
      };
      AtomicBoolean gotPCE = new AtomicBoolean();
      LaterInvocator.enterModal(myWindow1);
      var indicator = new EmptyProgressIndicator(ModalityState.nonModal());
      ApplicationManager.getApplication().executeOnPooledThread(() -> {
        ProgressManager.getInstance().runProcess(() -> {
          try {
            // this should schedule the runnable with NON_MODAL
            ApplicationManager.getApplication().invokeAndWait(testRunnable);
          }
          catch (ProcessCanceledException pce) {
            gotPCE.set(true);
            throw pce;
          }
        }, indicator);
      });
      LockSupport.parkNanos(50_000_000); // give chance to schedule testRunnable
      assertReferenced(LaterInvocator.class, testRunnable); // ensure testRunnable in the queue
      UIUtil.dispatchAllInvocationEvents();
      assertReferenced(LaterInvocator.class, testRunnable); // ensure testRunnable is still in the queue
      indicator.cancel();
      LockSupport.parkNanos(50_000_000); // give chance to loop and call checkCanceled
      assertFalse(executed.get());
      assertTrue(gotPCE.get());
      LeakHunter.checkLeak(LaterInvocator.class, testRunnable.getClass());
    });
  }
}