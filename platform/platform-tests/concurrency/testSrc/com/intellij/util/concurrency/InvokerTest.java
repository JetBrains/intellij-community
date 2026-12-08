// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.util.concurrency;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.concurrency.AsyncPromise;
import org.jetbrains.concurrency.CancellablePromise;
import org.jetbrains.concurrency.Obsolescent;
import org.jetbrains.concurrency.Promise;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static com.intellij.openapi.application.ApplicationManager.getApplication;
import static javax.swing.SwingUtilities.isEventDispatchThread;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class InvokerTest {
  private final List<Promise<?>> futures = Collections.synchronizedList(new ArrayList<>());
  private final Disposable parent = Disposer.newDisposable();
  private AtomicReference<Thread> edt;

  @BeforeEach
  public void setUp() throws Exception {
    edt = new AtomicReference<>();
  }

  @AfterEach
  public void tearDown() throws Exception {
    while (!futures.isEmpty()) {
      List<Promise<?>> a = new ArrayList<>(futures);
      futures.clear();
      for (Promise<?> future : a) {
        future.blockingGet(100, TimeUnit.SECONDS);
      }
    }
    Disposer.dispose(parent);
  }

  @NotNull
  private <T> CancellablePromise<T> register(@NotNull CancellablePromise<T> promise) {
    futures.add(promise);
    return promise;
  }

  @Test
  public void testValidOnEDT() {
    testValidThread(new Invoker.EDT(parent));
  }

  @Test
  public void testValidBgPool() {
    testValidThread(new Invoker.Background(parent, 10));
  }

  @Test
  public void testValidBgThread() {
    testValidThread(Invoker.forBackgroundThreadWithReadAction(parent));
  }

  private void testValidThread(Invoker invoker) {
    CountDownLatch latch = new CountDownLatch(1);
    test(invoker, latch, error -> countDown(latch, 0, error, "task on invalid thread", invoker::isValidThread));
  }

  @Test
  public void testInvokeLaterOnEDT() {
    testInvokeLater(new Invoker.EDT(parent));
  }

  @Test
  public void testInvokeLaterOnBgPool() {
    testInvokeLater(new Invoker.Background(parent, 10));
  }

  @Test
  public void testInvokeLaterOnBgThread() {
    testInvokeLater(Invoker.forBackgroundThreadWithReadAction(parent));
  }

  private void testInvokeLater(Invoker invoker) {
    CountDownLatch latch = new CountDownLatch(1);
    test(invoker, latch, error -> {
      AtomicBoolean current = new AtomicBoolean(false);
      register(invoker.invokeLater(() -> countDown(latch, 100, error, "task is not done before subtask", current::get)));
      current.set(true);
    });
  }

  @Test
  public void testScheduleOnEDT() {
    testSchedule(new Invoker.EDT(parent));
  }

  @Test
  public void testScheduleOnBgPool() {
    testSchedule(new Invoker.Background(parent, 10));
  }

  @Test
  public void testScheduleOnBgThread() {
    testSchedule(Invoker.forBackgroundThreadWithReadAction(parent));
  }

  private void testSchedule(Invoker invoker) {
    CountDownLatch latch = new CountDownLatch(1);
    test(invoker, latch, error -> {
      AtomicBoolean current = new AtomicBoolean(false);
      register(invoker.invokeLater(() -> countDown(latch, 0, error, "task is not done before subtask", current::get), 200));
      register(invoker.invokeLater(() -> current.set(true), 100));
    });
  }

  @Test
  public void testInvokeLaterIfNeededOnEDT() {
    testInvokeLaterIfNeeded(new Invoker.EDT(parent));
  }

  @Test
  public void testInvokeLaterIfNeededOnBgPool() {
    testInvokeLaterIfNeeded(new Invoker.Background(parent, 10));
  }

  @Test
  public void testInvokeLaterIfNeededOnBgThread() {
    testInvokeLaterIfNeeded(Invoker.forBackgroundThreadWithReadAction(parent));
  }

  private void testInvokeLaterIfNeeded(Invoker invoker) {
    CountDownLatch latch = new CountDownLatch(1);
    test(invoker, latch, error -> {
      AtomicBoolean current = new AtomicBoolean(true);
      register(invoker.invoke(() -> countDown(latch, 100, error, "task is done before subtask", current::get)));
      current.set(false);
    });
  }

  @Test
  public void testReadActionYes() {
    testReadAction(Invoker.forBackgroundThreadWithReadAction(parent), true, true);
  }

  @Test
  public void testReadActionNo() {
    testReadAction(Invoker.forBackgroundPoolWithoutReadAction(parent), false, false);
  }

  private static boolean isExpected(CountDownLatch latch, AtomicReference<? super String> error, String message, boolean expected) {
    if (expected == getApplication().isReadAccessAllowed()) return true;
    StringBuilder sb = new StringBuilder(expected ? "No expected" : "Unexpected");
    error.set(sb.append(" read action ").append(message).append(" acquiring a read lock").toString());
    latch.countDown(); // interrupt with the specified error
    return false;
  }

  private void testReadAction(Invoker invoker, boolean expectedBefore, boolean expectedAfter) {
    CountDownLatch latch = new CountDownLatch(1);
    test(invoker, latch, error -> {
      if (isExpected(latch, error, "before", expectedBefore)) {
        getApplication().runReadAction(() -> {
          register(invoker.invoke(() -> {
            if (isExpected(latch, error, "after", expectedAfter)) {
              latch.countDown(); // interrupt without any error
            }
          }));
        });
      }
    });
  }

  @Test
  public void testComputeOnEDT() {
    testCompute(new Invoker.EDT(parent));
  }

  @Test
  public void testComputeOnBgPool() {
    testCompute(new Invoker.Background(parent, 10));
  }

  @Test
  public void testComputeOnBgThread() {
    testCompute(Invoker.forBackgroundThreadWithReadAction(parent));
  }

  private void testCompute(@NotNull Invoker invoker) {
    CountDownLatch latch = new CountDownLatch(1);
    test(invoker, latch, error -> {
      AtomicBoolean later = new AtomicBoolean();
      String expected = Long.toHexString(System.currentTimeMillis());
      register(invoker.compute(() -> {
        try {
          if (invoker.isValidThread()) {
            Thread.sleep(100);
            if (!later.get()) return expected;
            return "unexpectedly computed later";
          }
          return "thread invalid";
        }
        catch (InterruptedException ignore) {
          return "thread interrupted";
        }
      })).onSuccess(actual -> countDown(latch, 0, error, actual, () -> expected.equals(actual)));
      later.set(true);
    });
  }

  @Test
  public void testComputeLaterOnEDT() {
    testComputeLater(new Invoker.EDT(parent));
  }

  @Test
  public void testComputeLaterOnBgPool() {
    testComputeLater(new Invoker.Background(parent, 10));
  }

  @Test
  public void testComputeLaterOnBgThread() {
    testComputeLater(Invoker.forBackgroundThreadWithReadAction(parent));
  }

  private void testComputeLater(@NotNull Invoker invoker) {
    CountDownLatch latch = new CountDownLatch(1);
    test(invoker, latch, error -> {
      AtomicBoolean later = new AtomicBoolean();
      String expected = Long.toHexString(System.currentTimeMillis());
      register(invoker.computeLater(() -> {
        try {
          if (invoker.isValidThread()) {
            Thread.sleep(100);
            if (later.get()) return expected;
            return "unexpectedly computed now";
          }
          return "thread invalid";
        }
        catch (InterruptedException ignore) {
          return "thread interrupted";
        }
      })).onSuccess(actual -> countDown(latch, 0, error, actual, () -> expected.equals(actual)));
      later.set(true);
    });
  }

  @Test
  public void testRestartOnEDT() {
    testRestartOnPCE(new Invoker.EDT(parent));
  }

  @Test
  public void testRestartOnBgPool() {
    testRestartOnPCE(new Invoker.Background(parent, 10));
  }

  @Test
  public void testRestartOnBgThread() {
    testRestartOnPCE(Invoker.forBackgroundThreadWithReadAction(parent));
  }

  private void testRestartOnPCE(Invoker invoker) {
    AtomicInteger value = new AtomicInteger(10);
    CountDownLatch latch = new CountDownLatch(1);
    test(invoker, latch, error -> {
      if (0 < value.decrementAndGet()) throw new ProcessCanceledException();
      latch.countDown();
    });
  }

  @Test
  public void testQueueOnEDT() {
    testQueue(new Invoker.EDT(parent), true);
  }

  @Test
  public void testQueueOnBgPool() {
    testQueue(new Invoker.Background(parent, 10), false);
  }

  @Test
  public void testQueueOnBgThread() {
    testQueue(Invoker.forBackgroundThreadWithReadAction(parent), true);
  }

  private void testQueue(Invoker invoker, boolean ordered) {
    CountDownLatch latch = new CountDownLatch(2);
    test(invoker, latch, error -> {
      long first = ordered ? 2 : 1;
      register(invoker.invokeLater(() -> countDown(latch, 100, error, "unexpected task order", () -> first == latch.getCount())));
      long second = ordered ? 1 : 2;
      register(invoker.invokeLater(() -> countDown(latch, 0, error, "unexpected task order", () -> second == latch.getCount())));
    });
  }

  @Test
  public void testThreadChangingOnEDT() {
    testThreadChanging(new Invoker.EDT(parent), true);
  }

  @Test
  public void testThreadChangingOnBgPool() {
    testThreadChanging(new Invoker.Background(parent, 10), false);
  }

  @Test
  public void testThreadChangingOnBgThread() {
    testThreadChanging(Invoker.forBackgroundThreadWithReadAction(parent), false);
  }

  private void testThreadChanging(Invoker invoker, boolean isEDT) {
    testThreadChanging(invoker, invoker, isEDT, isEDT, true);
  }

  @Test
  public void testThreadChangingOnEDTfromEDT() {
    testThreadChanging(new Invoker.EDT(parent), new Invoker.EDT(parent), true, true, true);
  }

  @Test
  public void testThreadChangingOnEDTfromBgPool() {
    testThreadChanging(new Invoker.EDT(parent), new Invoker.Background(parent, 10), true, false, false);
  }

  @Test
  public void testThreadChangingOnEDTfromBgThread() {
    testThreadChanging(new Invoker.EDT(parent), Invoker.forBackgroundThreadWithReadAction(parent), true, false, false);
  }

  @Test
  public void testThreadChangingOnBgPoolFromEDT() {
    testThreadChanging(new Invoker.Background(parent, 10), new Invoker.EDT(parent), false, true, false);
  }

  @Test
  public void testThreadChangingOnBgPoolFromBgPool() {
    testThreadChanging(new Invoker.Background(parent, 10), new Invoker.Background(parent, 10), false, false, false);
  }

  @Test
  public void testThreadChangingOnBgPoolFromBgThread() {
    testThreadChanging(new Invoker.Background(parent, 10), Invoker.forBackgroundThreadWithReadAction(parent), false, false, false);
  }

  @Test
  public void testThreadChangingOnBgThreadFromEDT() {
    testThreadChanging(Invoker.forBackgroundThreadWithReadAction(parent), new Invoker.EDT(parent), false, true, false);
  }

  @Test
  public void testThreadChangingOnBgThreadFromBgPool() {
    testThreadChanging(Invoker.forBackgroundThreadWithReadAction(parent), new Invoker.Background(parent, 10), false, false, false);
  }

  @Test
  public void testThreadChangingOnBgThreadFromBgThread() {
    testThreadChanging(Invoker.forBackgroundThreadWithReadAction(parent), Invoker.forBackgroundThreadWithReadAction(parent), false, false, false);
  }

  private void testThreadChanging(Invoker foreground, Invoker background, boolean isForegroundEDT, boolean isBackgroundEDT, boolean callsInPlace) {
    CountDownLatch latch = new CountDownLatch(1);
    test(foreground, latch, error
      -> process(background, foreground, () -> new BackgroundThread(Thread.currentThread(), new AtomicBoolean(true)), thread
      -> countDown(latch, 0, error, ()
      -> checkThreads(thread, isBackgroundEDT, isForegroundEDT, callsInPlace)),
     postInvoke -> {
       postInvoke.isRunningTask.set(false);
     }
    ));
  }

  private record BackgroundThread(@NotNull Thread thread, @NotNull AtomicBoolean isRunningTask) {}

  /**
   * Lets the specified supplier to produce a value on the background thread
   * and the specified consumer to accept this value on the foreground thread.
   * The other consumer is called on the background thread right after scheduling the foreground consumer.
   */
  private static <T> void process(@NotNull Invoker background, @NotNull Invoker foreground, @NotNull Supplier<? extends T> supplier,
                                  @NotNull Consumer<? super T> consumer, @NotNull Consumer<? super T> postInvokeBackgroundConsumer) {
    background.invoke(() -> {
      var value = supplier.get();
      foreground.invoke(() -> {
        consumer.accept(value);
      });
      postInvokeBackgroundConsumer.accept(value);
    });
  }

  private String checkThreads(BackgroundThread backgroundThread, boolean isBackgroundEDT, boolean isForegroundEDT, boolean callsInPlace) {
    Thread foregroundThread = Thread.currentThread();
    if (isBackgroundEDT) {
      if (backgroundThread.thread != edt.get()) {
        return "Expected background to be EDT, got " + backgroundThread.thread;
      }
    }
    else {
      if (backgroundThread.thread == edt.get()) {
        return "Expected background NOT to be EDT, got " + backgroundThread.thread;
      }
    }
    if (isForegroundEDT) {
      if (foregroundThread != edt.get()) {
        return "Expected foreground to be EDT, got " + foregroundThread;
      }
    }
    else {
      if (foregroundThread == edt.get()) {
        return "Expected foreground NOT to be EDT, got " + foregroundThread;
      }
    }
    if (callsInPlace) {
      if (!backgroundThread.isRunningTask.get()) {
        return "Expected foreground to be called in place, but the background task has already finished";
      }
    }
    // If callsInPlace is false, we can't check because the background task MIGHT still be running.
    return null;
  }


  private void test(Invoker invoker, CountDownLatch latch, Consumer<? super AtomicReference<String>> consumer) {
    assertFalse(invoker instanceof Invoker.EDT && isEventDispatchThread(), "EDT should not be used to start this test");
    if (isEventDispatchThread()) {
      edt.set(Thread.currentThread());
    }
    else {
      EdtTestUtil.runInEdtAndWait(() -> {
        edt.set(Thread.currentThread());
      });
    }
    AtomicReference<String> error = new AtomicReference<>();
    register(invoker.invokeLater(() -> consumer.accept(error)));
    String message;
    try {
      latch.await(10, TimeUnit.SECONDS);
      message = error.get();
    }
    catch (InterruptedException ignore) {
      message = "interrupted exception";
    }
    if (message != null) fail(message + " @ " + invoker);
  }

  private static void countDown(CountDownLatch latch, long ms, AtomicReference<? super String> error, Supplier<String> errorSupplier) {
    try {
      if (ms > 0) Thread.sleep(ms);
    }
    catch (InterruptedException ignore) {
    }
    finally {
      error.set(errorSupplier.get());
      latch.countDown();
    }
  }

  private static void countDown(CountDownLatch latch, long ms, AtomicReference<? super String> error, String message, BooleanSupplier success) {
    countDown(latch, ms, error, () -> success.getAsBoolean() ? null : message);
  }

  @Test
  public void testDisposeOnEDT() {
    Disposable parent = Disposer.newDisposable("disposed");
    testInterrupt(parent, new Invoker.EDT(parent), promise -> Disposer.dispose(parent));
  }

  @Test
  public void testDisposeOnBgThread() {
    Disposable parent = Disposer.newDisposable("disposed");
    testInterrupt(parent, Invoker.forBackgroundThreadWithReadAction(parent), promise -> Disposer.dispose(parent));
  }

  @Test
  public void testDisposeOnBgPool() {
    Disposable parent = Disposer.newDisposable("disposed");
    testInterrupt(parent, new Invoker.Background(parent, 10), promise -> Disposer.dispose(parent));
  }

  @Test
  public void testCancelOnEDT() {
    Disposable parent = Disposer.newDisposable("cancelled");
    testInterrupt(parent, new Invoker.EDT(parent), promise -> promise.cancel());
  }

  @Test
  public void testCancelOnBgThread() {
    Disposable parent = Disposer.newDisposable("cancelled");
    testInterrupt(parent, Invoker.forBackgroundThreadWithReadAction(parent), promise -> promise.cancel());
  }

  @Test
  public void testCancelOnBgPool() {
    Disposable parent = Disposer.newDisposable("cancelled");
    testInterrupt(parent, new Invoker.Background(parent, 10), promise -> promise.cancel());
  }

  private static void testInterrupt(Disposable parent, Invoker invoker, Consumer<CancellablePromise<?>> interrupt) {
    InfiniteTask task = new InfiniteTask(interrupt == null);
    CancellablePromise<?> promise = invoker.invokeLater(task, 10);
    try {
      wait(task.started, "cannot start infinite task");
      if (interrupt != null) interrupt.accept(promise);
      wait(task.finished, "cannot interrupt " + parent + " infinite task");
      assertFalse(task.infinite, "too long");
    }
    finally {
      promise.cancel();
      if (!Disposer.isDisposed(parent)) {
        Disposer.dispose(parent);
      }
    }
  }

  private static void wait(CancellablePromise<?> promise, String error) {
    try {
      promise.blockingGet(100, TimeUnit.MILLISECONDS);
    }
    catch (Throwable throwable) {
      throw new AssertionError(error, throwable);
    }
    finally {
      promise.cancel();
    }
  }

  private static final class InfiniteTask implements Obsolescent, Runnable {
    private final AsyncPromise<?> started = new AsyncPromise<>();
    private final AsyncPromise<?> finished = new AsyncPromise<>();
    private final boolean obsolete;
    private volatile boolean infinite;

    InfiniteTask(boolean obsolete) {
      this.obsolete = obsolete;
    }

    @Override
    public boolean isObsolete() {
      return obsolete && started.isDone();
    }

    @Override
    public void run() {
      try {
        started.setResult(null);
        long startedAt = System.currentTimeMillis();
        while (10000 > System.currentTimeMillis() - startedAt) ProgressManager.checkCanceled();
        infinite = true;
      }
      finally {
        finished.setResult(null);
      }
    }
  }
}
