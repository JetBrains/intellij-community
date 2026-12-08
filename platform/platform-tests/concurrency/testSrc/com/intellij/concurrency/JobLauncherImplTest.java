/*
 * Copyright 2000-2016 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.concurrency;

import com.intellij.codeInsight.daemon.impl.DaemonProgressIndicator;
import com.intellij.diagnostic.ThreadDumper;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.util.ProgressIndicatorBase;
import com.intellij.openapi.progress.util.ProgressIndicatorUtils;
import com.intellij.openapi.progress.util.ProgressWrapper;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.EmptyRunnable;
import com.intellij.openapi.util.RecursionGuard;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestFrameworkUtil;
import com.intellij.testFramework.Timings;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.Processor;
import com.intellij.util.TestTimeOut;
import com.intellij.util.ThrowableRunnable;
import com.intellij.util.TimeoutUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.concurrency.EdtScheduledExecutorService;
import com.intellij.util.concurrency.Semaphore;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.InvocationInterceptor;
import org.junit.jupiter.api.extension.ReflectiveInvocationContext;
import org.junit.jupiter.api.extension.RegisterExtension;

import javax.swing.SwingUtilities;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@SuppressWarnings("SuspiciousPackagePrivateAccess")
@TestApplication
public class JobLauncherImplTest {
  private static final Logger LOG = Logger.getInstance(JobLauncherImplTest.class);
  private static final AtomicInteger COUNT = new AtomicInteger();
  private ForkJoinPool myPool;
  private JobLauncherImpl myJobLauncher;
  private TestTimeOut t;

  @RegisterExtension
  static final InvocationInterceptor stressModeInterceptor = new InvocationInterceptor() {
    @Override
    public void interceptTestMethod(@NotNull Invocation<Void> invocation,
                                    @NotNull ReflectiveInvocationContext<Method> invocationContext,
                                    @NotNull ExtensionContext extensionContext) throws Throwable {
      boolean isStressTest = TestFrameworkUtil.isStressTest(invocationContext.getExecutable().getName(), extensionContext.getRequiredTestClass());
      ApplicationManagerEx.runInStressTest(isStressTest, () -> invocation.proceed());
    }
  };

  @BeforeEach
  void setUp(@TestDisposable @NotNull Disposable disposable) {
    COUNT.set(0);
    t = TestTimeOut.setTimeout(2, TimeUnit.MINUTES);
    myPool = new ForkJoinPool(4);
    Disposer.register(disposable, myPool::close);
    myJobLauncher = new JobLauncherImpl(myPool, myPool.getParallelism());
  }

  @Test
  public void testProcessQueueWorksWithSingleThreadPool() {
    String tombStone = "tombStone";
    ArrayBlockingQueue<String> queue = new ArrayBlockingQueue<>(2);
    queue.add("item");
    queue.add(tombStone);
    ArrayList<String> processed = new ArrayList<>();

    try (ForkJoinPool pool = new ForkJoinPool(1)) {
      boolean result = new JobLauncherImpl(pool, pool.getParallelism()).processQueue(
        queue,
        new ConcurrentLinkedQueue<>(),
        new EmptyProgressIndicator(),
        tombStone,
        item -> {
          processed.add(item);
          return true;
        });

      assertTrue(result);
      assertEquals(List.of("item"), processed);
    }
  }

  @Test
  public void testSingleConfiguredWorkerRunsProcessorsOnCaller() {
    JobLauncherImpl launcher = new JobLauncherImpl(myPool, 1);
    Thread caller = Thread.currentThread();
    List<Integer> processed = new ArrayList<>();
    assertTrue(ProgressManager.getInstance().runProcess(() -> launcher.processConcurrentlyAsync(List.of(1, 2), item -> {
      assertSame(caller, Thread.currentThread());
      processed.add(item);
      return true;
    }, () -> assertTrue(processed.isEmpty())), new EmptyProgressIndicator()));
    assertEquals(List.of(1, 2), processed);

    Integer tombStone = 3;
    processed.clear();
    assertTrue(launcher.processQueue(new LinkedBlockingQueue<>(List.of(1, 2, tombStone)), new ConcurrentLinkedQueue<>(),
                                    new EmptyProgressIndicator(), tombStone, item -> {
      assertSame(caller, Thread.currentThread());
      processed.add(item);
      return true;
    }));
    assertEquals(List.of(1, 2), processed);
  }

  @PerformanceUnitTest
  @Test
  public void testUnbalancedCpuWorkPerformance() {
    int N = 10_000;
    List<Integer> things = new ArrayList<>(N);
    int sum = 0;
    for (int i = 0; i < N; i++) {
      int v = i < N-50 ? 1 : 1000;
      things.add(v);
      sum += v;
    }
    //noinspection PointlessArithmeticExpression
    assertEquals((N-50)*1 + 50*1000, sum);

    int iterationsPerUnit = 10_000;
    long shortResult = computeWorkItem(1, iterationsPerUnit);
    long longResult = computeWorkItem(1000, 1000 * iterationsPerUnit);
    Processor<Integer> processor = weight -> {
      assertEquals(weight == 1 ? shortResult : longResult, computeWorkItem(weight, weight * iterationsPerUnit));
      COUNT.incrementAndGet();
      return true;
    };
    long sequentialElapsed = TimeoutUtil.measureExecutionTime(() -> things.forEach(processor::process));
    COUNT.set(0);
    long elapsed = TimeoutUtil.measureExecutionTime(() ->
      assertTrue(ProgressManager.getInstance().runProcess(
        () -> myJobLauncher.invokeConcurrentlyUnderContextProgress(things, processor),
        new ProgressIndicatorBase())));
    assertEquals(N, COUNT.get());
    int parallelism = Math.min(myPool.getParallelism(), Runtime.getRuntime().availableProcessors());
    long expected = sequentialElapsed / parallelism;
    String message = "Elapsed: " + elapsed + "; expected: " + expected + "; parallelism=" + myPool.getParallelism() +
                     "; sequential: " + sequentialElapsed +
                     "; current cores=" + Runtime.getRuntime().availableProcessors();
    assertTrue(elapsed <= 2 * expected, message);
  }

  private volatile Throwable exception;
  @Test
  public void testSplitsHugeCpuWorkAndWaitsForCompletionStress() throws Throwable {
    int N = Timings.adjustAccordingToMySpeed(20_000, true);
    List<Integer> items = IntStream.range(0, N).boxed().toList();
    long[] expected = new long[N];
    for (int i = 0; i < N; i++) {
      expected[i] = computeWorkItem(i);
    }
    long[] results = new long[N];
    AtomicBoolean finished = new AtomicBoolean();

    boolean ok = ProgressManager.getInstance().runProcess(
      () -> myJobLauncher.invokeConcurrentlyUnderContextProgress(items, item -> {
        try {
          if (finished.get()) {
            throw new RuntimeException();
          }
          results[item] = computeWorkItem(item);
          COUNT.incrementAndGet();
          if (finished.get()) {
            throw new RuntimeException();
          }
        }
        catch (Exception e) {
          exception = e;
        }
        return true;
      }),
      new EmptyProgressIndicator());
    assertTrue(ok);
    finished.set(true);
    if (exception != null) throw exception;
    assertEquals(N, COUNT.get());
    assertArrayEquals(expected, results, "The processors produced incorrect results");
  }

  private static long computeWorkItem(int item) {
    return computeWorkItem(item, 100_000);
  }

  private static long computeWorkItem(int item, int iterations) {
    long value = item + 1;
    for (int i = 0; i < iterations; i++) {
      value = Long.rotateLeft(value * 6364136223846793005L + 1, 7);
    }
    return value;
  }

  @Test
  public void testProcessesAllCpuWorkItemsStress() throws Throwable {
    int N = Timings.adjustAccordingToMySpeed(1000, true);
    List<Integer> list = IntStream.range(0, N).boxed().toList();
    long[] expected = new long[N];
    for (int i = 0; i < N; i++) {
      expected[i] = computeWorkItem(i);
    }
    long[] results = new long[N];
    for (int i = 0; i<10 && checkTestTimeout(i); i++) {
      COUNT.set(0);
      Arrays.fill(results, 0);
      logElapsed(() ->
        ProgressManager.getInstance().runProcess(() -> {
          myJobLauncher.invokeConcurrentlyUnderContextProgress(list, item -> {
            results[item] = computeWorkItem(item);
            COUNT.incrementAndGet();
            return true;
          });
        }, new EmptyProgressIndicator()));
      if (exception != null) throw exception;
      assertEquals(list.size(), COUNT.get());
      assertArrayEquals(expected, results, "The processors produced incorrect results");
    }
  }

  private static void logElapsed(@NotNull Runnable r) {
    long ms = TimeoutUtil.measureExecutionTime(() -> r.run());
    LOG.debug("Elapsed: " + ms + "ms");
  }

  @Test
  public void testJobUtilRecursiveStress() {
    int N = Timings.adjustAccordingToMySpeed(40, true);
    List<String> list = Collections.nCopies(N, null);
    for (int i = 0; i<10 && checkTestTimeout(i); i++) {
      COUNT.set(0);
      logElapsed(() ->
        ProgressManager.getInstance().runProcess(() -> {
          myJobLauncher.invokeConcurrentlyUnderContextProgress(list, _ -> {
            myJobLauncher.invokeConcurrentlyUnderContextProgress(list, _ -> {
              COUNT.incrementAndGet();
              return true;
            });
            return true;
          });
        }, new EmptyProgressIndicator()));
      assertEquals(list.size()*list.size(), COUNT.get());
    }
  }

  @Test
  public void testCorrectProgressAndReadAction() throws Throwable {
    checkProgressAndReadAction(Collections.singletonList(null), new DaemonProgressIndicator(), true);
    checkProgressAndReadAction(Collections.singletonList(null), new DaemonProgressIndicator(), false);
    checkProgressAndReadAction(Collections.emptyList(), new DaemonProgressIndicator(), true);
    checkProgressAndReadAction(Collections.emptyList(), new DaemonProgressIndicator(), false);
    checkProgressAndReadAction(Arrays.asList(new Object(), new Object()), new DaemonProgressIndicator(), true);
    checkProgressAndReadAction(Arrays.asList(new Object(), new Object()), new DaemonProgressIndicator(), false);
    checkProgressAndReadAction(Arrays.asList(new Object(), new Object()), new DaemonProgressIndicator(), false);
  }

  private void checkProgressAndReadAction(@NotNull List<Object> objects,
                                          @NotNull DaemonProgressIndicator progress,
                                          boolean runInReadAction) throws Throwable {
    ReadAction.runBlocking(()->ProgressManager.getInstance().runProcess(() -> {
      myJobLauncher.invokeConcurrentlyUnderContextProgress(objects, _ -> {
        ThrowableRunnable<RuntimeException> runnable = () -> {
            try {
              // in general, we know nothing about the current thread since FJP can help other tasks to execute while in the current context
              ProgressIndicator original = ProgressWrapper.unwrapAll(ProgressManager.getInstance().getProgressIndicator());
              assertSame(progress, original);
              // there can be read access even if we didn't ask for it (e.g., when the task under read action steals others work)
              assertTrue(!runInReadAction || ApplicationManager.getApplication().isReadAccessAllowed());
            }
            catch (Throwable e) {
              exception = e;
            }
        };
        if (runInReadAction) {
          ReadAction.runBlocking(runnable);
        }
        else {
          runnable.run();
        }

        return true;
      });
    }, progress));
    if (exception != null) throw exception;
  }

  private static class MyException extends RuntimeException {
    private MyException(String msg) {
      super(msg);
    }
  }
  @Test
  public void testThrowExceptionInProcessorMustBubbleUpToInvokeConcurrently() {
    checkExceptionBubblesUp(new RuntimeException("myMsg"));
    checkExceptionBubblesUp(new MyException("myMsg"));
    checkExceptionBubblesUp(new Error("myMsg"));
    checkExceptionBubblesUp(new IncorrectOperationException("myMsg"));
    //checkExceptionBubblesUp(new ProcessCanceledException());
  }

  private void checkExceptionBubblesUp(@NotNull Throwable ex) {
    COUNT.set(0);
    assertTrue(ex.getMessage().contains("myMsg"));
    List<Object> objects = Collections.nCopies(100_000, null);
    assertThatThrownBy(() ->
      ProgressManager.getInstance().runProcess(() -> {
        myJobLauncher.invokeConcurrentlyUnderContextProgress(objects, _ -> {
          if (COUNT.incrementAndGet() == 10_000) {
            LOG.debug("PCE");
            if (ex instanceof Error) {
              throw (Error)ex;
            }
            else {
              throw (RuntimeException)ex;
            }
          }
          return true;
        });
      }, new EmptyProgressIndicator())).isInstanceOf(ex.getClass()).hasMessageContaining("myMsg");
  }

  @Test
  public void testIndicatorCancelMustEnsuePCE() {
    ProgressIndicator progress = new DaemonProgressIndicator();
    assertThrows(ProcessCanceledException.class, () ->
      ProgressManager.getInstance().runProcess(() -> {
        myJobLauncher.invokeConcurrentlyUnderContextProgress(Collections.nCopies(100_000, null), _ -> {
          if (COUNT.incrementAndGet() == 10_000) {
            progress.cancel();
          }
          return true;
        });
      }, progress));
    assertTrue(progress.isCanceled());
  }

  @Test
  public void testReturnFalseFromProcessorMustLeadToReturningFalseFromInvokeConcurrently() {
    List<Object> objects = Collections.nCopies(100_000, null);
    boolean success = ProgressManager.getInstance().runProcess(
      () -> myJobLauncher.invokeConcurrentlyUnderContextProgress(objects, _ -> COUNT.incrementAndGet() != 10_000),
      new EmptyProgressIndicator());
    assertFalse(success);
  }

  @Test
  public void testCompletesEvenIfCannotGrabReadAction() {
    List<Object> objects = Collections.nCopies(1_000_000, null);
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> {
      ProgressManager.getInstance().runProcess(() -> {
        boolean success =
          myJobLauncher.invokeConcurrentlyUnderContextProgress(objects, _ -> {
            COUNT.incrementAndGet();
            return true;
          });
        assertTrue(success);
        assertEquals(objects.size(), COUNT.get());
      }, new EmptyProgressIndicator());
    }));
  }

  @Test
  public void testRecursiveCpuWorkCancellation() {
    List<Integer> list = IntStream.range(0, 100).boxed().collect(Collectors.toList());
    long[] expected = new long[list.size()];
    for (int i = 0; i < expected.length; i++) {
      expected[i] = computeWorkItem(i);
    }
    for (int i = 0; i<10 && checkTestTimeout(i); i++) {
      int fingerPrint = i;
      COUNT.set(0);
      LOG.debug("--- " + i+"; fingerPrint="+fingerPrint+"; COUNT="+COUNT);
      boolean[] success = new boolean[1];
      logElapsed(() ->
        assertThatThrownBy(() -> {
          success[0] = ProgressManager.getInstance().runProcess(
            () -> myJobLauncher.invokeConcurrentlyUnderContextProgress(list, ind -> {
              boolean nestedSuccess = myJobLauncher.invokeConcurrentlyUnderContextProgress(list, nestedInd -> {
                                assertEquals(expected[nestedInd], computeWorkItem(nestedInd));
                                if (COUNT.incrementAndGet() % 1024 == 0) {
                                  LOG.debug("throw myMsg ind=" + ind + "; nestedInd=" + nestedInd+"; fingerPrint="+fingerPrint+"; COUNT="+COUNT);
                                  throw new MyException("myMsg"+fingerPrint+"; COUNT="+COUNT);
                                }
                                return true;
                              });
              LOG.debug("nestedSuccess: " + nestedSuccess + "; ind:" + ind+"; fingerPrint="+fingerPrint+"; COUNT="+COUNT);
              return true;
            }),
            new EmptyProgressIndicator());
        }).isInstanceOf(MyException.class).hasMessageContaining("myMsg"));
      assertFalse(success[0]);
    }
  }

  @Test
  public void testSubmittedJobsCompleteAfterRelease() throws Exception {
    CountDownLatch jobsStarted = new CountDownLatch(myPool.getParallelism());
    CountDownLatch releaseJobs = new CountDownLatch(1);
    AtomicBoolean followingJobRan = new AtomicBoolean();
    List<Job> jobs = new ArrayList<>();
    try {
      for (int i = 0; i < myPool.getParallelism(); i++) {
        jobs.add(myJobLauncher.submitToJobThread(() -> {
          jobsStarted.countDown();
          awaitOrFail(releaseJobs);
        }, null));
      }
      assertTrue(jobsStarted.await(10, TimeUnit.SECONDS), "The jobs did not start");
      jobs.add(myJobLauncher.submitToJobThread(() -> followingJobRan.set(true), null));
      releaseJobs.countDown();
      for (Job job : jobs) {
        assertTrue(job.waitForCompletion(10_000), "The job did not finish: " + job);
      }
      assertTrue(followingJobRan.get());
    }
    finally {
      releaseJobs.countDown();
      cancelAndWait(jobs);
    }
  }

  private static void cancelAndWait(List<? extends Job> jobs) throws Exception {
    for (Job job : jobs) {
      job.cancel();
    }
    for (Job job : jobs) {
      try {
        job.waitForCompletion(100_000);
      }
      catch (ProcessCanceledException ignored) {
      }
    }
  }

  @Test
  public void testCpuWorkReturningFalseDoesNotCrashOtherProcessorsStress() {
    AtomicInteger processed = new AtomicInteger();
    long[] expected = new long[3];
    for (int i = 0; i < expected.length; i++) {
      expected[i] = computeWorkItem(i);
    }
    Processor<String> processor = _ -> {
      int next = processed.incrementAndGet();
      for (int i = 0; i < next % 4; i++) {
        assertEquals(expected[i], computeWorkItem(i));
        ProgressManager.checkCanceled();
      }
      return next % 100 != 0;
    };
    int N = Timings.adjustAccordingToMySpeed(10_000, true);
    for (int i = 0; i<100 && checkTestTimeout(i); i++) {
      processed.set(0);
      ProgressIndicator indicator = new ProgressIndicatorBase();
      boolean result = ProgressManager.getInstance().runProcess(
        () -> myJobLauncher.invokeConcurrentlyUnderContextProgress(Collections.nCopies(N, ""), processor), indicator);
      assertFalse(indicator.isCanceled());
      assertFalse(result);
    }
  }

  @Test
  public void testTasksRunEvenWhenReadActionIsHardToGetStress() throws Exception {
    Processor<String> processor = _ -> {
      ApplicationManager.getApplication().assertReadAccessAllowed();
      return true;
    };
    int N = Timings.adjustAccordingToMySpeed(300, true);
    for (int i = 0; i<10 && checkTestTimeout(i); i++) {
      COUNT.set(0);
      ProgressIndicator indicator = new EmptyProgressIndicator();
      AtomicBoolean runReads = new AtomicBoolean(true);
      Semaphore startedReads = new Semaphore(1);
      Future<?> future = ApplicationManager.getApplication().executeOnPooledThread(() -> {
        startedReads.up();
        while (runReads.get() && checkTestTimeout(this)) {
          ReadAction.runBlocking(() ->
            ProgressManager.getInstance().runProcess(() -> {
              myJobLauncher.invokeConcurrentlyUnderContextProgress(Collections.nCopies(N, ""), processor);
            }, indicator));
          assertFalse(indicator.isCanceled());
        }
      });
      startedReads.waitFor();
      EdtTestUtil.runInEdtAndWait(() -> {
        for (int k=0; k<N; k++) {
          ApplicationManager.getApplication().runWriteAction(() -> {
            COUNT.incrementAndGet();
          });
        }
      });
      runReads.set(false);
      future.get();
      assertEquals(N, COUNT.get());
    }
  }

  // create bounded queue and spawn producer which fills this queue with elements
  // spawn consumer which calls JobLauncherImpl.processQueue() for that queue,
  // stress EDT with periodic write actions and check that processQueue() doesn't lose elements due to
  // constant PCEs and multiple restarts
  @Test
  public void testProcessInOrderWorksEvenWhenReadActionIsHardToGetStress() throws Exception {
    String TOMB_STONE = "TOMB_STONE";
    // schedule huge number of write actions interrupting processQueue
    Future<?> interrupts = EdtScheduledExecutorService.getInstance().scheduleWithFixedDelay(() ->
        WriteAction.run(() -> { }), 1, 1, TimeUnit.MICROSECONDS);
    for (int i = 0; i<10 && checkTestTimeout(i); i++) {
      BlockingQueue<String> queue = new ArrayBlockingQueue<>(10);
      int N_ELEMENTS = 10000;
      COUNT.set(0);
      Future<?> supplyFuture = supplyElementsInBatchesInBackground(queue, N_ELEMENTS, TOMB_STONE);
      Queue<String> failedQueue = new LinkedBlockingQueue<>();
      Future<?> background = AppExecutorUtil.getAppExecutorService().submit(() -> processQueueInBackground(TOMB_STONE, queue, failedQueue));
      while (!background.isDone() && checkTestTimeout(i)) {
        EdtTestUtil.runInEdtAndWait(() -> UIUtil.dispatchAllInvocationEvents());
      }
      supplyFuture.get();
      assertEquals(COUNT.get(), N_ELEMENTS);
    }
    interrupts.cancel(true);
    while (!interrupts.isDone() && checkTestTimeout(this)) {
      EdtTestUtil.runInEdtAndWait(() -> UIUtil.dispatchAllInvocationEvents());
    }
  }

  private void processQueueInBackground(@NotNull String TOMB_STONE, @NotNull BlockingQueue<String> queue, @NotNull Queue<String> failedQueue) {
    while (true) {
      Disposable disposable = Disposer.newDisposable();
      ProgressIndicator wrapper = new DaemonProgressIndicator();
      try {
        // avoid "attach listener"/"write action" race
        ReadAction.runBlocking(() -> {
          wrapper.start();
          ProgressIndicatorUtils.forceWriteActionPriority(wrapper, disposable);
          // there is a chance we are racing with write action, in which case just registered listener might not be called, retry.
          if (ApplicationManagerEx.getApplicationEx().isWriteActionPending()) {
            throw new ProcessCanceledException();
          }
        });
        // use wrapper here to cancel early when write action start but do not affect the original indicator
        myJobLauncher.processQueue(queue, failedQueue, wrapper, TOMB_STONE, _ -> {
          ReadAction.runBlocking(() -> {
            ProgressManager.checkCanceled();
            //TimeoutUtil.sleep(1);
            ProgressManager.checkCanceled();
            COUNT.incrementAndGet();
          });
          return true;
        });
        break;
      }
      catch (ProcessCanceledException e) {
        // wait for write action to complete
        ApplicationManager.getApplication().runReadAction(EmptyRunnable.getInstance());
      }
      finally {
        Disposer.dispose(disposable);
      }
    }
  }

  @NotNull
  private static Future<?> supplyElementsInBatchesInBackground(@NotNull BlockingQueue<? super String> queue,
                                                               int nElements,
                                                               @NotNull String TOMB_STONE) {
    return AppExecutorUtil.getAppExecutorService().submit(() -> {
      int batch = 10;
      for (int i=0; i<nElements; i+=batch) {
        try {
          for (String s : Collections.nCopies(batch, "")) {
            queue.put(s);
          }
        }
        catch (InterruptedException e) {
          throw new RuntimeException(e);
        }
      }
      try {
        queue.put(TOMB_STONE);
      }
      catch (InterruptedException e) {
        throw new RuntimeException(e);
      }
    });
  }

  @Test
  public void testAfterCancelInTheMiddleOfTheExecutionTaskIsDoneReturnsFalseUntilFinishedStress() throws Exception {
    Random random = new Random();
    for (int i = 0; i<100 && checkTestTimeout(i); i++) {
      AtomicBoolean finished = new AtomicBoolean();
      AtomicBoolean started = new AtomicBoolean();
      Job job = myJobLauncher.submitToJobThread(() -> {
        started.set(true);
        TimeoutUtil.sleep(100);
        finished.set(true);
      }, null);
      assertFalse(job.isDone());
      TimeoutUtil.sleep(random.nextInt(100));
      job.cancel();
      TestTimeOut waitForStart = TestTimeOut.setTimeout(1, TimeUnit.SECONDS);

      while (!started.get() && !waitForStart.isTimedOut() && checkTestTimeout(i)) {
        // need to test cancel() after started
      }
      if (!started.get()) {
        // we are lucky to be able to cancel future before it started executing, nothing interesting
        continue;
      }
      while (checkTestTimeout(i)) {
        boolean isDone = job.isDone();
        boolean isFinished = finished.get();

        // the only forbidden state is isDone == 1, isFinished == 0
        assertFalse(isDone && !isFinished, "isDone:"+isDone+"; isFinished:"+isFinished);
        if (isDone) {
          break;
        }
      }
      cancelAndWait(Collections.singletonList(job));
    }
  }

  // returns true if the current test is still ok
  private boolean checkTestTimeout(Object progress) {
    return !t.timedOut(progress);
  }

  @Test
  public void testJobWaitForTerminationAfterCancelInTheMiddleOfTheExecutionWaitsUntilFinished() throws Exception {
    for (int i = 0; i<100 && checkTestTimeout(i); i++) {
      AtomicBoolean finished = new AtomicBoolean();
      AtomicBoolean started = new AtomicBoolean();
      Job job = myJobLauncher.submitToJobThread(() -> {
        started.set(true);
        TimeoutUtil.sleep(100);
        finished.set(true);
      }, null);
      assertFalse(job.isDone());
      while (!started.get()) {
        assertTrue(checkTestTimeout(i));
      }
      assertTrue(started.get());
      job.cancel();
      assertTrue(job.waitForCompletion(100_000));
      assertTrue(finished.get());
    }
  }

  @Test
  public void testDaemonDoesNotPauseWhenEventDispatcherHasEventsInTheQueueStress() throws Throwable {
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue());
    AtomicInteger jobsStarted = new AtomicInteger();
    final int N_EVENTS = 50;
    int N_JOBS = 10_000 * myPool.getParallelism();
    ProgressIndicator indicator = new DaemonProgressIndicator();

    Job job = myJobLauncher.submitToJobThread(
      () -> ProgressManager.getInstance().runProcess(() -> {
        ReadAction.runBlocking(()->myJobLauncher.invokeConcurrentlyUnderContextProgress(Collections.nCopies(N_JOBS, null), _ -> {
          jobsStarted.incrementAndGet();
          TimeoutUtil.sleep(10);
          return true;
        }));
      }, indicator), null);

    try {
      for (int i = 0; i < N_EVENTS; i++) {
        TestTimeOut n = TestTimeOut.setTimeout(10, TimeUnit.SECONDS);
        int finalI = i;
        //noinspection SSBasedInspection
        SwingUtilities.invokeLater(() -> {
          int jobs0 = jobsStarted.get();
          while (jobsStarted.get() < jobs0 + myPool.getParallelism() && jobsStarted.get() < N_JOBS) {
            if (n.timedOut(finalI)) {
              fail(ThreadDumper.dumpThreadsToString());
              break;
            }
          }
        });
        EdtTestUtil.runInEdtAndWait(() -> UIUtil.dispatchAllInvocationEvents());
      }
    }
    finally {
      indicator.cancel();
      job.cancel();
      while (!job.isDone()) {
        EdtTestUtil.runInEdtAndWait(() -> UIUtil.dispatchAllInvocationEvents());
        job.waitForCompletion(1000);
      }
    }
  }

  @Test
  public void testInvokeConcurrentlyMustBeResponsiveToTheIndicatorCancelWhenWaitsForTheOtherTasksToComplete() throws Exception {
    ProgressIndicator indicator = new DaemonProgressIndicator();
    int N = 100_000;
    AtomicInteger counter = new AtomicInteger();
    CountDownLatch processorStarted = new CountDownLatch(1);
    CountDownLatch cancelCalled = new CountDownLatch(1);
    Job job = myJobLauncher.submitToJobThread(() ->
      ReadAction.runBlocking(()->ProgressManager.getInstance().runProcess(() ->
        assertFalse(myJobLauncher.invokeConcurrentlyUnderContextProgress(Collections.nCopies(N, null), _ -> {
          counter.incrementAndGet();
          processorStarted.countDown();
          awaitOrFail(cancelCalled);
          return true;
        })), indicator)), null);
    try {
      assertTrue(processorStarted.await(10, TimeUnit.SECONDS), "The processor did not start");
      indicator.cancel();
      cancelCalled.countDown();
      assertThrows(ProcessCanceledException.class, () -> job.waitForCompletion(10_000));
      assertTrue(job.isDone());
      assertTrue(counter.get() < N, counter.toString());
    }
    finally {
      indicator.cancel();
      cancelCalled.countDown();
      cancelAndWait(List.of(job));
    }
  }

  @Test
  public void testInvokeConcurrentlyMustBeResponsiveToTheIndicatorCancelWhenWaitsEvenForExtraCoarseGranularTasksStress() throws Exception {
    boolean testedCancellation = false;
    for (int attempt = 0; attempt < 1000 && !testedCancellation; attempt++) {
      DaemonProgressIndicator indicator = new DaemonProgressIndicator();
      CountDownLatch coarseTaskStarted = new CountDownLatch(1);
      CountDownLatch releaseCoarseTask = new CountDownLatch(1);
      CountDownLatch coarseTaskFinished = new CountDownLatch(1);
      AtomicBoolean callerRanCoarseTask = new AtomicBoolean();
      AtomicBoolean cancellationObserved = new AtomicBoolean();
      int coarseTask = 100_000;
      Job job = myJobLauncher.submitToJobThread(() -> {
        Thread callingThread = Thread.currentThread();
        try {
          ReadAction.runBlocking(() -> ProgressManager.getInstance().runProcess(() ->
            myJobLauncher.invokeConcurrentlyUnderContextProgress(List.of(1, 1, 1, coarseTask), delay -> {
              if (delay == coarseTask) {
                boolean ranOnCaller = Thread.currentThread() == callingThread;
                callerRanCoarseTask.set(ranOnCaller);
                coarseTaskStarted.countDown();
                if (!ranOnCaller) {
                  try {
                    releaseCoarseTask.await();
                  }
                  catch (InterruptedException e) {
                    throw new RuntimeException(e);
                  }
                  finally {
                    coarseTaskFinished.countDown();
                  }
                }
              }
              return true;
            }), indicator));
        }
        catch (ProcessCanceledException _) {
          cancellationObserved.set(true);
        }
      }, null);

      boolean childRanCoarseTask = false;
      boolean workerFinished = true;
      try {
        assertTrue(coarseTaskStarted.await(10, TimeUnit.SECONDS), "The coarse task did not start");
        childRanCoarseTask = !callerRanCoarseTask.get();
        if (childRanCoarseTask) {
          indicator.cancel();
          assertTrue(job.waitForCompletion(10_000), "The outer job did not finish");
          assertTrue(cancellationObserved.get(), "The outer job did not observe cancellation");
          testedCancellation = true;
        }
        else {
          assertTrue(job.waitForCompletion(10_000), "The outer job did not finish");
        }
      }
      finally {
        releaseCoarseTask.countDown();
        if (childRanCoarseTask) {
          workerFinished = coarseTaskFinished.await(10, TimeUnit.SECONDS);
        }
        cancelAndWait(List.of(job));
      }
      assertTrue(workerFinished, "The coarse task did not finish");
    }
    assertTrue(testedCancellation, "No child thread executed the coarse task");
  }

  @Test
  public void testInvokeConcurrentlyMustExecuteMultipleTasksConcurrentlyEvenIfOneOfThemIsWildlySlowStress() throws Exception {
    int parallelism = myPool.getParallelism();
    // values higher than this can lead to too coarse tasks in FJP queue which means some of them may contain more than one element which means long-delay task and some short-delay tasks can be scheduled to one chunk which means some of the tasks will not be stolen for a (relatively)long time.
    // so it's a TODO for ApplierCompleter
    int N = 1 << parallelism;
    int longDelay = (int)TimeUnit.MINUTES.toMillis(2);
    Thread caller = Thread.currentThread();
    CountDownLatch slowProcessorsFinished = new CountDownLatch(100);
    for (int i=0; i<100; i++) {
      AtomicInteger executed = new AtomicInteger();
      AtomicBoolean slowProcessorClaimed = new AtomicBoolean();
      CountDownLatch slowProcessorStarted = new CountDownLatch(1);
      DaemonProgressIndicator progress = new DaemonProgressIndicator();
      assertThatThrownBy(() -> {
        TestTimeOut deadline = TestTimeOut.setTimeout(2, TimeUnit.SECONDS);
        ProgressManager.getInstance().runProcess(() -> {
          myJobLauncher.invokeConcurrentlyUnderContextProgress(Collections.nCopies(N, null), _ -> {
            if (Thread.currentThread() == caller) {
              awaitOrFail(slowProcessorStarted);
            }
            boolean slow = slowProcessorClaimed.compareAndSet(false, true);
            try {
              if (slow) {
                assertNotSame(caller, Thread.currentThread(), "The caller must not run the slow processor");
                slowProcessorStarted.countDown();
              }
              int time = slow ? longDelay : 0;
              while ((time -= 100) >= 0) {
                ProgressManager.checkCanceled();
                TimeoutUtil.sleep(100);
                if (deadline.isTimedOut()) {
                  String s = ThreadDumper.dumpThreadsToString();
                  throw new AssertionError("Timed out at " + time + "; parallelism:"+parallelism+"; executed:"+executed+"; threads:\n" + s);
                }
              }

              if (executed.incrementAndGet() >= N - 1) {
                awaitOrFail(slowProcessorStarted);
                throw new MyException("myMsg");
              }
              return true;
            }
            finally {
              if (slow) {
                slowProcessorsFinished.countDown();
              }
            }
          });
        }, progress);
      }).isInstanceOf(MyException.class).hasMessageContaining("myMsg");
    }
    assertTrue(slowProcessorsFinished.await(10, TimeUnit.SECONDS), "The slow processors did not finish");
  }

  @Test
  public void testReturningFalseWaitsForOtherProcessors() throws Exception {
    assertReturningFalseWaitsForOtherProcessors(false);
  }

  @Test
  public void testNestedReturningFalseWaitsForOtherProcessors() throws Exception {
    assertReturningFalseWaitsForOtherProcessors(true);
  }

  @Test
  public void testInterruptingLauncherCancelsRunningProcessors() throws Exception {
    int parallelism = myPool.getParallelism();
    CountDownLatch processorsStarted = new CountDownLatch(parallelism);
    CountDownLatch releaseProcessors = new CountDownLatch(1);
    CountDownLatch processorsFinished = new CountDownLatch(parallelism);
    AtomicReference<ProgressIndicator> processorIndicator = new AtomicReference<>();
    ProgressIndicator indicator = new EmptyProgressIndicator();
    Future<?> future = AppExecutorUtil.getAppExecutorService().submit(() -> {
      try {
        assertThatThrownBy(() -> ProgressManager.getInstance().runProcess(() ->
          myJobLauncher.processConcurrentlyAsync(Collections.nCopies(parallelism, 0), _ -> {
            try {
              processorIndicator.set(ProgressManager.getInstance().getProgressIndicator());
              processorsStarted.countDown();
              awaitOrFail(releaseProcessors);
              ProgressManager.checkCanceled();
              return true;
            }
            finally {
              processorsFinished.countDown();
            }
          }, () -> {
            awaitOrFail(processorsStarted);
            Thread.currentThread().interrupt();
          }), indicator)).isInstanceOf(RuntimeException.class).hasMessageContaining(InterruptedException.class.getName());
      }
      finally {
        assertFalse(Thread.interrupted(), "The wait did not clear the interrupt flag");
      }
    });
    try {
      future.get(30, TimeUnit.SECONDS);
      assertFalse(indicator.isCanceled(), "The launcher canceled the caller's indicator");
      assertTrue(processorIndicator.get().isCanceled(), "The launcher did not cancel its processors");
    }
    finally {
      releaseProcessors.countDown();
      assertTrue(processorsFinished.await(10, TimeUnit.SECONDS), "The processors did not finish");
    }
  }

  private void assertReturningFalseWaitsForOtherProcessors(boolean nested) throws Exception {
    JobLauncherImpl launcher = myJobLauncher;
    CountDownLatch otherStarted = new CountDownLatch(1);
    CountDownLatch falseReturned = new CountDownLatch(1);
    CountDownLatch releaseOther = new CountDownLatch(1);
    AtomicBoolean otherFinished = new AtomicBoolean();
    Future<Boolean> future = AppExecutorUtil.getAppExecutorService().submit(() -> ProgressManager.getInstance().runProcess(() -> {
      BooleanSupplier process = () -> launcher.processConcurrentlyAsync(List.of(false, true), item -> {
        if (item) {
          otherStarted.countDown();
          awaitOrFail(releaseOther);
          otherFinished.set(true);
          return true;
        }
        awaitOrFail(otherStarted);
        falseReturned.countDown();
        return false;
      }, () -> awaitOrFail(falseReturned));
      return nested
             ? launcher.invokeConcurrentlyUnderContextProgress(List.of(0, 1), item -> item != 0 || process.getAsBoolean())
             : process.getAsBoolean();
    }, new EmptyProgressIndicator()));
    try {
      assertTrue(falseReturned.await(10, TimeUnit.SECONDS), "The processor did not return false");
      assertThrows(TimeoutException.class, () -> future.get(100, TimeUnit.MILLISECONDS));
    }
    finally {
      releaseOther.countDown();
      assertFalse(future.get(10, TimeUnit.SECONDS));
    }
    assertTrue(otherFinished.get());
  }
  @Test
  public void testPCEThrownFromProcessorMustPropagateOutwards() {
    List<Integer> ints = IntStream.range(1, 123_271).boxed().collect(Collectors.toList());
    int N = 1000;
    for (int i=0; i<N; i++) {
      assertThrows(ProcessCanceledException.class, () ->
        ProgressManager.getInstance().runProcess(() -> {
          myJobLauncher.invokeConcurrentlyUnderContextProgress(ints, _ -> {
            throw new ProcessCanceledException(new RuntimeException("xxx"));
          });
        }, new DaemonProgressIndicator()));
    }
  }
  @Test
  public void testExceptionThrownFromProcessorMustPropagateOutwards() {
    List<Integer> ints = IntStream.range(1, 123_271).boxed().collect(Collectors.toList());
    int N = 100;
    for (int i=0; i<N; i++) {
      assertThatThrownBy(() ->
        ProgressManager.getInstance().runProcess(() -> {
          myJobLauncher.invokeConcurrentlyUnderContextProgress(ints, _ -> {
            throw new RuntimeException("xxx");
          });
        }, new DaemonProgressIndicator())).isInstanceOf(RuntimeException.class).hasMessageContaining("xxx");
    }
  }

  @Test
  public void testEvenTwoJobsAreParallelized() throws Exception {
    try (ForkJoinPool pool = new ForkJoinPool(4)) {
      JobLauncherImpl launcher = new JobLauncherImpl(pool, pool.getParallelism());
      for (int i = 0; i < 1000 && checkTestTimeout(i); i++) {
        CountDownLatch backgroundStarted = new CountDownLatch(3);
        AtomicBoolean releaseBackground = new AtomicBoolean();
        CountDownLatch processorsStarted = new CountDownLatch(2);
        List<Job> jobs = new ArrayList<>();
        AtomicBoolean result = new AtomicBoolean();
        try {
          for (int k = 0; k < 3; k++) {
            jobs.add(launcher.submitToJobThread(() -> {
              backgroundStarted.countDown();
              while (!releaseBackground.get()) {
                Thread.yield();
              }
            }, null));
          }
          assertTrue(backgroundStarted.await(10, TimeUnit.SECONDS), "The background jobs did not start");
          Job processing = launcher.submitToJobThread(() ->
            result.set(ReadAction.computeBlocking(() -> ProgressManager.getInstance().runProcess(() ->
              launcher.invokeConcurrentlyUnderContextProgress(List.of(1, 2), _ -> {
                processorsStarted.countDown();
                releaseBackground.set(true);
                awaitOrFail(processorsStarted);
                return true;
              }), new DaemonProgressIndicator()))), null);
          jobs.add(processing);
          assertTrue(processing.waitForCompletion(20_000), "The processors did not finish");
          assertTrue(result.get());
        }
        finally {
          releaseBackground.set(true);
          cancelAndWait(jobs);
        }
      }
    }
  }

  @Test
  public void testConcurrentTasksDoNotSeeRecursionGuardsOfCaller(@NotNull TestInfo testInfo) throws Exception {
    RecursionGuard<String> guard = RecursionManager.createGuard(testInfo.getTestMethod().orElseThrow().getName());
    CountDownLatch workersStarted = new CountDownLatch(2);
    CountDownLatch releaseWorkers = new CountDownLatch(1);
    JobLauncherImpl launcher = myJobLauncher;
    Future<Boolean> future = AppExecutorUtil.getAppExecutorService().submit(() -> ProgressManager.getInstance().runProcess(() -> {
      Thread caller = Thread.currentThread();
      Boolean result = guard.doPreventingRecursion("key", false, () -> {
        boolean processed = launcher.processConcurrentlyAsync(List.of(1, 2), _ -> {
          workersStarted.countDown();
          awaitOrFail(releaseWorkers);
          assertNotSame(caller, Thread.currentThread());
          assertEquals("computed", guard.doPreventingRecursion("key", false, () -> "computed"));
          return true;
        }, () -> {
          try {
            awaitOrFail(workersStarted);
            assertNull(guard.doPreventingRecursion("key", false, () -> "computed"));
          }
          finally {
            releaseWorkers.countDown();
          }
        });
        assertNull(guard.doPreventingRecursion("key", false, () -> "computed"));
        return processed;
      });
      assertEquals("computed", guard.doPreventingRecursion("key", false, () -> "computed"));
      return result;
    }, new DaemonProgressIndicator()));
    assertEquals(Boolean.TRUE, future.get(30, TimeUnit.SECONDS));
  }

  @Test
  public void testForeignTaskDoesNotSeeRecursionGuardsOfCaller(@NotNull TestInfo testInfo) throws Exception {
    RecursionGuard<String> guard = RecursionManager.createGuard(testInfo.getTestMethod().orElseThrow().getName());
    AtomicReference<Thread> caller = new AtomicReference<>();
    AtomicReference<Thread> foreignTaskThread = new AtomicReference<>();
    AtomicReference<String> foreignTaskResult = new AtomicReference<>();
    CountDownLatch foreignTaskForked = new CountDownLatch(1);
    CountDownLatch foreignTaskDone = new CountDownLatch(1);
    try (ForkJoinPool pool = new ForkJoinPool(2)) {
      JobLauncherImpl launcher = new JobLauncherImpl(pool, pool.getParallelism());
      ForkJoinTask<Boolean> future = pool.submit(() -> ProgressManager.getInstance().runProcess(() -> {
        caller.set(Thread.currentThread());
        return guard.doPreventingRecursion("key", false, () -> launcher.processConcurrentlyAsync(List.of(1, 2), _ -> {
          if (Thread.currentThread() != caller.get()) {
            ForkJoinTask.adapt(() -> {
              foreignTaskThread.set(Thread.currentThread());
              foreignTaskResult.set(guard.doPreventingRecursion("key", false, () -> "computed"));
              foreignTaskDone.countDown();
            }).fork();
            foreignTaskForked.countDown();
            awaitOrFail(foreignTaskDone);
          }
          return true;
        }, () -> awaitOrFail(foreignTaskForked)));
      }, new DaemonProgressIndicator()));
      assertEquals(Boolean.TRUE, future.get(30, TimeUnit.SECONDS));
    }
    assertNotNull(foreignTaskThread.get(), "The foreign task did not run");
    assertEquals("computed", foreignTaskResult.get());
  }
  private static void awaitOrFail(@NotNull CountDownLatch latch) {
    try {
      if (!latch.await(10, TimeUnit.SECONDS)) {
        fail(ThreadDumper.dumpThreadsToString());
      }
    }
    catch (InterruptedException e) {
      throw new RuntimeException(e);
    }
  }

  // a restart after a write action re-enters processQueue() with `things` drained down to the tombstone
  // and the real work sitting in `failedToProcess` - it must still process that work in parallel
  @Test
  public void testProcessQueueAccountsForFailedQueueWhenChoosingParallelism() throws Exception {
    String TOMB_STONE = "TOMB_STONE";
    BlockingQueue<String> things = new ArrayBlockingQueue<>(100);
    things.put(TOMB_STONE);                                  // producer already finished
    Queue<String> failed = new LinkedBlockingQueue<>();
    for (int i = 0; i < 50; i++) failed.add("e" + i);        // left over from the interrupted pass
    Set<Thread> threads = ContainerUtil.newConcurrentSet();
    ProgressIndicator wrapper = new DaemonProgressIndicator();
    wrapper.start();
    myJobLauncher.processQueue(things, failed, wrapper, TOMB_STONE, _ -> {
      threads.add(Thread.currentThread());
      TimeoutUtil.sleep(20);                                 // keep several elements in flight
      return true;
    });
    assertTrue(threads.size() > 1, "expected parallel processing, got threads: " + threads);
    assertTrue(failed.isEmpty(), "elements left unprocessed: " + failed);
  }
}
