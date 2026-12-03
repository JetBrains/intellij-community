// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.impl;

import com.intellij.concurrency.Job;
import com.intellij.concurrency.JobLauncher;
import com.intellij.concurrency.JobLauncherImpl;
import com.intellij.concurrency.JobSchedulerImpl;
import com.intellij.concurrency.ThreadContext;
import com.intellij.diagnostic.ThreadDumper;
import com.intellij.idea.IJIgnore;
import com.intellij.mock.MockApplication;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationListener;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.TransactionGuard;
import com.intellij.openapi.application.TransactionGuardImpl;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.ex.ApplicationEx;
import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.application.ex.ApplicationUtil;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.progress.impl.ProgressManagerImpl;
import com.intellij.openapi.progress.util.ProgressIndicatorBase;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.EmptyRunnable;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.psi.ExternalChangeAction;
import com.intellij.psi.ExternalChangeActionUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.TestLoggerKt;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ConcurrencyUtil;
import com.intellij.util.TestTimeOut;
import com.intellij.util.ThrowableRunnable;
import com.intellij.util.TimeoutUtil;
import com.intellij.util.concurrency.Semaphore;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.UIUtil;
import kotlin.Unit;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import javax.swing.SwingUtilities;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class ApplicationImplTest {
  private static final Logger LOG = Logger.getInstance(ApplicationImplTest.class);
  private static final TestFixture<Project> projectFixture = projectFixture();

  private TestTimeOut t;

  @BeforeEach
  void setUp() {
    exception = null;
    t = TestTimeOut.setTimeout(2, TimeUnit.MINUTES);
  }

  @AfterEach
  void tearDown() {
    readThreads = null;
    exception = null;
  }

  private volatile Throwable exception;

  @PerformanceUnitTest
  @Test
  public void testRead50Write50LockPerformance(TestInfo testInfo) {
    EdtTestUtil.runInEdtAndWait(() -> {
      runReadWrites(500_000, 500_000, testInfo);
    });
  }

  @PerformanceUnitTest
  @Test
  public void testRead100Write0LockPerformance(TestInfo testInfo) {
    EdtTestUtil.runInEdtAndWait(() -> {
      runReadWrites(5_000_000, 0, testInfo);
    });
  }

  private void runReadWrites(final int readIterations, final int writeIterations, @NotNull TestInfo testInfo) {
    final ApplicationImpl application = (ApplicationImpl)ApplicationManager.getApplication();
    Disposable disposable = Disposer.newDisposable();
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
    application.disableEventsUntil(disposable);
    ThreadingAssertions.assertEventDispatchThread();

    try {
      Method testMethod = testInfo.getTestMethod().orElseThrow();
      String launchName = "lock/unlock " + testMethod.getName().substring("test".length());
      Benchmark.newBenchmark(launchName, () -> {
        final int numOfThreads = JobSchedulerImpl.getJobPoolParallelism();
        List<Job> threads = new ArrayList<>(numOfThreads);
        for (int i = 0; i < numOfThreads; i++) {
          Job thread = ((JobLauncherImpl)JobLauncher.getInstance()).submitToJobThread(() -> {
            assertFalse(application.isReadAccessAllowed());
            for (int i1 = 0; i1 < readIterations; i1++) {
              application.runReadAction(EmptyRunnable.getInstance());
            }
          }, null);
          threads.add(thread);
        }

        for (int i = 0; i < writeIterations; i++) {
          ApplicationManager.getApplication().runWriteAction(EmptyRunnable.getInstance());
        }

        // Waiting for a read job could provoke ForkJoinPool.awaitQuiescence() in Job implementation.
        // It leads to running read job on EDT, which causes assertion to fail.
        // So, run this waiting on background thread
        Throwable ex = application.executeOnPooledThread(() -> {
          try {
            waitWithTimeout(threads);
            return null;
          } catch (Throwable t) {
            return t;
          }
        }).get();
        if (ex != null) {
          throw ex;
        }
      }).runAsStressTest().start(testMethod, launchName);
    }
    finally {
      Disposer.dispose(disposable);
    }
  }

  private static void joinWithTimeout(Future<?> @NotNull ... threads) throws TimeoutException, ExecutionException, InterruptedException {
    ConcurrencyUtil.getAll(20, TimeUnit.SECONDS, Arrays.asList(threads));
  }
  private static void waitWithTimeout(@NotNull List<? extends Job> threads) throws TimeoutException {
    for (Job thread : threads) {
      try {
        thread.waitForCompletion(120_000);
      }
      catch (InterruptedException e) {
        throw new RuntimeException(e);
      }
      if (!thread.isDone()) {
        System.err.println(thread + " is still running. threaddump:\n" + ThreadDumper.dumpThreadsToString());
        throw new TimeoutException();
      }
    }
  }

  private void checkTimeout() throws Throwable {
    if (exception != null) throw exception;
    if (t.timedOut()) throw new TimeoutException("timeout");
  }

  @Test
  public void testAppLockReadWritePreference() throws Throwable {
    EdtTestUtil.runInEdtAndWait(() -> {
      ApplicationImpl application = (ApplicationImpl)ApplicationManager.getApplication();
      ThreadingAssertions.assertEventDispatchThread();
      assertFalse(application.isWriteAccessAllowed());
      assertFalse(application.isWriteActionPending());

      // take read lock1 in separate thread.
      // try to take write lock - must wait (because of taken read lock)
      // try to take read lock2 in separate thread - must wait (because of write preference - write lock is pending)
      // release read lock1 - write lock must be taken first
      // release write - read lock2 must be taken
      LOG.debug("-----");
      AtomicBoolean holdRead1 = new AtomicBoolean(true);
      AtomicBoolean holdWrite = new AtomicBoolean(true);
      AtomicBoolean read1Acquired = new AtomicBoolean(false);
      AtomicBoolean read1AboutToRelease = new AtomicBoolean(false);
      AtomicBoolean read2Acquired = new AtomicBoolean(false);
      AtomicBoolean read2AboutToRelease = new AtomicBoolean(false);
      AtomicBoolean writeAcquired = new AtomicBoolean(false);
      AtomicBoolean writeAboutToRelease = new AtomicBoolean(false);
      Future<?> readAction1 = ApplicationManager.getApplication().executeOnPooledThread(() -> {
        try {
          assertFalse(application.isDispatchThread());
          ApplicationManager.getApplication().assertIsNonDispatchThread();

          application.runReadAction(() -> {
            read1Acquired.set(true);
            LOG.debug("read lock1 acquired");
            while (holdRead1.get()) {
              try {
                checkTimeout();
              }
              catch (Throwable throwable) {
                throw new RuntimeException(throwable);
              }
            }
            read1AboutToRelease.set(true);
          });
          LOG.debug("read lock1 released");
        }
        catch (Throwable e) {
          exception = e;
          throw new RuntimeException(e);
        }
      });

      while (!read1Acquired.get()) checkTimeout();
      AtomicBoolean aboutToAcquireWrite = new AtomicBoolean();
      // readAction2 should try to acquire read action when write action is pending
      Future<?> readAction2 = ApplicationManager.getApplication().executeOnPooledThread(() -> {
        try {
          assertFalse(application.isDispatchThread());
          ApplicationManager.getApplication().assertIsNonDispatchThread();

          while (!aboutToAcquireWrite.get()) checkTimeout();
          // make sure EDT called writelock
          while (!application.getRwLock().isWriteActionPending()) checkTimeout();
          assertTrue(application.isWriteActionPending());
          //assertFalse(application.tryRunReadAction(EmptyRunnable.getInstance()));
          application.runReadAction(() -> {
            read2Acquired.set(true);
            assertFalse(application.isWriteActionPending());
            LOG.debug("read lock2 acquired");
            read2AboutToRelease.set(true);
          });
          LOG.debug("read lock2 released");
        }
        catch (Throwable e) {
          exception = e;
          throw new RuntimeException(e);
        }
      });

      Future<?> checkThread = ApplicationManager.getApplication().executeOnPooledThread(()->{
        try {
          assertFalse(application.isDispatchThread());
          ApplicationManager.getApplication().assertIsNonDispatchThread();

          while (!aboutToAcquireWrite.get()) checkTimeout();
          while (!read1Acquired.get()) checkTimeout();
          // make sure EDT called writelock
          while (!application.getRwLock().isWriteActionPending()) checkTimeout();

          doFor(100, TimeUnit.MILLISECONDS, ()->{
            checkTimeout();
            assertTrue(aboutToAcquireWrite.get());
            assertTrue(read1Acquired.get());
            assertFalse(read1AboutToRelease.get());
            assertFalse(read2Acquired.get());
            assertFalse(read2AboutToRelease.get());
            assertFalse(writeAcquired.get());
            assertFalse(writeAboutToRelease.get());

            assertFalse(application.tryRunReadAction(EmptyRunnable.getInstance())); // write pending
            assertFalse(application.isWriteActionInProgress());
            assertFalse(application.isWriteAccessAllowed());
            assertTrue(application.isWriteActionPending());
          });

          holdRead1.set(false);
          while (!writeAcquired.get()) checkTimeout();

          doFor(100, TimeUnit.MILLISECONDS, ()->{
            checkTimeout();
            assertTrue(aboutToAcquireWrite.get());
            assertTrue(read1Acquired.get());
            assertTrue(read1AboutToRelease.get());
            assertFalse(read2Acquired.get());
            assertFalse(read2AboutToRelease.get());
            assertTrue(writeAcquired.get());
            assertFalse(writeAboutToRelease.get());

            assertFalse(application.tryRunReadAction(EmptyRunnable.getInstance()));
            assertTrue(application.isWriteActionInProgress());
            assertFalse(application.isWriteAccessAllowed());
            assertFalse(application.isWriteActionPending());
          });

          holdWrite.set(false);

          while (!read2AboutToRelease.get()) checkTimeout();

          doFor(100, TimeUnit.MILLISECONDS, ()->{
            checkTimeout();
            assertTrue(aboutToAcquireWrite.get());
            assertTrue(read1Acquired.get());
            assertTrue(read1AboutToRelease.get());
            assertTrue(read2Acquired.get());
            assertTrue(read2AboutToRelease.get());
            assertTrue(writeAcquired.get());
            assertTrue(writeAboutToRelease.get());

            assertFalse(application.isWriteActionInProgress());
            assertFalse(application.isWriteAccessAllowed());
            assertFalse(application.isWriteActionPending());
          });
        }
        catch (Throwable e) {
          exception = e;
          throw new RuntimeException(e);
        }
      });

      aboutToAcquireWrite.set(true);
      application.runWriteAction(() -> {
        writeAcquired.set(true);
        LOG.debug("write lock acquired");

        while (holdWrite.get()) {
          try {
            checkTimeout();
          }
          catch (Throwable throwable) {
            throw new RuntimeException(throwable);
          }
          assertTrue(application.isWriteActionInProgress());
          assertTrue(application.isWriteAccessAllowed());
          assertFalse(application.isWriteActionPending());
        }
        writeAboutToRelease.set(true);
      });
      LOG.debug("write lock released");

      joinWithTimeout(readAction1, readAction2, checkThread);
      if (exception != null) throw exception;
    });
  }

  private volatile boolean tryingToStartWriteAction;
  private volatile boolean readStarted;
  private volatile List<Future<?>> readThreads;
  @SuppressWarnings("StringConcatenationInsideStringBufferAppend") // to prevent tearing
  @Test
  public void testReadWontStartWhenWriteIsPending() throws Throwable {
    EdtTestUtil.runInEdtAndWait(() -> {
      int N = 5;
      final AtomicBoolean[] anotherThreadStarted = new AtomicBoolean[N];
      final AtomicBoolean[] anotherReadActionStarted = new AtomicBoolean[N];
      for (int i = 0; i < anotherReadActionStarted.length; i++) {
        anotherReadActionStarted[i] = new AtomicBoolean();
        anotherThreadStarted[i] = new AtomicBoolean();
      }
      final StringBuffer LOG = new StringBuffer();
      Future<?> main = ApplicationManager.getApplication().executeOnPooledThread(() -> {
        try {
          ApplicationManager.getApplication().runReadAction((ThrowableComputable<Object, Throwable>)() -> {
            LOG.append("inside read action\n");
            readStarted = true;
            while (!tryingToStartWriteAction) checkTimeout();
            TimeoutUtil.sleep(100);

            readThreads = new ArrayList<>();
            readThreads.addAll(ContainerUtil.map(anotherReadActionStarted, readActionStarted -> ApplicationManager.getApplication().executeOnPooledThread(() -> {
              int finalI = ArrayUtil.indexOf(anotherReadActionStarted, readActionStarted);
              LOG.append("\nanother thread started " + finalI);
              anotherThreadStarted[finalI].set(true);
              ApplicationManager.getApplication().runReadAction(() -> {
                LOG.append("\ninside another thread read action " + finalI);
                readActionStarted.set(true);
                try {
                  Thread.sleep(100);
                }
                catch (InterruptedException e) {
                  throw new RuntimeException(e);
                }
                readActionStarted.set(false);
                LOG.append("\nfinished another thread read action " + finalI);
              });
              LOG.append("\nanother thread finished " + finalI);
            })));

            for (AtomicBoolean threadStarted : anotherThreadStarted) {
              while (!threadStarted.get()) checkTimeout();
            }
            // now the other threads try to get read lock. we should not let them
            for (int i = 0; i < 10; i++) {
              for (AtomicBoolean readStarted1 : anotherReadActionStarted) {
                assertThat(!readStarted1.get(), "must not start another read action while write is pending");
              }
              TimeoutUtil.sleep(20);
            }
            LOG.append("\nfinished read action");

            return null;
          });
        }
        catch (Throwable e) {
          exception = e;
        }
      });


      while (!readStarted) checkTimeout();
      tryingToStartWriteAction = true;
      LOG.append("\nwrite about to start");
      ApplicationManager.getApplication().runWriteAction(() -> {
        LOG.append("\ninside write action");
        for (AtomicBoolean readStarted1 : anotherReadActionStarted) {
          assertThat(!readStarted1.get(), "must not start another read action while write is running");
        }
        LOG.append("\nfinished write action");
      });
      readThreads.add(main);
      joinWithTimeout(readThreads.toArray(new Future[0]));

      if (exception != null) {
        System.err.println(LOG);
        throw exception;
      }
    });
  }

  @Test
  public void testNestedReadActionMustStartEvenIfWriteIsPending(@TestDisposable Disposable testDisposable) throws Throwable {
    EdtTestUtil.runInEdtAndWait(() -> {
      ThreadingAssertions.assertEventDispatchThread();
      CountDownLatch outerReadStarted = new CountDownLatch(1);
      CountDownLatch innerReadStarted = new CountDownLatch(1);
      CountDownLatch writeAttempted = new CountDownLatch(1);
      CountDownLatch writeExecuted = new CountDownLatch(1);
      Future<?> future = ApplicationManager.getApplication().executeOnPooledThread(() -> {
        ApplicationManager.getApplication().runReadAction(()->{
          try {
            outerReadStarted.countDown();
            writeAttempted.await();
            ThreadContext.resetThreadContext(() -> {
              ApplicationManager.getApplication().runReadAction(() -> {
                innerReadStarted.countDown();
              });
              return Unit.INSTANCE;
            });
          }
          catch (InterruptedException | RuntimeException e) {
            throw new RuntimeException(e);
          }
        });
      });
      outerReadStarted.await();
      ApplicationManager.getApplication().addApplicationListener(new ApplicationListener() {
        @Override
        public void beforeWriteActionStart(@NotNull Object action) {
          writeAttempted.countDown();
        }
      }, testDisposable);
      ApplicationManager.getApplication().runWriteAction(()->{
          writeExecuted.countDown();
      });
      future.get();
      assertEquals(0, innerReadStarted.getCount());
      assertEquals(0, outerReadStarted.getCount());
      assertEquals(0, writeAttempted.getCount());
      assertEquals(0, writeExecuted.getCount());
    });
  }

  private void assertThat(boolean condition, String msg) {
    if (!condition) {
      exception = new Exception(msg);
      throw new RuntimeException(msg);
    }
  }

  @Test
  public void testProgressVsReadAction() throws Throwable {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressManager.getInstance().runProcessWithProgressSynchronously((ThrowableComputable<Void, Exception>)() -> {
        try {
          assertFalse(ApplicationManager.getApplication().holdsReadLock());
          assertFalse(ApplicationManager.getApplication().isReadAccessAllowed());
          assertFalse(ApplicationManager.getApplication().isDispatchThread());
          ApplicationManager.getApplication().assertIsNonDispatchThread();

          for (int i=0; i<100;i++) {
            SwingUtilities.invokeLater(() -> ApplicationManager.getApplication().runWriteAction(() -> TimeoutUtil.sleep(20)));
            ApplicationManager.getApplication().runReadAction(() -> TimeoutUtil.sleep(20));
          }
        }
        catch (Exception e) {
          exception = e;
        }
        return null;
      }, "Cc", false, projectFixture.get());
      UIUtil.dispatchAllInvocationEvents();
      if (exception != null) throw exception;
    });
  }

  @Test
  public void testAsyncProgressVsReadAction() throws Throwable {
    EdtTestUtil.runInEdtAndWait(() -> {
      Future<?> future = ((ProgressManagerImpl)ProgressManager.getInstance()).runProcessWithProgressAsynchronously(
        new Task.Backgroundable(projectFixture.get(), "Xx") {
          @Override
          public void run(@NotNull ProgressIndicator indicator) {
            try {
              assertFalse(ApplicationManager.getApplication().isReadAccessAllowed());
              assertFalse(ApplicationManager.getApplication().isDispatchThread());
              ApplicationManager.getApplication().assertIsNonDispatchThread();
            }
            catch (Exception e) {
              exception = e;
            }
          }
        });
      future.get();
      if (exception != null) throw exception;
    });
  }

  @Test
  public void testRunProcessWithProgressFromPooledThread() throws Throwable {
    EdtTestUtil.runInEdtAndWait(() -> {
      Future<?> thread = ApplicationManager.getApplication().executeOnPooledThread(() -> {
        try {
          boolean result = ApplicationManagerEx.getApplicationEx().runProcessWithProgressSynchronously(() -> {
            // check that defaultModalityState() carries write-safe context now
            ApplicationManager.getApplication().invokeAndWait(() -> {
              ApplicationManager.getApplication().assertWriteIntentLockAcquired();
              ((TransactionGuardImpl)TransactionGuard.getInstance()).assertWriteSafeEnvironment();
            });
          }, "Title", true, projectFixture.get());
          assertTrue(result);
        }
        catch (Throwable e) {
          exception = e;
        }
      });
      pumpEventsFor(500, TimeUnit.MILLISECONDS);
      joinWithTimeout(thread);
      if (exception != null) throw exception;
    });
  }

  private static void pumpEventsFor(int timeOut, @NotNull TimeUnit unit) throws Throwable {
    doFor(timeOut, unit, () -> UIUtil.dispatchAllInvocationEvents());
  }

  private static void doFor(int timeOut, @NotNull TimeUnit unit, @NotNull ThrowableRunnable<?> runnable) throws Throwable {
    long due = unit.toMillis(timeOut) + System.currentTimeMillis();
    while (System.currentTimeMillis() <= due) {
      runnable.run();
    }
  }

  @IJIgnore(issue = "IJPL-149171")
  @Test
  public void testCheckCanceledReadAction() throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      Semaphore mayStartReadAction = new Semaphore();
      mayStartReadAction.down();

      ProgressIndicatorBase progress = new ProgressIndicatorBase();
      Future<?> future = ApplicationManager.getApplication().executeOnPooledThread(() -> ProgressManager.getInstance().runProcess(() -> {
        mayStartReadAction.waitFor();
        ReadAction.runBlocking(() -> {
          fail("should be canceled before entering read action");
        });
      }, progress));

      WriteAction.run(() -> {
        mayStartReadAction.up();
        progress.cancel();
        future.get(1, TimeUnit.SECONDS);
      });
    });
  }

  private static void waitForFuture(Future<?> future) {
    try {
      future.get(10_000, TimeUnit.MILLISECONDS);
    }
    catch (Exception e) {
      throw new RuntimeException(e);
    }
  }

  @Test
  public void testHasWriteActionWorksInOtherThreads() throws Throwable {
    EdtTestUtil.runInEdtAndWait(() -> {
      ApplicationImpl app = (ApplicationImpl)ApplicationManager.getApplication();
      Runnable runnable = ExternalChangeActionUtil.externalChangeAction(() -> {
        assertTrue(app.hasWriteAction(ExternalChangeAction.class));
          app.executeSuspendingWriteAction(projectFixture.get(), "", () -> ReadAction.runBlocking(() -> {
            assertTrue(app.hasWriteAction(ExternalChangeAction.class));
            waitForFuture(app.executeOnPooledThread(() -> ReadAction.runBlocking(() -> assertTrue(app.hasWriteAction(ExternalChangeAction.class)))));
          }));
      });

      assertFalse(app.hasWriteAction(ExternalChangeAction.class));
      safeWrite(runnable);
    });
  }

  private static void safeWrite(Runnable r) throws Throwable {
    AtomicReference<Throwable> e = new AtomicReference<>();
    ApplicationManager.getApplication().invokeLater(() -> {
      try {
        ApplicationManager.getApplication().runWriteAction(r);
      }
      catch (Throwable e1) {
        e.set(e1);
      }
    });
    UIUtil.dispatchAllInvocationEvents();
    if (e.get() != null) throw e.get();
  }

  @Test
  public void testReadActionInImpatientModeShouldThrowWhenThereIsAPendingWrite() throws Throwable {
    EdtTestUtil.runInEdtAndWait(() -> {
      AtomicBoolean stopRead = new AtomicBoolean();
      AtomicBoolean readAcquired = new AtomicBoolean();
      ApplicationImpl app = (ApplicationImpl)ApplicationManager.getApplication();
      Future<?> readAction1 = app.executeOnPooledThread(() ->
        app.runReadAction(() -> {
          readAcquired.set(true);
          try {
            while (!stopRead.get()) checkTimeout();
          }
          catch (Throwable e) {
            exception = e;
          }
          finally {
            readAcquired.set(false);
          }
        })
      );
      while (!readAcquired.get()) checkTimeout();

      AtomicBoolean writeCompleted = new AtomicBoolean();
      Future<?> readAction2 = app.executeOnPooledThread(() -> {
        try {
          // wait for write action attempt to start - i.e. app.myLock.writeLock() started to execute
          while (!app.getRwLock().isWriteActionPending()) checkTimeout();
          app.executeByImpatientReader(() -> {
            try {
              assertFalse(app.isReadAccessAllowed());
              app.runReadAction(EmptyRunnable.getInstance());
              assertFalse(writeCompleted.get());
              if (exception != null) throw new RuntimeException(exception);
              System.err.println(ThreadDumper.dumpThreadsToString());
              fail("Must have been failed");
            }
            catch (ApplicationUtil.CannotRunReadActionException ignored) {

            }
            catch (Throwable e) {
              exception = e;
            }
            finally {
              stopRead.set(true);
            }
          });
        }
        catch (Throwable e) {
          exception = e;
        }
      });

      app.runWriteAction(EmptyRunnable.getInstance());
      writeCompleted.set(true);

      readAction2.get();
      readAction1.get();
      if (exception != null) throw exception;
    });
  }

  @Test
  public void testReadActionInImpatientModeMustBeReentrant() throws Throwable {
    EdtTestUtil.runInEdtAndWait(() -> {
      ApplicationEx app = ApplicationManagerEx.getApplicationEx();
      Future<?> f = app.executeOnPooledThread(() -> {
        assertFalse(app.isInImpatientReader());
        app.executeByImpatientReader(() -> {
          assertTrue(app.isInImpatientReader());
          app.executeByImpatientReader(() -> {
            assertTrue(app.isInImpatientReader());
          });
          assertTrue(app.isInImpatientReader());
        });
        assertFalse(app.isInImpatientReader());
      });
      f.get();
    });
  }

  @Test
  public void testReadActionInImpatientModeMustNotThrowWhenThereIsAPendingWriteAndWeAreUnderNonCancelableSection() throws Throwable {
    EdtTestUtil.runInEdtAndWait(() -> {
      AtomicBoolean stopRead = new AtomicBoolean();
      AtomicBoolean readAcquired = new AtomicBoolean();
      ApplicationImpl app = (ApplicationImpl)ApplicationManager.getApplication();
      Future<?> readAction1 = app.executeOnPooledThread(() ->
         app.runReadAction(() -> {
           readAcquired.set(true);
           try {
             while (!stopRead.get()) checkTimeout();
           }
           catch (Throwable e) {
             exception = e;
           }
           finally {
             readAcquired.set(false);
           }
         })
      );
      while (!readAcquired.get()) checkTimeout();

      AtomicBoolean executingImpatientReader = new AtomicBoolean();

      Future<?> readAction2 = app.executeOnPooledThread(() -> {
        // wait for write action attempt to start
        while (!app.getRwLock().isWriteActionPending()) {
          try {
            checkTimeout();
          }
          catch (Throwable e) {
            throw new RuntimeException(e);
          }
        }
        ProgressManager.getInstance().executeNonCancelableSection(()-> app.executeByImpatientReader(() -> {
          executingImpatientReader.set(true);
          app.runReadAction(EmptyRunnable.getInstance());
          // must not throw
        }));
      });

      Future<?> readAction1Canceler = app.executeOnPooledThread(() -> {
        try {
          while (!executingImpatientReader.get()) checkTimeout();
          // make sure readAction2 does call runReadAction()
          TimeoutUtil.sleep(300);
          stopRead.set(true);
        }
        catch (Throwable e) {
          exception = e;
        }
      });
      app.runWriteAction(EmptyRunnable.getInstance());

      readAction1Canceler.get();
      readAction2.get();
      readAction1.get();
      if (exception != null) throw exception;
    });
  }

  @Test
  public void testWriteCommandActionMustThrowRelevantException() {
    EdtTestUtil.runInEdtAndWait(() -> {
      assertThrows(IOException.class, () -> WriteCommandAction.runWriteCommandAction(projectFixture.get(),
                                            (ThrowableComputable<ThrowableRunnable<?>, IOException>)() -> { throw new IOException("aaaah"); }));
    });
  }

  @Test
  public void testMustNotAllowStartingWriteActionFromWithinWriteActionListener() throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      TestLoggerKt.rethrowLoggedErrorsIn(() -> {
        Disposable disposable = Disposer.newDisposable();
        try {
          AtomicInteger nestingCount = new AtomicInteger();
          ApplicationImpl application = (ApplicationImpl)ApplicationManager.getApplication();
          application.addApplicationListener(new ApplicationListener() {
            @Override
            public void beforeWriteActionStart(@NotNull Object action) {
              nestingCount.incrementAndGet();
              assertTrue(application.isWriteIntentLockAcquired());
              assertEquals(nestingCount.get() > 1, application.isWriteAccessAllowed());
              assertTrue(application.isWriteActionPending());
              assertThrows(IllegalStateException.class, () -> application.runWriteAction(() -> {
              }));
            }

            @Override
            public void writeActionStarted(@NotNull Object action) {
              assertTrue(application.isWriteIntentLockAcquired());
              assertTrue(application.isWriteActionInProgress());
              assertTrue(application.isWriteAccessAllowed());
              assertFalse(application.isWriteActionPending());
              // jury is still out on whether we should allow starting write action from here
              //assertThrows(IllegalStateException.class,()->application.runWriteAction(() -> {}));
            }

            @Override
            public void writeActionFinished(@NotNull Object action) {
              assertTrue(application.isWriteIntentLockAcquired());
              assertTrue(application.isWriteAccessAllowed());
              assertTrue(application.isWriteActionInProgress());
              assertFalse(application.isWriteActionPending());
              if (nestingCount.get() < 2) {
                // strange to allow it but this is how reformat works
                application.runWriteAction(() -> {
                });
              }
            }

            @Override
            public void afterWriteActionFinished(@NotNull Object action) {
              assertTrue(application.isWriteIntentLockAcquired());
              assertFalse(application.isWriteAccessAllowed());
              assertFalse(application.isWriteActionInProgress());
              assertFalse(application.isWriteActionPending());
              if (nestingCount.get() < 2) {
                // strange to allow it but this is how a lot of code is
                application.runWriteAction(() -> {
                });
              }
            }
          }, disposable);
          application.runWriteAction(() -> {
            assertTrue(application.isWriteIntentLockAcquired());
            assertTrue(application.isWriteAccessAllowed());
            assertFalse(application.isWriteActionPending());
            if (nestingCount.get() < 2) {
              application.runWriteAction(() -> {
                assertTrue(application.isWriteIntentLockAcquired());
                assertTrue(application.isWriteAccessAllowed());
                assertFalse(application.isWriteActionPending());
              });
            }
          });
        }
        finally {
          Disposer.dispose(disposable);
        }
      });
    });
  }


  @Test
  public void testCleanersAreRunOnApplicationReset() {
    EdtTestUtil.runInEdtAndWait(() -> {
      Disposable disposable = Disposer.newDisposable();
      try {
        ProgressManager.getInstance();
        assertNotNull(ProgressManager.getInstanceOrNull());
        MockApplication application = new MockApplication(disposable);
        ApplicationManager.setApplication(application, disposable);
        assertNull(ProgressManager.getInstanceOrNull());
      }
      finally {
        Disposer.dispose(disposable);
      }
    });
  }
}
