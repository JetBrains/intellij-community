// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.progress.impl;

import com.intellij.codeInsight.daemon.impl.DaemonProgressIndicator;
import com.intellij.concurrency.JobScheduler;
import com.intellij.concurrency.SensitiveProgressWrapper;
import com.intellij.ide.util.DelegatingProgressIndicator;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.application.impl.LaterInvocator;
import com.intellij.openapi.diagnostic.DefaultLogger;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.diagnostic.ProgressIndicatorDumper;
import com.intellij.openapi.progress.Cancellation;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressIndicatorProvider;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.progress.TaskInfo;
import com.intellij.openapi.progress.util.AbstractProgressIndicatorBase;
import com.intellij.openapi.progress.util.BackgroundTaskUtil;
import com.intellij.openapi.progress.util.ProgressIndicatorBase;
import com.intellij.openapi.progress.util.ProgressIndicatorUtils;
import com.intellij.openapi.progress.util.ProgressWindow;
import com.intellij.openapi.progress.util.ProgressWrapper;
import com.intellij.openapi.progress.util.ReadTask;
import com.intellij.openapi.progress.util.RelayUiToDelegateIndicator;
import com.intellij.openapi.progress.util.StandardProgressIndicatorBase;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.EmptyRunnable;
import com.intellij.openapi.wm.ex.ProgressIndicatorEx;
import com.intellij.testFramework.BombedProgressIndicator;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestLoggerFactory;
import com.intellij.testFramework.TestLoggerKt;
import com.intellij.testFramework.junit5.RegistryKey;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import com.intellij.util.Alarm;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ConcurrencyUtil;
import com.intellij.util.ThrowableRunnable;
import com.intellij.util.TestTimeOut;
import com.intellij.util.TimeoutUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.concurrency.Semaphore;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.UIUtil;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import org.assertj.core.util.VisibleForTesting;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class ProgressIndicatorTest {
  private static final Logger LOG = Logger.getInstance(ProgressIndicatorTest.class);
  private static final TestFixture<Project> projectFixture = projectFixture();

  @Test
  public void testCheckCanceledHasStackFrame() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressIndicator pib = new ProgressIndicatorBase();
      pib.cancel();
      try {
        pib.checkCanceled();
        fail("Please restore ProgressIndicatorBase.checkCanceled() check!");
      }
      catch(ProcessCanceledException ex) {
        boolean hasStackFrame = ex.getStackTrace().length != 0;
        assertTrue(hasStackFrame, "Should have stackframe");
      }
    });
  }

  @Test
  public void testProgressManagerCheckCanceledWorksRightAfterIndicatorBeenCanceled() {
    EdtTestUtil.runInEdtAndWait(() -> {
      for (int i=0; i<1000;i++) {
        final ProgressIndicatorBase indicator = new ProgressIndicatorBase();
        ProgressManager.getInstance().runProcess(() -> {
          ProgressManager.checkCanceled();
          // checkCanceled() must have caught just canceled indicator
          assertThrowsUnwrapped(ProcessCanceledException.class, () -> {
            indicator.cancel();
            ProgressManager.checkCanceled();
          });
        }, indicator);
      }
    });
  }

  private volatile long prevTime;
  private volatile long now;

  @Test
  public void testCheckCanceledGranularity(@TestDisposable Disposable disposable) {
    EdtTestUtil.runInEdtAndWait(() -> {
      prevTime = now = 0;
      final long warmupEnd = System.currentTimeMillis() + 1000;
      final LongArrayList times = new LongArrayList();
      final long end = warmupEnd + 1000;

      ApplicationManagerEx.getApplicationEx().runProcessWithProgressSynchronously(() -> {
        final Alarm alarm = new Alarm(Alarm.ThreadToUse.POOLED_THREAD, disposable);
        ProgressIndicatorEx indicator = (ProgressIndicatorEx)ProgressIndicatorProvider.getGlobalProgressIndicator();
        prevTime = System.currentTimeMillis();
        assert indicator != null;
        indicator.addStateDelegate(new ProgressIndicatorStub() {
          @Override
          public void checkCanceled() throws ProcessCanceledException {
            now = System.currentTimeMillis();
            if (now > warmupEnd) {
              int delta = (int)(now - prevTime);
              times.add(delta);
            }
            prevTime = now;
          }
        });
        while (System.currentTimeMillis() < end) {
          ProgressManager.checkCanceled();
        }
        alarm.cancelAllRequests();
      }, "", false, true, projectFixture.get(), null, "");
      long averageDelay = ArrayUtil.averageAmongMedians(times.toLongArray(), 5);
      LOG.debug("averageDelay = " + averageDelay);
      assertTrue(averageDelay < CoreProgressManager.CHECK_CANCELED_DELAY_MILLIS *3);
    });
  }

  @Test
  public void testProgressIndicatorUtilsScheduleWithWriteActionPriority() throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      final AtomicBoolean insideReadAction = new AtomicBoolean();
      final ProgressIndicatorBase indicator = new ProgressIndicatorBase();
      CompletableFuture<?> future = ProgressIndicatorUtils.scheduleWithWriteActionPriority(indicator, new ReadTask() {
        @Override
        public void computeInReadAction(@NotNull ProgressIndicator indicator) {
          insideReadAction.set(true);
          waitForPCE();
        }

        @Override
        public void onCanceled(@NotNull ProgressIndicator indicator) {
        }
      });
      UIUtil.dispatchAllInvocationEvents();
      //noinspection StatementWithEmptyBody
      while (!insideReadAction.get()) {

      }
      ApplicationManager.getApplication().runWriteAction(() -> assertTrue(indicator.isCanceled()));
      assertTrue(indicator.isCanceled());
      waitForCompleteInEDT(future);
    });
  }

  @Test
  public void testReadTaskCanceledShouldNotHappenAfterEdtContinuation() throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      for (int i = 0; i < 1000; i++) {
        final AtomicBoolean afterContinuation = new AtomicBoolean();
        final ProgressIndicatorBase indicator = new ProgressIndicatorBase();
        CompletableFuture<?> future = ProgressIndicatorUtils.scheduleWithWriteActionPriority(indicator, new ReadTask() {
          @Override
          public Continuation performInReadAction(@NotNull ProgressIndicator indicator) throws ProcessCanceledException {
            return new Continuation(() -> afterContinuation.set(true));
          }

          @Override
          public void onCanceled(@NotNull ProgressIndicator indicator) {
            assertFalse(afterContinuation.get());
          }
        });
        UIUtil.dispatchAllInvocationEvents();
        ApplicationManager.getApplication().runWriteAction(() -> {
          if (!afterContinuation.get()) {
            assertTrue(indicator.isCanceled());
          }
        });
        UIUtil.dispatchAllInvocationEvents();
        waitForCompleteInEDT(future);
      }
    });
  }

  private static void waitForCompleteInEDT(@NotNull CompletableFuture<?> future) throws InterruptedException, ExecutionException {
    while (true) {
      try {
        future.get(1, TimeUnit.MILLISECONDS);
        break;
      }
      catch (TimeoutException e) {
        UIUtil.dispatchAllInvocationEvents();
      }
    }
  }

  @Test
  public void testThereIsNoDelayBetweenIndicatorCancelAndProgressManagerCheckCanceled() throws Throwable {
    EdtTestUtil.runInEdtAndWait(() -> {
      for (int i=0; i<100;i++) {
        final ProgressIndicatorBase indicator = new ProgressIndicatorBase();
        int N = 10;
        Semaphore started = new Semaphore(N);
        Semaphore others = new Semaphore(1);
        List<Future<?>> threads = ContainerUtil.map(Collections.nCopies(N, ""),
            _ -> ApplicationManager.getApplication().executeOnPooledThread(() -> ProgressManager.getInstance().executeProcessUnderProgress(() -> {
              try {
                //checkCanceled() must know about canceled indicator even from different thread
                assertThrowsUnwrapped(ProcessCanceledException.class, () -> {
                  started.up();
                  others.waitFor();
                  indicator.cancel();
                  ProgressManager.checkCanceled();
                });
              }
              catch (Throwable e) {
                exception = e;
              }
            }, indicator)));
        started.waitFor();
        others.up();
        ConcurrencyUtil.getAll(threads);
      }
      if (exception != null) throw exception;
    });
  }

  private volatile boolean checkCanceledCalled;
  private volatile boolean taskCanceled;
  private volatile boolean taskSucceeded;
  private volatile Throwable exception;
  @Test
  public void testProgressManagerCheckCanceledDoesNotDelegateToProgressIndicatorIfThereAreNoCanceledIndicators() {
    EdtTestUtil.runInEdtAndWait(() -> {
      final long warmupEnd = System.currentTimeMillis() + 1000;
      checkCanceledCalled = false;
      final ProgressIndicatorBase myIndicator = new ProgressIndicatorBase();
      taskCanceled = taskSucceeded = false;
      exception = null;
      final long end = warmupEnd + 10000;
      Future<?> future = ((ProgressManagerImpl)ProgressManager.getInstance()).runProcessWithProgressAsynchronously(
        new Task.Backgroundable(projectFixture.get(), "Xxx") {
          @Override
          public void run(@NotNull ProgressIndicator indicator) {
            try {
              ApplicationManager.getApplication().assertIsNonDispatchThread();
              assertSame(indicator, myIndicator);
              while (System.currentTimeMillis() < end) {
                ProgressManager.checkCanceled();
              }
            }
            catch (ProcessCanceledException e) {
              exception = e;
              checkCanceledCalled = true;
              throw e;
            }
            catch (RuntimeException | Error e) {
              exception = e;
              throw e;
            }
          }

          @Override
          public void onCancel() {
            taskCanceled = true;
          }

          @Override
          public void onSuccess() {
            taskSucceeded = true;
          }
        }, myIndicator, null);

      ThreadingAssertions.assertEventDispatchThread();

      while (!future.isDone()) {
        if (System.currentTimeMillis() < warmupEnd) {
          assertFalse(checkCanceledCalled);
        }
        else {
          myIndicator.cancel();
        }
      }
      // invokeLater in runProcessWithProgressAsynchronously
      UIUtil.dispatchAllInvocationEvents();

      assertTrue(checkCanceledCalled);
      assertFalse(taskSucceeded);
      assertTrue(taskCanceled);
      assertTrue(exception instanceof ProcessCanceledException, String.valueOf(exception));
    });
  }

  private volatile boolean myFlag;
  @Test
  public void testPerverseIndicator() {
    EdtTestUtil.runInEdtAndWait(() -> {
      checkCanceledCalled = false;
      ProgressIndicator indicator = new ProgressIndicatorStub() {
        @Override
        public void checkCanceled() throws ProcessCanceledException {
          checkCanceledCalled = true;
          if (myFlag) throw new ProcessCanceledException();
        }
      };
      ensureCheckCanceledCalled(indicator);
    });
  }

  private void ensureCheckCanceledCalled(@NotNull ProgressIndicator indicator) {
    myFlag = false;
    JobScheduler.getScheduler().schedule(() -> myFlag = true, 100, TimeUnit.MILLISECONDS);
    TestTimeOut t = TestTimeOut.setTimeout(10, TimeUnit.SECONDS);
    assertThrowsUnwrapped(ProcessCanceledException.class, () ->
      ProgressManager.getInstance().executeProcessUnderProgress(() -> {
        while (!t.timedOut()) {
          ProgressManager.checkCanceled();
        }
      }, indicator));
    assertTrue(checkCanceledCalled);
  }

  @Test
  public void testExtremelyPerverseIndicatorWhichCancelMethodIsNoop() {
    EdtTestUtil.runInEdtAndWait(() -> {
      checkCanceledCalled = false;
      ProgressIndicator indicator = new ProgressIndicatorStub() {
        @Override
        public void checkCanceled() throws ProcessCanceledException {
          checkCanceledCalled = true;
          if (myFlag) throw new ProcessCanceledException();
        }

        @Override
        public void cancel() {
        }
      };
      ensureCheckCanceledCalled(indicator);
    });
  }

  @Test
  public void testNestedIndicatorsAreCanceledRight() {
    EdtTestUtil.runInEdtAndWait(() -> {
      checkCanceledCalled = false;
      ProgressManager.getInstance().executeProcessUnderProgress(() -> {
        assertFalse(CoreProgressManager.hasThreadUnderCanceledIndicator(Thread.currentThread()));
        ProgressIndicator indicator = ProgressIndicatorProvider.getGlobalProgressIndicator();
        assertTrue(indicator != null && !indicator.isCanceled());
        indicator.cancel();
        assertTrue(CoreProgressManager.hasThreadUnderCanceledIndicator(Thread.currentThread()));
        assertTrue(indicator.isCanceled());
        final ProgressIndicatorEx nested = new ProgressIndicatorBase();
        nested.addStateDelegate(new ProgressIndicatorStub() {
          @Override
          public void checkCanceled() throws ProcessCanceledException {
            checkCanceledCalled = true;
            throw new RuntimeException("must not call checkCanceled()");
          }
        });
        ProgressManager.getInstance().executeProcessUnderProgress(() -> {
          assertFalse(CoreProgressManager.hasThreadUnderCanceledIndicator(Thread.currentThread()));
          ProgressIndicator indicator2 = ProgressIndicatorProvider.getGlobalProgressIndicator();
          assertTrue(indicator2 != null && !indicator2.isCanceled());
          assertSame(indicator2, nested);
          ProgressManager.checkCanceled();
        }, nested);

        ProgressIndicator indicator3 = ProgressIndicatorProvider.getGlobalProgressIndicator();
        assertSame(indicator, indicator3);

        assertTrue(CoreProgressManager.hasThreadUnderCanceledIndicator(Thread.currentThread()));
      }, new EmptyProgressIndicator());
      assertFalse(checkCanceledCalled);
    });
  }

  @Test
  public void testProgressStateDumpNamesAnUnobservableCancellation() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressIndicator outer = new ProgressIndicatorBase();
      ProgressIndicator nested = new ProgressIndicatorBase();
      ProgressManager.getInstance().executeProcessUnderProgress(() -> {
        outer.cancel();
        assertTrue(CoreProgressManager.hasThreadUnderCanceledIndicator(Thread.currentThread()));
        String marked = ProgressIndicatorDumper.INSTANCE.dumpProgressIndicatorState();
        assertTrue(marked.contains("ProgressManager.checkCanceled behavior: INDICATOR_PLUS_HOOKS"), marked);
        assertTrue(marked.contains("checkCanceled can throw here: true"), marked);

        // Under a nested, unrelated indicator the thread still owns the canceled outer one, and nothing marks
        // it. That is the state the freeze reports of IJPL-238885 show.
        ProgressManager.getInstance().executeProcessUnderProgress(() -> {
          assertFalse(CoreProgressManager.hasThreadUnderCanceledIndicator(Thread.currentThread()));
          String unobserved = ProgressIndicatorDumper.INSTANCE.dumpProgressIndicatorState();
          assertTrue(unobserved.contains(CoreProgressManager.CANCELLATION_UNOBSERVED_MARKER), unobserved);
        }, nested);
      }, outer);
    });
  }

  @Test
  public void testWrappedIndicatorsAreSortedRight() {
    EdtTestUtil.runInEdtAndWait(() -> {
      EmptyProgressIndicator indicator1 = new EmptyProgressIndicator();
      DelegatingProgressIndicator indicator2 = new DelegatingProgressIndicator(indicator1);
      final DelegatingProgressIndicator indicator3 = new DelegatingProgressIndicator(indicator2);
      ProgressManager.getInstance().executeProcessUnderProgress(() -> {
        ProgressIndicator current = ProgressIndicatorProvider.getGlobalProgressIndicator();
        assertSame(indicator3, current);
      }, indicator3);
      assertFalse(checkCanceledCalled);
    });
  }

  @PerformanceUnitTest
  @Test
  public void testProgressPerformance() {
    EdtTestUtil.runInEdtAndWait(() -> {
      Benchmark.newBenchmark("executeProcessUnderProgress", () -> {
        EmptyProgressIndicator indicator = new EmptyProgressIndicator();
        for (int i=0;i<100000;i++) {
          ProgressManager.getInstance().executeProcessUnderProgress(EmptyRunnable.getInstance(), indicator);
        }
      }).runAsStressTest().start(ProgressIndicatorTest.class.getName() + ".testProgressPerformance - executeProcessUnderProgress");
    });
  }

  @Test
  public void testWrapperIndicatorGotCanceledTooWhenInnerIndicatorHas() {
    EdtTestUtil.runInEdtAndWait(() -> {
      final ProgressIndicator progress = new ProgressIndicatorBase(){
        @Override
        protected boolean isCancelable() {
          return true;
        }
      };
      assertThrowsUnwrapped(ProcessCanceledException.class, () ->
        ProgressManager.getInstance().executeProcessUnderProgress(() -> {
          assertFalse(CoreProgressManager.hasThreadUnderCanceledIndicator(Thread.currentThread()));
          assertFalse(progress.isCanceled());
          progress.cancel();
          assertTrue(CoreProgressManager.hasThreadUnderCanceledIndicator(Thread.currentThread()));
          assertTrue(progress.isCanceled());
          waitForPCE();
        }, ProgressWrapper.wrap(progress))
      );
    });
  }

  @Test
  public void testCheckCanceledAfterWrappedIndicatorIsCanceledAndBaseIndicatorIsNotCanceled() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressIndicator base = new EmptyProgressIndicator();
      ProgressIndicator wrapper = new SensitiveProgressWrapper(base);

      wrapper.cancel();
      assertTrue(wrapper.isCanceled());
      assertFalse(base.isCanceled());

      assertThrowsUnwrapped(ProcessCanceledException.class, () ->
        ProgressManager.getInstance().executeProcessUnderProgress(() -> {
          assertTrue(wrapper.isCanceled());

          ProgressManager.checkCanceled(); // this is the main check
        }, wrapper));
    });
  }

  private static void waitForPCE() {
    //noinspection InfiniteLoopStatement
    while (true) {
      ProgressManager.checkCanceled();
    }
  }

  @Test
  public void testSOEUnderExtremelyNestedWrappedIndicator() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressIndicator indicator = new DaemonProgressIndicator();
      for (int i=0;i<10000;i++) {
        indicator = new SensitiveProgressWrapper(indicator);
      }
      ProgressManager.getInstance().executeProcessUnderProgress(() -> {
        ProgressIndicator progressIndicator = ProgressIndicatorProvider.getGlobalProgressIndicator();
        assertTrue(progressIndicator instanceof SensitiveProgressWrapper);
        progressIndicator.checkCanceled();
        progressIndicator.isCanceled();
      }, indicator);
    });
  }

  @Test
  public void testBombedIndicator() {
    EdtTestUtil.runInEdtAndWait(() -> {
      final int count = 10;
      new BombedProgressIndicator(count).runBombed(() -> {
        for (int i = 0; i < count * 2; i++) {
          TimeoutUtil.sleep(10);
          try {
            ProgressManager.checkCanceled();
            if (i >= count) {
              assertThrowsUnwrapped(ProcessCanceledException.class, () -> ProgressManager.checkCanceled());
            }
          }
          catch (ProcessCanceledException e) {
            if (i < count) {
              fail("Too early PCE");
            }
          }
        }
      });
    });
  }

  private static class ProgressIndicatorStub implements ProgressIndicatorEx {
    private volatile boolean myCanceled;

    @Override
    public void addStateDelegate(@NotNull ProgressIndicatorEx delegate) {
      throw new RuntimeException();
    }

    @Override
    public void finish(@NotNull TaskInfo task) {
    }

    @Override
    public boolean isFinished(@NotNull TaskInfo task) {
      throw new RuntimeException();
    }

    @Override
    public boolean wasStarted() {
      throw new RuntimeException();
    }

    @Override
    public void processFinish() {
      throw new RuntimeException();
    }

    @Override
    public void initStateFrom(@NotNull ProgressIndicator indicator) {
    }

    @Override
    public void start() {

    }

    @Override
    public void stop() {

    }

    @Override
    public void setText(String text) {
      throw new RuntimeException();
    }

    @Override
    public String getText() {
      throw new RuntimeException();
    }

    @Override
    public String getText2() {
      throw new RuntimeException();
    }

    @Override
    public void setText2(String text) {
      throw new RuntimeException();
    }

    @Override
    public double getFraction() {
      throw new RuntimeException();
    }

    @Override
    public void setFraction(double fraction) {
      throw new RuntimeException();
    }

    @Override
    public void pushState() {
      throw new RuntimeException();
    }

    @Override
    public void popState() {
      throw new RuntimeException();
    }

    @Override
    public void startNonCancelableSection() {
      throw new RuntimeException();
    }

    @Override
    public void finishNonCancelableSection() {
      throw new RuntimeException();
    }

    @Override
    public boolean isModal() {
      return false;
    }

    @NotNull
    @Override
    public ModalityState getModalityState() {
      throw new RuntimeException();
    }

    @Override
    public void setModalityProgress(ProgressIndicator modalityProgress) {
      throw new RuntimeException();
    }

    @Override
    public boolean isIndeterminate() {
      throw new RuntimeException();
    }

    @Override
    public void setIndeterminate(boolean indeterminate) {
      throw new RuntimeException();
    }

    @Override
    public boolean isPopupWasShown() {
      throw new RuntimeException();
    }

    @Override
    public boolean isShowing() {
      throw new RuntimeException();
    }

    @Override
    public boolean isRunning() {
      return true;
    }

    @Override
    public void cancel() {
      myCanceled = true;
      ProgressManager.canceled(this);
    }

    @Override
    public boolean isCanceled() {
      return myCanceled;
    }

    @Override
    public void checkCanceled() throws ProcessCanceledException {
       if (myCanceled) throw new ProcessCanceledException();
    }
  }

  @Test
  public void testDefaultModalityWithNestedProgress() {
    EdtTestUtil.runInEdtAndWait(() -> {
      assertEquals(ModalityState.nonModal(), ModalityState.defaultModalityState());
      ProgressManager.getInstance().run(new Task.Modal(projectFixture.get(), "", false) {
        @Override
        public void run(@NotNull ProgressIndicator indicator) {
          try {
            assertFalse(ModalityState.nonModal().equals(ModalityState.defaultModalityState()));
            assertEquals(ProgressManager.getInstance().getProgressIndicator().getModalityState(), ModalityState.defaultModalityState());
            ProgressManager.getInstance().runProcess(() -> {
              assertSame(indicator.getModalityState(), ModalityState.defaultModalityState());
              assertInvokeAndWaitWorks();
            }, new ProgressIndicatorBase());
          }
          catch (Throwable e) {
            throw new RuntimeException(e); // ProgressManager doesn't handle errors
          }
        }
      });
    });
  }

  @Test
  public void testProgressWrapperModality() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressManager.getInstance().run(new Task.Modal(projectFixture.get(), "", false) {
        @Override
        public void run(@NotNull ProgressIndicator indicator) {
          try {
            Future<?> future = ApplicationManager.getApplication().executeOnPooledThread(
              () -> ProgressManager.getInstance().runProcess(
                ProgressIndicatorTest::assertInvokeAndWaitWorks,
                ProgressWrapper.wrap(indicator)));
            future.get(2000, TimeUnit.MILLISECONDS);
          }
          catch (Throwable e) {
            throw new RuntimeException(e); // ProgressManager doesn't handle errors
          }
        }
      });
    });
  }

  private static void assertInvokeAndWaitWorks() {
    Semaphore semaphore = new Semaphore();
    semaphore.down();
    ApplicationManager.getApplication().invokeLater(semaphore::up);
    assertTrue(semaphore.waitFor(1000), "invokeAndWait would deadlock");
  }

  @Test
  public void testNonCancelableSectionDetectedCorrectly() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressManager progressManager = ProgressManager.getInstance();
      assertFalse(progressManager.isInNonCancelableSection());
      progressManager.run(new Task.Modal(projectFixture.get(), "", false) {
        @Override
        public void run(@NotNull ProgressIndicator indicator) {
          assertFalse(indicator instanceof NonCancelableIndicator);
          assertFalse(progressManager.isInNonCancelableSection());
          progressManager.executeNonCancelableSection(() -> {
            assertTrue(progressManager.getProgressIndicator() instanceof NonCancelableIndicator);
            assertTrue(progressManager.isInNonCancelableSection());

            progressManager.executeProcessUnderProgress(() -> {
              assertFalse(progressManager.getProgressIndicator() instanceof NonCancelableIndicator);
              assertTrue(progressManager.isInNonCancelableSection());
            }, new DaemonProgressIndicator());

            assertTrue(progressManager.isInNonCancelableSection());
          });

          assertFalse(progressManager.isInNonCancelableSection());
        }
      });
      assertFalse(progressManager.isInNonCancelableSection());
    });
  }

  @Test
  public void testProgressIndicatorUtilsScheduleWithWriteActionPriorityMustRemoveListenerBeforeContinuationStartsExecutingInEDT() {
    EdtTestUtil.runInEdtAndWait(() -> {
      final AtomicBoolean canceled = new AtomicBoolean();
      final ProgressIndicatorBase indicator = new ProgressIndicatorBase();
      AtomicReference<CompletableFuture<?>> future = new AtomicReference<>();
      future.set(ProgressIndicatorUtils.scheduleWithWriteActionPriority(indicator, new ReadTask() {
        @Override
        public Continuation performInReadAction(@NotNull ProgressIndicator indicator) throws ProcessCanceledException {
          return new Continuation(() -> {
            assertFalse(future.get().isDone());
            WriteAction.run(() -> {
            });  // when I start write action from the continuation, the read task must not cancel
          });
        }

        @Override
        public void onCanceled(@NotNull ProgressIndicator indicator) {
          canceled.set(true);
          fail("onCanceled must not be called");
        }
      }));
      while (!future.get().isDone()) {
        UIUtil.dispatchAllInvocationEvents();
      }
      assertFalse(canceled.get());
    });
  }

  @Test
  public void testProgressRestoresModalityOnPumpingException(@TestDisposable Disposable disposable) throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      DefaultLogger.disableStderrDumping(disposable);
      TestLoggerKt.rethrowLoggedErrorsIn(() -> {
        String msg = "expected message";
        try {
          assertThrowsUnwrapped(AssertionError.class, () ->
            ProgressManager.getInstance().run(new Task.Modal(projectFixture.get(), "Title", true) {
              @Override
              public void run(@NotNull ProgressIndicator indicator) {
                ApplicationManager.getApplication().invokeLater(() -> {
                  throw new AssertionError(msg);
                });

                // ensure previous runnable is executed during progress, not after it
                ApplicationManager.getApplication().invokeAndWait(EmptyRunnable.getInstance());
              }
            }));
          assertSame(ModalityState.nonModal(), ModalityState.current());
        }
        finally {
          LaterInvocator.leaveAllModals();
        }
      });
    });
  }

  @Test
  public void test_runUnderDisposeAwareIndicator_DoesNotHang_ByCancelThreadProgress(@TestDisposable Disposable disposable) {
    EdtTestUtil.runInEdtAndWait(() -> {
      final EmptyProgressIndicator threadIndicator = new EmptyProgressIndicator(ModalityState.defaultModalityState());
      ProgressIndicatorUtils.awaitWithCheckCanceled(
        ApplicationManager.getApplication().executeOnPooledThread(
          () -> ProgressManager.getInstance().executeProcessUnderProgress(
            () -> BackgroundTaskUtil.runUnderDisposeAwareIndicator(
              disposable,
              () -> {
                threadIndicator.cancel();
                ProgressManager.checkCanceled();
                fail("must be canceled before this point");
              }),
            threadIndicator
          )
        ));
    });
  }

  @Test
  public void test_runInReadActionWithWriteActionPriority_DoesNotHang() {
    EdtTestUtil.runInEdtAndWait(() -> {
      AtomicBoolean finished = new AtomicBoolean();
      Runnable action = () -> {
        TestTimeOut t = TestTimeOut.setTimeout(10, TimeUnit.SECONDS);
        while (!finished.get()) {
          ProgressManager.checkCanceled();
          if (t.timedOut()) {
            finished.set(true);
            throw new AssertionError("Too long without cancellation");
          }
        }
      };

      List<Future<?>> futures = new ArrayList<>();
      for (int i = 0; i < 3; i++) {
        futures.add(ApplicationManager.getApplication().executeOnPooledThread(() -> {
          while (!finished.get()) {
            ProgressIndicatorUtils.runInReadActionWithWriteActionPriority(action);
          }
        }));
        futures.add(ApplicationManager.getApplication().executeOnPooledThread(() -> {
          ProgressIndicatorBase reusableProgress = new ProgressIndicatorBase(true);
          while (!finished.get()) {
            ProgressIndicatorUtils.runInReadActionWithWriteActionPriority(action, reusableProgress);
          }
        }));
        futures.add(ReadAction.nonBlocking(action).submit(AppExecutorUtil.getAppExecutorService()));
      }

      for (int i = 0; i < 10_000 && !finished.get(); i++) {
        UIUtil.dispatchAllInvocationEvents();
        WriteAction.run(() -> {});
      }
      finished.set(true);

      waitForFutures(futures);
    });
  }

  private static void waitForFutures(List<? extends Future<?>> futures) {
    for (Future<?> future : futures) {
      PlatformTestUtil.waitForFuture(future, 10_000);
    }
  }

  @Test
  public void testDuringProgressManagerExecuteNonCancelableSectionTheIndicatorIsCancelableShouldReturnFalse() {
    EdtTestUtil.runInEdtAndWait(() -> {
      MyAbstractProgressIndicator progress = new MyAbstractProgressIndicator();
      ProgressManager.getInstance().executeProcessUnderProgress(() -> {
        assertFalse(progress.isCanceled());
        assertTrue(progress.isCancelable());
        try {
          ProgressManager.getInstance().executeNonCancelableSection(()->{
            assertFalse(progress.isCancelable());
            progress.cancel();
            assertTrue(progress.isCanceled());
            progress.checkCanceled();
          });
        }
        catch (ProcessCanceledException e) {
          e.printStackTrace();
          fail("must not throw");
        }

        assertThrowsUnwrapped(ProcessCanceledException.class, () -> progress.checkCanceled());
      }, progress);
    });
  }

  @Test
  public void testWithTimeout() {
    EdtTestUtil.runInEdtAndWait(() -> {
      assertEquals("a", ProgressIndicatorUtils.withTimeout(1_000_000_000, () -> "a"));

      assertNull(ProgressIndicatorUtils.withTimeout(1, () -> {
        TimeoutUtil.sleep(50);
        ProgressManager.checkCanceled();
        return "a";
      }));

      assertThrowsUnwrapped(ProcessCanceledException.class, () -> ProgressIndicatorUtils.withTimeout(1, () -> {
        throw new ProcessCanceledException();
      }));

      ProgressIndicatorBase outer = new ProgressIndicatorBase();
      ProgressManager.getInstance().runProcess(() -> assertThrowsUnwrapped(ProcessCanceledException.class, () ->
        ProgressIndicatorUtils.withTimeout(1, () -> {
          outer.cancel();
          ProgressManager.checkCanceled();
          return null;
        })
      ), outer);
    });
  }

  private static class MyAbstractProgressIndicator extends AbstractProgressIndicatorBase {
    @VisibleForTesting
    @Override
    public boolean isCancelable() {
      return super.isCancelable();
    }
  }

  @Test
  public void testEmptyIndicatorMustConformToAtLeastSomeSimpleLifecycleConstrains() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressIndicator indicator = new EmptyProgressIndicator();
      for (int i = 0; i < 2; i++) {
        assertThrowsUnwrapped(IllegalStateException.class, indicator::stop);
        indicator.start();
        assertThrowsUnwrapped(IllegalStateException.class, indicator::start);
        indicator.stop();
        assertThrowsUnwrapped(IllegalStateException.class, indicator::stop);
      }
    });
  }

  @Test
  public void testProgressIndicatorsAttachToStartedProgress() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressIndicatorEx progressIndicator = new ProgressIndicatorBase();
      progressIndicator.start();
      progressIndicator.setText("Progress 0/2");

      // attach
      ProgressIndicatorEx progressIndicatorWatcher1 = new ProgressIndicatorBase();
      ProgressIndicatorEx progressIndicatorGroup = new ProgressIndicatorBase();
      progressIndicatorGroup.addStateDelegate(progressIndicatorWatcher1);

      progressIndicator.addStateDelegate(progressIndicatorGroup);

      assertEquals(progressIndicator.getText(), progressIndicatorGroup.getText());
      assertEquals(progressIndicator.getText(), progressIndicatorWatcher1.getText());

      progressIndicator.setText("Progress 1/2");

      // attach
      ProgressIndicatorEx progressIndicatorWatcher2 = new ProgressIndicatorBase();
      progressIndicatorGroup.addStateDelegate(progressIndicatorWatcher2);

      assertEquals(progressIndicator.getText(), progressIndicatorGroup.getText());
      assertEquals(progressIndicator.getText(), progressIndicatorWatcher1.getText());
      assertEquals(progressIndicator.getText(), progressIndicatorWatcher2.getText());

      progressIndicator.setText("Progress 2/2");
      progressIndicator.stop();

      assertEquals(progressIndicator.getText(), progressIndicatorGroup.getText());
      assertEquals(progressIndicator.getText(), progressIndicatorWatcher1.getText());
      assertEquals(progressIndicator.getText(), progressIndicatorWatcher2.getText());
    });
  }

  @Test
  public void testProgressWrapperDoesWrapWrappers() {
    EdtTestUtil.runInEdtAndWait(() -> {
      EmptyProgressIndicator indicator = new EmptyProgressIndicator();
      ProgressWrapper wrapper = ProgressWrapper.wrap(indicator);
      assertNotNull(wrapper);
      ProgressWrapper wrapper2 = ProgressWrapper.wrap(wrapper);
      assertNotSame(wrapper2, wrapper);
      assertSame(wrapper, wrapper2.getOriginalProgressIndicator());
    });
  }

  @Test
  public void testRelayUiToDelegateIndicatorMustNotPassChangeStateToDelegate() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressIndicatorEx ui = new ProgressIndicatorBase();
      ProgressIndicatorEx indicator = new ProgressIndicatorBase();
      indicator.pushState();
      indicator.addStateDelegate(new RelayUiToDelegateIndicator(ui));
      indicator.popState(); // should not cause NPE
    });
  }

  @Test
  public void testPushStateMustStoreIndeterminateFlag() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressIndicatorEx indicator = new ProgressIndicatorBase();
      indicator.setIndeterminate(true);
      indicator.pushState();
      indicator.setIndeterminate(false);
      assertFalse(indicator.isIndeterminate());
      indicator.popState();
      assertTrue(indicator.isIndeterminate());
    });
  }

  @Test
  public void testRelayUiToDelegateIndicatorMustBeReusable() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressIndicatorEx ui = new ProgressIndicatorBase();
      RelayUiToDelegateIndicator relay = new RelayUiToDelegateIndicator(ui);
      ProgressIndicatorBase indicator = new ProgressIndicatorBase(true);
      indicator.addStateDelegate(relay);
      indicator.start();
      indicator.cancel();
      indicator.stop();
      indicator.start();
      indicator.cancel();
      indicator.removeStateDelegate(relay);
    });
  }

  @Test
  public void testRelayUiToDelegate() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressIndicatorEx ui = new ProgressIndicatorBase();
      ProgressIndicatorEx indicator = new ProgressIndicatorBase();

      indicator.addStateDelegate(new RelayUiToDelegateIndicator(ui));

      assertNull(ui.getText());
      indicator.setText("A");
      assertEquals("A", ui.getText());
      assertNull(ui.getText2());
      indicator.setText2("B");
      assertEquals("B", ui.getText2());
      assertEquals(0.0, ui.getFraction());
      indicator.setIndeterminate(false);
      indicator.setFraction(1);
      assertEquals(1.0, ui.getFraction());

      assertThrowsUnwrapped(IllegalStateException.class, () -> new RelayUiToDelegateIndicator(ui).addStateDelegate(new ProgressIndicatorBase()));
    });
  }

  @Test
  public void testRunProcessWithIndicatorAlreadyUsedInTheThisThreadMustBeWarned(@TestDisposable Disposable disposable) throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      DefaultLogger.disableStderrDumping(disposable);
      TestLoggerKt.rethrowLoggedErrorsIn(() -> {
        ProgressIndicatorEx p = new ProgressIndicatorBase();
        ProgressManager.getInstance().executeProcessUnderProgress(() -> {
          boolean allowed = true;
          try {
            ProgressManager.getInstance().runProcess(() -> {
            }, p);
          }
          catch (Throwable ignored) {
            allowed = false;
          }
          assertFalse(allowed, "pm.runProcess() with the progress already used in the other thread must be prohibited");
        }, p);
      });
    });
  }

  @Test
  public void testRunProcessWithIndicatorAlreadyUsedInTheOtherThreadMustBeWarned(@TestDisposable Disposable disposable) throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      DefaultLogger.disableStderrDumping(disposable);
      TestLoggerKt.rethrowLoggedErrorsIn(() -> {
        ProgressIndicatorEx p = new ProgressIndicatorBase();
        CountDownLatch run = new CountDownLatch(1);
        CountDownLatch exit = new CountDownLatch(1);
        Future<?> future = ApplicationManager.getApplication().executeOnPooledThread(() -> ProgressManager.getInstance().runProcess(() -> {
          try {
            run.countDown();
            exit.await();
          }
          catch (InterruptedException e) {
            throw new RuntimeException(e);
          }
        }, p));
        run.await();
        boolean allowed = true;
        try {
          ProgressManager.getInstance().runProcess(() -> { }, p);
        }
        catch (Throwable ignored) {
          allowed = false;
        }
        finally {
          exit.countDown();
          future.get();
        }
        assertFalse(allowed, "pm.runProcess() with the progress already used in the other thread must be prohibited");
      });
    });
  }

  @Test
  public void testRelayUiToDelegateIndicatorCopiesEverything() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressIndicatorBase ui = new ProgressIndicatorBase();
      ProgressIndicatorBase indicator = new ProgressIndicatorBase();
      indicator.setIndeterminate(false);
      indicator.setFraction(0.3141519);
      indicator.setText("0.3141519");
      indicator.setText2("2.3141519");
      indicator.addStateDelegate(new RelayUiToDelegateIndicator(ui));
      //make sure state is replicated correctly
      assertFalse(ui.isIndeterminate());
      assertEquals(0.3141519, ui.getFraction());
      assertEquals("0.3141519", ui.getText());
      assertEquals("2.3141519", ui.getText2());
    });
  }

  @Test
  public void testMessagePumpingInProgressWindow_startBlockingMustNotStopWhenSomeOneStoppedIndicator() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressManager.getInstance().run(new Task.Modal(null, "", true) {
        @Override
        public void run(@NotNull ProgressIndicator indicator) {
          indicator.stop();
          // this makes ProgressWindows#isRunning() false, thus it stops messages processing
          // to make it fail more predictably
          TimeoutUtil.sleep(50);

          // deadlocks, because ProgressWindow is no longer processing the message pump
          ApplicationManager.getApplication().invokeAndWait(() -> {
          });
        }
      });
    });
  }

  @Test
  public void testMessagePumpingInProgressWindow_startBlockingMustNotStopWhenSomeOneDoesWeirdDelegateTricksWithIndicator() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressManager.getInstance().run(new Task.Modal(null, "", true) {
        @Override
        public void run(@NotNull ProgressIndicator indicator) {
          new ProgressIndicatorBase().addStateDelegate((ProgressIndicatorEx)indicator);
          // this makes ProgressWindows#isRunning() false, thus it stops messages processing
          // to make it fail more predictably
          TimeoutUtil.sleep(50);

          // deadlocks, because ProgressWindow is no longer processing the message pump
          ApplicationManager.getApplication().invokeAndWait(() -> {
          });
        }
      });
    });
  }

  @Test
  public void testTaskWithResultMustBeAbleToComputeException() throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      Exception result = ProgressManager.getInstance().run(new Task.WithResult<Exception, Exception>(null, "", true) {
        @Override
        protected Exception compute(@NotNull ProgressIndicator indicator) {
          return new Exception("result");
        }
      });
      assertEquals("result", result.getMessage());
    });
  }

  @Test
  public void testInvalidStateActionsMustLeadToExceptions(@TestDisposable Disposable disposable) throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      DefaultLogger.disableStderrDumping(disposable);
      TestLoggerKt.rethrowLoggedErrorsIn(() -> {
        ProgressIndicator indicator = new ProgressIndicatorBase(false);
        indicator.start();
        assertThrowsUnwrapped(Exception.class, () -> indicator.start());
        indicator.cancel();
        indicator.stop();
        assertThrowsUnwrapped(Exception.class, () -> indicator.start());

        assertThrowsUnwrapped(Exception.class, () -> new ProgressIndicatorBase().stop());
      });
    });
  }

  @Test
  public void testComplexCheckCanceledHookDoesntInterfereWithReadLockAcquire(@TestDisposable Disposable disposable) throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      AtomicBoolean futureEntered = new AtomicBoolean();
      AtomicBoolean futureExited = new AtomicBoolean();
      AtomicBoolean readActionCompleted = new AtomicBoolean();
      CoreProgressManager.CheckCanceledHook hook = _ -> {
        doReadAction(); // in case this hook gets called during read action, it will eventually SOE
        return false;
      };
      ((ProgressManagerImpl)ProgressManager.getInstance()).addCheckCanceledHook(hook);
      Disposer.register(disposable, ()->((ProgressManagerImpl)ProgressManager.getInstance()).removeCheckCanceledHook(hook));

      DefaultLogger.disableStderrDumping(disposable);
      ProgressIndicator indicator = new ProgressIndicatorBase(false);
      indicator.start();

      ThreadingAssertions.assertEventDispatchThread();

      AtomicReference<Future<?>> future = new AtomicReference<>();
      doReadAction();

      WriteAction.run(() -> {
        future.set(ApplicationManager.getApplication().executeOnPooledThread(() ->
           ProgressManager.getInstance().runProcess(() -> {
             futureEntered.set(true);
             doReadAction();
             readActionCompleted.set(true);
             futureExited.set(true);
           }, indicator)
        ));
        while (!futureEntered.get()) {
          // wait until hook is called and finish write action
        }
        TimeoutUtil.sleep(10_000); // ensure to be inside read action by now
      });
      while (!futureExited.get()) {

      }
      future.get().get();
      assertTrue(readActionCompleted.get());
    });
  }

  // extracted to separate method to avoid re-compilation on hot path taking unpredictable time, blowing timeouts
  private static void doReadAction() {
    ReadAction.run(() -> {
      //
    });
  }

  @Test
  public void testStopAlreadyStoppedIndicatorMustThrow(@TestDisposable Disposable disposable) throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      DefaultLogger.disableStderrDumping(disposable);
      TestLoggerKt.rethrowLoggedErrorsIn(() -> {
        assertThrowsUnwrapped(IllegalStateException.class, () -> new StandardProgressIndicatorBase().stop());

        ProgressIndicator indicator = new StandardProgressIndicatorBase();
        indicator.start();
        indicator.stop();
        assertThrowsUnwrapped(IllegalStateException.class, () -> indicator.stop());
      });
    });
  }

  @Test
  public void testStartAlreadyRunningIndicatorMustThrow(@TestDisposable Disposable disposable) throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      DefaultLogger.disableStderrDumping(disposable);
      TestLoggerKt.rethrowLoggedErrorsIn(() -> {
        assertThrowsUnwrapped(IllegalStateException.class, () -> {
          ProgressIndicator indicator = new StandardProgressIndicatorBase();
          assertFalse(indicator.isRunning());
          indicator.start();
          assertTrue(indicator.isRunning());
          indicator.start();
        });

        assertThrowsUnwrapped(IllegalStateException.class, () -> {
          ProgressIndicator indicator = new StandardProgressIndicatorBase();
          assertFalse(indicator.isRunning());
          indicator.start();
          assertTrue(indicator.isRunning());
          indicator.cancel();
          indicator.start();
        });

        ProgressIndicator indicator = new AbstractProgressIndicatorBase() {
          @Override
          protected boolean isReuseable() {
            return true;
          }
        };
        indicator.start();
        assertTrue(indicator.isRunning());
        indicator.stop();
        assertFalse(indicator.isRunning());
        indicator.start();
        assertTrue(indicator.isRunning());
      });
    });
  }

  @Test
  public void testCheckCancelledEvenWithPCEDisabledDoesntThrowInNonCancellableSection() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressIndicator indicator = new EmptyProgressIndicator();
      ProgressManager.getInstance().runProcess(() -> {
        ProgressIndicatorUtils.checkCancelledEvenWithPCEDisabled(indicator);
        indicator.cancel();
        assertThrowsUnwrapped(ProcessCanceledException.class, () -> ProgressIndicatorUtils.checkCancelledEvenWithPCEDisabled(indicator));
        Cancellation.computeInNonCancelableSection(() -> {
          ProgressIndicatorUtils.checkCancelledEvenWithPCEDisabled(indicator);
          return null;
        });
        assertThrowsUnwrapped(ProcessCanceledException.class, () -> ProgressIndicatorUtils.checkCancelledEvenWithPCEDisabled(indicator));
        ProgressManager.getInstance().executeNonCancelableSection(() -> {
          ProgressIndicatorUtils.checkCancelledEvenWithPCEDisabled(indicator);
        });
        assertThrowsUnwrapped(ProcessCanceledException.class, () -> ProgressIndicatorUtils.checkCancelledEvenWithPCEDisabled(indicator));
      }, indicator);
    });
  }

  @Test
  @RegistryKey(key = "ide.rich.cancellation.traces", value = "true")
  public void testEmptyProgressIndicatorPointsToTheCauseOfCancellation() {
    EdtTestUtil.runInEdtAndWait(() -> {
      EmptyProgressIndicator indicator = new EmptyProgressIndicator();
      notableStacktrace(indicator);
      try {
        indicator.checkCanceled();
        fail("Must throw");
      }
      catch (ProcessCanceledException e) {
        StringWriter sw = new StringWriter();
        e.printStackTrace(new PrintWriter(sw));
        assertTrue(sw.toString().contains("notableStacktrace"));
      }
    });
  }

  public void notableStacktrace(ProgressIndicator indicator) {
    indicator.cancel();
  }

  @Test
  public void testPushPopStateMustSaveProgressWindowTitle() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressWindow window = new ProgressWindow(false, projectFixture.get());
      window.setTitle("myTitle");
      window.setIndeterminate(false);
      window.setFraction(1);
      window.setText("text0");
      window.setText2("2text0");
      assertEquals("myTitle", window.getTitle());
      assertEquals("text0", window.getText());
      assertEquals("2text0", window.getText2());
      assertEquals(1.0, window.getFraction());
      window.pushState();
      window.setTitle("myTitle2");
      window.setFraction(0);
      window.setText("text1");
      window.setText2("2text1");
      assertEquals("myTitle2", window.getTitle());
      assertEquals("text1", window.getText());
      assertEquals("2text1", window.getText2());
      assertEquals(0.0, window.getFraction());
      window.popState();
      assertEquals("myTitle", window.getTitle());
      assertEquals("text0", window.getText());
      assertEquals("2text0", window.getText2());
      assertEquals(1.0, window.getFraction());
    });
  }

  /**
   * Checks that the code throws the exception. A logged error that wraps the exception counts too.
   */
  private static void assertThrowsUnwrapped(@NotNull Class<? extends Throwable> exceptionClass, @NotNull ThrowableRunnable<?> runnable) {
    Throwable cause = null;
    try {
      runnable.run();
    }
    catch (Throwable e) {
      cause = e;
      while (cause instanceof TestLoggerFactory.TestLoggerAssertionError && cause.getCause() != null) {
        cause = cause.getCause();
      }
    }
    if (cause == null) {
      fail("'" + exceptionClass.getName() + "' must have been thrown, but the computation completed successfully instead");
    }
    if (!exceptionClass.isInstance(cause)) {
      throw new AssertionError("Expected instance of: " + exceptionClass + " actual: " + cause.getClass(), cause);
    }
  }
}
