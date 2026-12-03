// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.impl;

import com.intellij.concurrency.ThreadContext;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.ide.startup.ServiceNotReadyException;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.NonBlockingReadAction;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.diagnostic.DefaultLogger;
import com.intellij.openapi.editor.impl.DocumentImpl;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.util.ProgressIndicatorBase;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.CheckedDisposable;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.impl.PsiDocumentManagerEx;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.LeakHunter;
import com.intellij.testFramework.LoggedErrorProcessor;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestLoggerFactory;
import com.intellij.testFramework.TestLoggerKt;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import com.intellij.util.ConcurrencyUtil;
import com.intellij.util.ExceptionUtil;
import com.intellij.util.LocalTimeCounter;
import com.intellij.util.ObjectUtils;
import com.intellij.util.ThrowableRunnable;
import com.intellij.util.TimeoutUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.concurrency.BlockingJob;
import com.intellij.util.concurrency.BoundedTaskExecutor;
import com.intellij.util.concurrency.Semaphore;
import com.intellij.util.concurrency.SequentialTaskExecutor;
import com.intellij.util.ui.UIUtil;
import kotlin.Unit;
import kotlinx.coroutines.CompletableJob;
import kotlinx.coroutines.JobKt;
import org.assertj.core.api.Assertions;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.concurrency.CancellablePromise;
import org.jetbrains.concurrency.Promise;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static com.intellij.testFramework.PlatformTestUtil.waitForPromise;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class NonBlockingReadActionTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  @AfterEach
  void commitDocuments() {
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(projectFixture.get()).commitAllDocuments());
  }

  @Test
  public void testCoalesceEqual() {
    EdtTestUtil.runInEdtAndWait(() -> {
      Object same = new Object();
      CancellablePromise<String> promise = WriteAction.compute(() -> {
        CancellablePromise<String> promise1 =
          ReadAction.nonBlocking(() -> "y").coalesceBy(same).submit(AppExecutorUtil.getAppExecutorService());
        assertFalse(promise1.isCancelled());

        CancellablePromise<String> promise2 =
          ReadAction.nonBlocking(() -> "x").coalesceBy(same).submit(AppExecutorUtil.getAppExecutorService());
        assertTrue(promise1.isCancelled());
        assertFalse(promise2.isCancelled());
        return promise2;
      });
      String result = waitForPromise(promise);
      assertEquals("x", result);
    });
  }

  @Test
  public void testDoNotCoalesceDifferent() {
    EdtTestUtil.runInEdtAndWait(() -> {
      Pair<CancellablePromise<String>, CancellablePromise<String>> promises = WriteAction.compute(
        () -> Pair.create(ReadAction.nonBlocking(() -> "x").coalesceBy(new Object()).submit(AppExecutorUtil.getAppExecutorService()),
                          ReadAction.nonBlocking(() -> "y").coalesceBy(new Object()).submit(AppExecutorUtil.getAppExecutorService())));
      assertEquals("x", waitForPromise(promises.first));
      assertEquals("y", waitForPromise(promises.second));
    });
  }

  @Test
  public void testDoNotBlockExecutorThreadWhileWaitingForEdtFinish(@NotNull TestInfo testInfo) throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      Semaphore semaphore = new Semaphore(1);
      ExecutorService executor = SequentialTaskExecutor.createSequentialApplicationPoolExecutor(StringUtil.capitalize(testInfo.getTestMethod().orElseThrow().getName()));
      CancellablePromise<Void> promise = ReadAction
        .nonBlocking(() -> {})
        .finishOnUiThread(ModalityState.defaultModalityState(), _ -> semaphore.up())
        .submit(executor);
      assertFalse(semaphore.isUp());
      executor.submit(() -> {}).get(10, TimeUnit.SECONDS); // shouldn't fail by timeout
      waitForPromise(promise);
    });
  }

  @Test
  public void testStopExecutionWhenOuterProgressIndicatorStopped() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressIndicator outerIndicator = new EmptyProgressIndicator();
      CancellablePromise<Object> promise = ReadAction
        .nonBlocking(() -> {
          //noinspection InfiniteLoopStatement
          while (true) {
            ProgressManager.getInstance().getProgressIndicator().checkCanceled();
          }
        })
        .wrapProgress(outerIndicator)
        .submit(AppExecutorUtil.getAppExecutorService());
      outerIndicator.cancel();
      waitForPromise(promise);
    });
  }

  @Test
  public void testPropagateVisualChangesToOuterIndicator() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressIndicator outerIndicator = new ProgressIndicatorBase();
      outerIndicator.setIndeterminate(false);
      waitForPromise(ReadAction
        .nonBlocking(() -> {
          ProgressIndicator indicator = ProgressManager.getInstance().getProgressIndicator();
          indicator.setText("X");
          indicator.setFraction(0.5);

          assertEquals("X", outerIndicator.getText());
          assertEquals(0.5, outerIndicator.getFraction());

          indicator.setIndeterminate(true);
          assertTrue(outerIndicator.isIndeterminate());
        })
        .wrapProgress(outerIndicator)
        .submit(AppExecutorUtil.getAppExecutorService()));
    });
  }

  @Test
  public void testDoNotSpawnZillionThreadsForManyCoalescedSubmissions() {
    EdtTestUtil.runInEdtAndWait(() -> {
      int count = 1000;

      AtomicInteger executionCount = new AtomicInteger();
      Executor countingExecutor = r -> AppExecutorUtil.getAppExecutorService().execute(() -> {
        executionCount.incrementAndGet();
        r.run();
      });

      List<CancellablePromise<?>> submissions = new ArrayList<>();
      WriteAction.run(() -> {
        for (int i = 0; i < count; i++) {
          submissions.add(ReadAction.nonBlocking(() -> {}).coalesceBy(this).submit(countingExecutor));
        }
      });
      for (CancellablePromise<?> submission : submissions) {
        waitForPromise(submission);
      }

      assertTrue(executionCount.get() <= 2, executionCount.toString());
    });
  }

  @Test
  public void testDoNotSubmitToExecutorUntilWriteActionFinishes() {
    EdtTestUtil.runInEdtAndWait(() -> {
      AtomicInteger executionCount = new AtomicInteger();
      Executor executor = r -> {
        executionCount.incrementAndGet();
        AppExecutorUtil.getAppExecutorService().execute(r);
      };
      assertEquals("x", waitForPromise(WriteAction.compute(() -> {
        Promise<String> promise = ReadAction.nonBlocking(() -> "x").submit(executor);
        assertEquals(0, executionCount.get());
        return promise;
      })));
      assertEquals(1, executionCount.get());
    });
  }

  @SuppressWarnings("ResultOfMethodCallIgnored")
  @Test
  public void testProhibitCoalescingByCommonObjects() {
    EdtTestUtil.runInEdtAndWait(() -> {
      NonBlockingReadAction<Void> ra = ReadAction.nonBlocking(() -> {});
      String shouldBeUnique = "Equality should be unique";
      assertThrowsWithMessage(IllegalArgumentException.class, shouldBeUnique, () -> ra.coalesceBy((Object)null));
      assertThrowsWithMessage(IllegalArgumentException.class, null, () -> ra.coalesceBy(this, null));
      assertThrowsWithMessage(IllegalArgumentException.class, shouldBeUnique, () -> ra.coalesceBy(projectFixture.get()));
      assertThrowsWithMessage(IllegalArgumentException.class, shouldBeUnique, () -> ra.coalesceBy(new DocumentImpl("")));
      assertThrowsWithMessage(IllegalArgumentException.class, shouldBeUnique, () -> ra.coalesceBy(PsiUtilCore.NULL_PSI_ELEMENT));
      assertThrowsWithMessage(IllegalArgumentException.class, shouldBeUnique, () -> ra.coalesceBy(getClass()));
      assertThrowsWithMessage(IllegalArgumentException.class, shouldBeUnique, () -> ra.coalesceBy(""));
    });
  }

  @Test
  public void testReportConflictForSameCoalesceFromDifferentPlaces(@TestDisposable @NotNull Disposable disposable) throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      //RC: current implementation treat lambdas from the same class as 'same place' -- i.e. they are OK to use
      // with same .coalesceBy key. Hence the need to create the Inner class here -- to clearly show 'those 2 lambdas
      // are of different origins':

      DefaultLogger.disableStderrDumping(disposable);
      TestLoggerKt.rethrowLoggedErrorsIn(() -> {
        Object same = new Object();
        class Inner {
          void run() {
            ReadAction.nonBlocking(() -> { }).coalesceBy(same).submit(AppExecutorUtil.getAppExecutorService());
          }
        }

        Promise<?> p = WriteAction.compute(() -> {
          Promise<?> p1 = ReadAction.nonBlocking(() -> { }).coalesceBy(same).submit(AppExecutorUtil.getAppExecutorService());
          assertThrowsWithMessage(Throwable.class, "Same coalesceBy arguments", () -> new Inner().run());
          return p1;
        });
        waitForPromise(p);
      });
    });
  }

  @Test
  public void testDoNotBlockExecutorThreadDuringWriteAction() throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor("TestDoNotBlockExecutorThreadDuringWriteAction", 1);
      Semaphore mayFinish = new Semaphore();
      Promise<Void> promise = ReadAction.nonBlocking(() -> {
        while (!mayFinish.waitFor(1)) {
          ProgressManager.checkCanceled();
        }
      }).submit(executor);
      for (int i = 0; i < 100; i++) {
        UIUtil.dispatchAllInvocationEvents();
        WriteAction.run(() -> executor.submit(() -> {}).get(1, TimeUnit.SECONDS));
      }
      waitForPromise(promise);
    });
  }

  @Test
  public void testDoNotLeakFirstCancelledCoalescedAction() {
    EdtTestUtil.runInEdtAndWait(() -> {
      Object leak = new Object() {
      };
      Disposable disposable = Disposer.newDisposable();
      Disposer.dispose(disposable);
      try {
        CancellablePromise<String> p = ReadAction
          .nonBlocking(() -> "a")
          .expireWith(disposable)
          .coalesceBy(leak)
          .submit(AppExecutorUtil.getAppExecutorService());
        assertTrue(p.isCancelled());

        LeakHunter.checkLeak(NonBlockingReadActionImpl.getTasksByEquality(), leak.getClass());

        Disposer.disposeChildren(disposable, (child) -> {
          throw new IllegalStateException(child.toString());
        });
      }
      finally {
        Disposer.dispose(disposable);
      }
    });
  }

  @Test
  public void testDoNotLeakSecondCancelledCoalescedAction() throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      Disposable disposable = Disposer.newDisposable();
      try {
        Executor executor = AppExecutorUtil.createBoundedApplicationPoolExecutor("TestDoNotLeakSecondCancelledCoalescedAction", 10);

        Object leak = new Object() {
        };
        CancellablePromise<String> p = ReadAction.nonBlocking(() -> "a").coalesceBy(leak).submit(executor);
        WriteAction.run(() -> {
          ReadAction.nonBlocking(() -> "b")
            .coalesceBy(leak)
            .expireWith(disposable)
            .submit(executor)
            .cancel();
        });
        assertTrue(p.isDone());

        ((BoundedTaskExecutor)executor).waitAllTasksExecuted(1, TimeUnit.SECONDS);

        LeakHunter.checkLeak(NonBlockingReadActionImpl.getTasksByEquality(), leak.getClass());

        Disposer.disposeChildren(disposable, (child) -> {
          throw new IllegalStateException(child.toString());
        });
      }
      finally {
        Disposer.dispose(disposable);
      }
    });
  }

  @Test
  public void testDoNotLeakDisposablesOnCancelledIndicator() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressIndicator outerIndicator = new EmptyProgressIndicator();
      Disposable disposable = Disposer.newDisposable();
      try {
        Future<?> future = ApplicationManager.getApplication().executeOnPooledThread(() -> {
          assertThrows(ProcessCanceledException.class, () -> {
            ReadAction.nonBlocking(() -> {
                outerIndicator.cancel();
                throw new ProcessCanceledException();
              })
              .expireWith(disposable)
              .wrapProgress(outerIndicator)
              .executeSynchronously();
          });
        });
        waitForFuture(future);

        Disposer.disposeChildren(disposable, (child) -> {
          throw new IllegalStateException(child.toString());
        });
      }
      finally {
        Disposer.dispose(disposable);
      }
    });
  }

  @Test
  public void testSyncExecutionHonorsConstraints(@TestDisposable @NotNull Disposable disposable) {
    EdtTestUtil.runInEdtAndWait(() -> {
      setupUncommittedDocument(disposable);

      AtomicBoolean started = new AtomicBoolean();
      Future<?> future = ApplicationManager.getApplication().executeOnPooledThread(() -> {
        String s = ReadAction.nonBlocking(() -> {
          started.set(true);
          return "";
        }).withDocumentsCommitted(projectFixture.get()).executeSynchronously();
        assertEquals("", s);
      });

      assertFalse(started.get());
      UIUtil.dispatchAllInvocationEvents();

      assertFalse(started.get());
      UIUtil.dispatchAllInvocationEvents();

      PsiDocumentManager.getInstance(projectFixture.get()).commitAllDocuments();
      waitForFuture(future);
      assertTrue(started.get());
    });
  }

  private static void setupUncommittedDocument(@NotNull Disposable disposable) {
    Project project = projectFixture.get();
    ((PsiDocumentManagerEx)PsiDocumentManager.getInstance(project)).disableBackgroundCommit(disposable);
    FileType fileType = FileTypeManager.getInstance().getFileTypeByFileName("a.txt");
    PsiFile file = PsiFileFactory.getInstance(project).createFileFromText("a.txt", fileType, "", LocalTimeCounter.currentTime(), true, false);
    WriteCommandAction.runWriteCommandAction(project, () -> file.getViewProvider().getDocument().insertString(0, "a"));
  }

  private static void waitForFuture(Future<?> future) {
    PlatformTestUtil.waitForFuture(future, 1000);
  }

  @Test
  public void testSyncExecutionThrowsPCEWhenExpired() {
    EdtTestUtil.runInEdtAndWait(() -> {
      Disposable disposable = Disposer.newDisposable();
      Disposer.dispose(disposable);
      Future<?> future = ApplicationManager.getApplication().executeOnPooledThread(() -> {
        assertThrows(ProcessCanceledException.class, () -> {
          ReadAction.nonBlocking(() -> "").expireWhen(() -> true).executeSynchronously();
        });
        assertThrows(ProcessCanceledException.class, () -> {
          ReadAction.nonBlocking(() -> "").expireWith(disposable).executeSynchronously();
        });
      });
      waitForFuture(future);
    });
  }

  @Test
  public void testSyncExecutionIsCancellable() {
    EdtTestUtil.runInEdtAndWait(() -> {
      AtomicInteger attemptCount = new AtomicInteger();
      int limit = 10;
      Future<?> future = ApplicationManager.getApplication().executeOnPooledThread(() -> {
        assertEquals("a", ReadAction.nonBlocking(() -> {
          if (attemptCount.incrementAndGet() < limit) {
            //noinspection InfiniteLoopStatement
            while (true) {
              ProgressManager.checkCanceled();
            }
          }
          return "a";
        }).executeSynchronously());
        assertTrue(attemptCount.get() >= limit, attemptCount.toString());
      });
      while (attemptCount.get() < limit) {
        WriteAction.run(() -> {});
        UIUtil.dispatchAllInvocationEvents();
        TimeoutUtil.sleep(1);
      }
      waitForFuture(future);
    });
  }

  @Test
  public void testSyncExecutionWorksInsideReadAction() {
    EdtTestUtil.runInEdtAndWait(() -> {
      waitForFuture(ApplicationManager.getApplication().executeOnPooledThread(() -> {
        ReadAction.run(() -> assertEquals("a", ReadAction.nonBlocking(() -> "a").executeSynchronously()));
      }));
    });
  }

  @Test
  public void testSyncExecutionFailsInsideReadActionWhenConstraintsAreNotSatisfied(@TestDisposable @NotNull Disposable disposable) {
    EdtTestUtil.runInEdtAndWait(() -> {
      setupUncommittedDocument(disposable);
      waitForFuture(ApplicationManager.getApplication().executeOnPooledThread(() -> {
        ReadAction.run(() -> {
          assertThrowsWithMessage(IllegalStateException.class, "cannot be satisfied", () -> ReadAction.nonBlocking(() -> "a").withDocumentsCommitted(projectFixture.get()).executeSynchronously());
        });
      }));
    });
  }

  @Test
  public void testSyncExecutionCompletesInsideReadActionWhenWriteActionIsPending(@TestDisposable @NotNull Disposable disposable) {
    EdtTestUtil.runInEdtAndWait(() -> {
      setupUncommittedDocument(disposable);
      Semaphore mayStartWrite = new Semaphore(1);
      Future<?> future = ApplicationManager.getApplication().executeOnPooledThread(() -> {
        ReadAction.run(() -> {
          mayStartWrite.up();
          assertEquals("a", ReadAction.nonBlocking(() -> {
            return "a";
          }).executeSynchronously());
        });
      });
      assertTrue(mayStartWrite.waitFor(1000));
      WriteAction.run(() -> {});
      waitForFuture(future);
    });
  }

  @Test
  public void testSyncExecutionThrowsPCEWhenOuterIndicatorIsCanceled() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProgressIndicatorBase outer = new ProgressIndicatorBase();
      waitForFuture(ApplicationManager.getApplication().executeOnPooledThread(() -> {
        ProgressManager.getInstance().runProcess(() -> {
          assertThrows(ProcessCanceledException.class, () -> {
            ReadAction.nonBlocking(() -> {
              outer.cancel();
              ProgressManager.checkCanceled();
            }).executeSynchronously();
          });
        }, outer);
      }));
    });
  }

  @Test
  public void testSyncExecutionRethrowsPCEFromComputation() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ProcessCanceledException pce = new ProcessCanceledException();
      waitForFuture(ApplicationManager.getApplication().executeOnPooledThread(() -> {
        Assertions.assertThatThrownBy(() -> ReadAction.nonBlocking(() -> {
          throw pce;
        }).executeSynchronously()).isSameAs(pce);
      }));
    });
  }

  @Test
  public void testSyncExecutionKeepsCancellationExceptionFromComputationAsCause() {
    EdtTestUtil.runInEdtAndWait(() -> {
      CancellationException ce = new CancellationException();
      waitForFuture(ApplicationManager.getApplication().executeOnPooledThread(() -> {
        Assertions.assertThatThrownBy(() -> ReadAction.nonBlocking(() -> {
          throw ce;
        }).executeSynchronously()).isInstanceOf(ProcessCanceledException.class).cause().isSameAs(ce);
      }));
    });
  }

  @PerformanceUnitTest
  @Test
  public void testCancellationPerformance() {
    EdtTestUtil.runInEdtAndWait(() -> {
      Benchmark.newBenchmark("NBRA cancellation", () -> {
        WriteAction.run(() -> {
          for (int i = 0; i < 100_000; i++) {
            ReadAction.nonBlocking(() -> {}).coalesceBy(this).submit(AppExecutorUtil.getAppExecutorService()).cancel();
          }
        });
      }).runAsStressTest().start(NonBlockingReadActionTest.class.getName() + ".testCancellationPerformance - NBRA cancellation");
    });
  }

  @Test
  public void testExceptionInsideAsyncComputationIsLogged() throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      BoundedTaskExecutor executor = (BoundedTaskExecutor)AppExecutorUtil.createBoundedApplicationPoolExecutor("TestExceptionInsideAsyncComputationIsLogged", 10);
      Callable<Object> throwUOE = () -> {
        throw new UnsupportedOperationException();
      };

      watchLoggedExceptions(loggedError -> {
        CancellablePromise<Object> promise = ReadAction.nonBlocking(throwUOE).submit(executor);
        assertLogsAndThrowsUOE(promise, loggedError, executor);

        promise = ReadAction.nonBlocking(throwUOE).submit(executor);
        promise.onProcessed(_ -> {});
        assertLogsAndThrowsUOE(promise, loggedError, executor);

        promise = ReadAction.nonBlocking(throwUOE).submit(executor).onProcessed(_ -> {});
        assertLogsAndThrowsUOE(promise, loggedError, executor);

        promise = ReadAction.nonBlocking(throwUOE).submit(AppExecutorUtil.getAppExecutorService());
        promise.onError(_ -> {});
        assertLogsAndThrowsUOE(promise, loggedError, executor);

        promise = ReadAction.nonBlocking(throwUOE).submit(AppExecutorUtil.getAppExecutorService()).onError(_ -> {});
        assertLogsAndThrowsUOE(promise, loggedError, executor);
      });
    });
  }

  @Test
  public void testDoNotLogSyncExceptions() {
    EdtTestUtil.runInEdtAndWait(() -> {
      watchLoggedExceptions(loggedError -> {
        // unchecked is rethrown
        assertThrows(UnsupportedOperationException.class, () -> ReadAction.nonBlocking(() -> {
          throw new UnsupportedOperationException();
        }).executeSynchronously());
        assertNull(loggedError.get());

        // checked is wrapped
        assertThrows(ExecutionException.class, () -> ReadAction.nonBlocking(() -> {
          throw new IOException();
        }).executeSynchronously());
        assertNull(loggedError.get());
      });
    });
  }

  @Test
  public void testSyncExecutionDeliversFailureUnderBlockingJob() {
    EdtTestUtil.runInEdtAndWait(() -> {
      CompletableJob blockingJob = JobKt.Job(null);
      watchLoggedExceptions(loggedError -> {
        ThreadContext.installThreadContext(ThreadContext.currentThreadContext().plus(new BlockingJob(blockingJob)), true, () -> {
          assertThrows(UnsupportedOperationException.class, () -> ReadAction.nonBlocking(() -> {
            throw new UnsupportedOperationException();
          }).executeSynchronously());
          return Unit.INSTANCE;
        });
        assertNull(loggedError.get());
      });
      blockingJob.complete();
      assertFalse(blockingJob.isCancelled(), "the blocking job must not be canceled by a delivered sync failure");
    });
  }

  private static void watchLoggedExceptions(Consumer<? super AtomicReference<Throwable>> runnable) {
    AtomicReference<Throwable> loggedError = new AtomicReference<>();
    LoggedErrorProcessor.executeWith(new LoggedErrorProcessor() {
      @Override
      public @NotNull Set<Action> processError(@NotNull String category, @NotNull String message, String @NotNull [] details, @Nullable Throwable t) {
        assertNotNull(t);
        loggedError.set(t);
        return Action.NONE;
      }
    }, ()->runnable.accept(loggedError));
  }

  private static void assertLogsAndThrowsUOE(CancellablePromise<Object> promise, AtomicReference<Throwable> loggedError, BoundedTaskExecutor executor) {
    Throwable cause = null;
    try {
      waitForFuture(promise);
    }
    catch (Throwable e) {
      cause = ExceptionUtil.getRootCause(e);
    }
    assertInstanceOf(UnsupportedOperationException.class, cause);
    try {
      executor.waitAllTasksExecuted(1, TimeUnit.SECONDS);
    }
    catch (ExecutionException | InterruptedException | TimeoutException e) {
      throw new RuntimeException(e);
    }
    assertSame(cause, loggedError.getAndSet(null));
  }

  @Test
  public void testTryAgainOnServiceNotReadyException() {
    EdtTestUtil.runInEdtAndWait(() -> {
      AtomicInteger count = new AtomicInteger();
      Callable<String> computation = () -> {
        if (count.incrementAndGet() < 10) {
          throw new ServiceNotReadyException();
        }
        return "x";
      };

      CancellablePromise<String> future1 = ReadAction.nonBlocking(computation).submit(AppExecutorUtil.getAppExecutorService());
      assertEquals("x", PlatformTestUtil.waitForFuture(future1, 1000));
      assertEquals(10, count.get());

      count.set(0);
      Future<String> future2 = ApplicationManager.getApplication().executeOnPooledThread(
        () -> ReadAction.nonBlocking(computation).executeSynchronously());
      assertEquals("x", PlatformTestUtil.waitForFuture(future2, 1000));
      assertEquals(10, count.get());
    });
  }

  @Test
  public void testReportTooManyUnboundedCalls(@TestDisposable @NotNull Disposable disposable) throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      DefaultLogger.disableStderrDumping(disposable);
      TestLoggerKt.rethrowLoggedErrorsIn(() -> {
        assertThrowsWithMessage(Throwable.class, SubmissionTracker.ARE_CURRENTLY_ACTIVE, () -> {
          WriteAction.run(() -> {
            for (int i = 0; i < 1000; i++) {
              ReadAction.nonBlocking(() -> { }).submit(AppExecutorUtil.getAppExecutorService());
            }
          });
        });
      });
    });
  }

  @Test
  public void test_honor_all_disposables() throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      for (int i = 0; i < 2; i++) {
        Disposable[] parents = {Disposer.newDisposable("1"), Disposer.newDisposable("2")};
        Disposer.dispose(parents[i]);
        try {
          NonBlockingReadAction<String> nbra = ReadAction
            .nonBlocking(() -> {
              fail();
              return "a";
            });
          for (Disposable parent : parents) {
            nbra = nbra.expireWith(parent);
          }
          CancellablePromise<String> promise = nbra.submit(AppExecutorUtil.getAppExecutorService());
          assertTrue(promise.isCancelled());
          assertNull(promise.get());
        }
        finally {
          Disposer.dispose(parents[1 - i]);
        }
      }
    });
  }

  @Test
  public void test_submit_doesNot_fail_without_readAction_when_parent_isDisposed(@NotNull TestInfo testInfo) throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      try (ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(StringUtil.capitalize(testInfo.getTestMethod().orElseThrow().getName()), 1000)) {
        for (int i = 0; i < 50; i++) {
          List<Disposable> parents = IntStream.range(0, 100).mapToObj(_ -> Disposer.newDisposable()).toList();
          List<Future<?>> futures = new ArrayList<>();
          for (Disposable parent : parents) {
            futures.add(executor.submit(() -> ReadAction.nonBlocking(() -> {
            }).expireWith(parent).submit(executor).get()));
            futures.add(executor.submit(() -> {
              try {
                ReadAction.nonBlocking(() -> {
                }).expireWith(parent).executeSynchronously();
              }
              catch (ProcessCanceledException ignore) {
              }
            }));
          }
          parents.forEach(Disposer::dispose);

          ConcurrencyUtil.getAll(50, TimeUnit.SECONDS, futures);
        }
      }
    });
  }

  @Test
  public void testSubmitDoesNotFailWhenParentsAreDisposedConcurrently(@NotNull TestInfo testInfo) throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      try (ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(StringUtil.capitalize(testInfo.getTestMethod().orElseThrow().getName()), 1000)) {
        for (int i = 0; i < 5000; i++) {
          List<Future<?>> futures = new ArrayList<>();
          for (int j = 0; j < 100; j++) {
            CheckedDisposable parent = Disposer.newCheckedDisposable();
            CheckedDisposable parent2 = Disposer.newCheckedDisposable();
            futures.add(executor.submit(() -> ReadAction.nonBlocking(() -> {}).expireWith(parent).expireWith(parent2).submit(executor).get()));
            futures.add(executor.submit(() -> {
              try {
                ReadAction.nonBlocking(() -> {}).expireWith(parent).expireWith(parent2).executeSynchronously();
              }
              catch (ProcessCanceledException ignore) {
              }
            }));
            futures.add(executor.submit(() -> Disposer.dispose(parent)));
            futures.add(executor.submit(() -> Disposer.dispose(parent2)));
          }
          ConcurrencyUtil.getAll(50, TimeUnit.SECONDS, futures);
        }
      }
    });
  }

  @Test
  public void test_executeSynchronously_doesNot_return_null_with_not_nullable_callable(@NotNull TestInfo testInfo) {
    EdtTestUtil.runInEdtAndWait(() -> {
      try (ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(StringUtil.capitalize(testInfo.getTestMethod().orElseThrow().getName()), 1000)) {
        for (int i = 0; i < 50; i++) {
          List<Disposable> disposables = IntStream.range(0, 100).mapToObj(_ -> Disposer.newDisposable()).toList();
          List<Future<?>> futuresList = new ArrayList<>();
          for (Disposable disposable : disposables) {
            futuresList.add(executor.submit(() -> {
              try {
                Boolean value = ReadAction.nonBlocking(() -> {
                  return Boolean.TRUE;
                }).expireWith(disposable).executeSynchronously();
                assertNotNull(value);
              }
              catch (ProcessCanceledException e) {
                //valid outcome
              }
            }));
          }
          disposables.forEach(Disposer::dispose);

          futuresList.forEach(f -> PlatformTestUtil.waitForFuture(f, 50_000));
        }
      }
    });
  }

  @Test
  public void testOurTasksByEqualityMapMustNotLeakItsTaskEvenWhenTheirEqualityObjectsHaveHorribleEqualsHashCode()
    throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {

      class MyHorribleEquality {
        private static final AtomicInteger screwYouHash = new AtomicInteger();
        @Override
        public int hashCode() {
          return screwYouHash.incrementAndGet();
        }

        @Override
        public boolean equals(Object obj) {
          return false;
        }
      }

      MyHorribleEquality equality = new MyHorribleEquality();
      CancellablePromise<Void> f1 = ReadAction.nonBlocking(() -> {}).coalesceBy(equality).submit(AppExecutorUtil.getAppExecutorService());
      CancellablePromise<Void> f2 = ReadAction.nonBlocking(() -> {}).coalesceBy(equality).submit(AppExecutorUtil.getAppExecutorService());
      f2.get();
      f1.get();
      LeakHunter.checkLeak(NonBlockingReadActionImpl.getTasksByEquality(), MyHorribleEquality.class);
    });
  }

  @Test
  public void testNonBlockingReadActionDoesNotRunSynchronousReadActionOnCreationToAvoidDeadlock(@TestDisposable @NotNull Disposable disposable) {
    EdtTestUtil.runInEdtAndWait(() -> {
      AtomicReference<CancellablePromise<Integer>> promise = new AtomicReference<>();
      AtomicReference<Future<?>> future = new AtomicReference<>();
      ApplicationManager.getApplication().runWriteAction(() -> {
        future.set(ApplicationManager.getApplication().executeOnPooledThread(() -> {
          promise.set(ReadAction.nonBlocking(() -> 1)
                        .expireWith(disposable)
                        .submit(AppExecutorUtil.getAppExecutorService()));
        }));
        // must be able to schedule NBRA even when EDT is blocked
        try {
          future.get().get();
        }
        catch (Exception e) {
          throw new RuntimeException(e);
        }
      });
      while (!promise.get().isDone()) {
        UIUtil.dispatchAllInvocationEvents(); // NBRA invokeLaters when sensed there's pending write action
      }
    });
  }

  @Test
  public void testSyncrhonousNbraCanBeCanceledByExpireWith() {
    EdtTestUtil.runInEdtAndWait(() -> {
      Disposable d = Disposer.newDisposable();
      CompletableFuture<?> readActionCanStart = new CompletableFuture<>();
      CompletableFuture<?> writeActionCanFinish = new CompletableFuture<>();
      Future<?> f = ApplicationManager.getApplication().executeOnPooledThread(() -> {
        readActionCanStart.join();
        try {
          ReadAction.nonBlocking(() -> { }).expireWith(d).executeSynchronously();
        } catch (Throwable e) {
          writeActionCanFinish.complete(null);
          throw e;
        }
        Assertions.fail("Read action should not complete successfully");
      });
      WriteAction.run(() -> {
        readActionCanStart.complete(null);
        try {
          Thread.sleep(10);
        } catch (InterruptedException e) {
          throw new RuntimeException(e);
        }
        Disposer.dispose(d);
        writeActionCanFinish.join();
      });
      try {
        f.get();
      }
      catch (InterruptedException | ExecutionException e) {
        throw new RuntimeException(e);
      }
    });
  }

  /**
   * Checks that the code throws the exception with the message part. A logged error that wraps the exception counts too.
   */
  private static void assertThrowsWithMessage(@NotNull Class<? extends Throwable> exceptionClass,
                                              @Nullable String expectedErrorMsgPart,
                                              @NotNull ThrowableRunnable<?> runnable) {
    Throwable thrown = null;
    try {
      runnable.run();
    }
    catch (Throwable e) {
      thrown = e;
      while (thrown instanceof TestLoggerFactory.TestLoggerAssertionError && thrown.getCause() != null) {
        thrown = thrown.getCause();
      }
    }
    assertNotNull(thrown, "'" + exceptionClass.getName() + "' must have been thrown, but the computation completed successfully instead");
    assertInstanceOf(exceptionClass, thrown);
    if (expectedErrorMsgPart != null) {
      String message = ObjectUtils.notNull(thrown.getMessage(), "");
      assertTrue(message.contains(expectedErrorMsgPart),
                 thrown.getClass() + " message was expected to contain '" + expectedErrorMsgPart + "', but got: '" + message + "'");
    }
  }
}