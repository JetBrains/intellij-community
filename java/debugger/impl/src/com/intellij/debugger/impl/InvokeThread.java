// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.debugger.impl;

import com.intellij.concurrency.ContextAwareRunnable;
import com.intellij.concurrency.ThreadContext;
import com.intellij.debugger.engine.DebuggerManagerThreadImpl;
import com.intellij.debugger.engine.events.DebuggerCommandImpl;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.util.ConcurrencyUtil;
import com.intellij.util.concurrency.BlockingJob;
import com.intellij.util.indexing.DumbModeAccessType;
import com.sun.jdi.VMDisconnectedException;
import kotlin.Unit;
import kotlin.coroutines.CoroutineContext;
import kotlinx.coroutines.CompletableJob;
import kotlinx.coroutines.Job;
import kotlinx.coroutines.SupervisorKt;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Async;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public abstract class InvokeThread<E extends PrioritizedTask> {
  private static final Logger LOG = Logger.getInstance(InvokeThread.class);
  private static final Object UNTRACKED_EVENT = new Object();

  private static final ThreadLocal<WorkerThreadRequest<?>> ourWorkerRequest = new ThreadLocal<>();
  private static final AtomicInteger ourWorkerCounter = new AtomicInteger(1);

  public static final class WorkerThreadRequest<E extends PrioritizedTask> implements ContextAwareRunnable {
    private final InvokeThread<E> myOwner;
    private final CompletableJob myWorkerJob;
    private final ProgressIndicator myProgressIndicator = new EmptyProgressIndicator() {
      @Override
      public @NotNull ModalityState getModalityState() {
        // ModalityState.defaultModalityState() gets the modality from this indicator
        DebuggerCommandImpl command = DebuggerManagerThreadImpl.getCurrentCommand();
        ModalityState commandModality = command != null ? command.getModalityState() : null;
        return commandModality != null ? commandModality : super.getModalityState();
      }
    };
    private volatile Future<?> myRequestFuture;
    private final int myId = ourWorkerCounter.getAndIncrement();
    private final @Nullable WorkerThreadRequest<?> myPreviousRequest;
    private final long myPreviousRequestTimeoutMillis;
    private volatile boolean myStarted;
    private boolean myProcessingFinished;
    private final CountDownLatch myExited = new CountDownLatch(1);
    private final AtomicReference<@Nullable Object> myCurrentEventToken = new AtomicReference<>();

    WorkerThreadRequest(InvokeThread<E> owner,
                        @NotNull Job workJob,
                        @Nullable WorkerThreadRequest<?> previousRequest,
                        long previousRequestTimeoutMillis) {
      myOwner = owner;
      myWorkerJob = SupervisorKt.SupervisorJob(workJob);
      myPreviousRequest = previousRequest;
      myPreviousRequestTimeoutMillis = previousRequestTimeoutMillis;
    }

    @Override
    public void run() {
      myStarted = true;
      try {
        stopAndAwaitPreviousRequest();
        runWorker();
      }
      finally {
        myExited.countDown();
      }
    }

    private void stopAndAwaitPreviousRequest() {
      WorkerThreadRequest<?> previous = myPreviousRequest;
      if (previous == null) {
        return;
      }
      previous.requestStop();
      try {
        previous.join(myPreviousRequestTimeoutMillis);
      }
      catch (InterruptedException | ExecutionException ignored) {
      }
      if (!previous.hasExited()) {
        LOG.warn("Worker thread request " + previous + " still runs after " + myPreviousRequestTimeoutMillis + " ms, request " + this +
                 " starts in parallel");
      }
    }

    private void runWorker() {
      synchronized (this) {
        while (myRequestFuture == null) {
          try {
            wait();
          }
          catch (InterruptedException ignore) {
          }
        }
      }
      ourWorkerRequest.set(this);
      try {
        ThreadContext.installThreadContext(workerContext(), true, () -> {
          ConcurrencyUtil.runUnderThreadName("DebuggerManagerThread", () -> {
            myOwner.run(this);
          });
          return Unit.INSTANCE;
        });
      }
      finally {
        ourWorkerRequest.remove();
        myWorkerJob.complete();
        boolean b = Thread.interrupted(); // reset interrupted status to return into pool
      }
    }

    private @NotNull CoroutineContext workerContext() {
      return ambientContextWithoutJobs().plus(new BlockingJob(myWorkerJob));
    }

    public void requestStop() {
      myProgressIndicator.cancel();
      synchronized (this) {
        if (!myProcessingFinished) {
          assert myRequestFuture != null;
          myRequestFuture.cancel(true);
        }
      }
    }

    private synchronized void finishEventProcessing() {
      myProcessingFinished = true;
      Thread.interrupted(); // The worker must run cancellation callbacks with a clear interrupt status.
    }

    public boolean isStopRequested() {
      final Future<?> future = myRequestFuture;
      assert future != null;
      return myProgressIndicator.isCanceled() || future.isCancelled() || future.isDone();
    }

    /** Stop requests share this token until the event ends or resumes after a fork. An idle worker returns null. */
    @ApiStatus.Internal
    public @Nullable Object trackCurrentEvent() {
      return myCurrentEventToken.updateAndGet(token -> token == UNTRACKED_EVENT ? new Object() : token);
    }

    @ApiStatus.Internal
    public boolean isCurrentEvent(@NotNull Object token) {
      return myCurrentEventToken.get() == token;
    }

    @ApiStatus.Internal
    public @NotNull ProgressIndicator getProgressIndicator() {
      return myProgressIndicator;
    }

    /** Waits until the worker exits. A cancelled request can still run its last command, so the wait does not end at the cancellation. */
    public void join() throws InterruptedException, ExecutionException {
      assert myRequestFuture != null;
      try {
        myRequestFuture.get();
      }
      catch (CancellationException ignored) {
        awaitExit(Long.MAX_VALUE);
      }
    }

    /** Waits until the worker exits, or until {@code timeout} milliseconds pass. */
    public void join(long timeout) throws InterruptedException, ExecutionException {
      assert myRequestFuture != null;
      long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
      try {
        myRequestFuture.get(timeout, TimeUnit.MILLISECONDS);
      }
      catch (TimeoutException ignored) {
      }
      catch (CancellationException ignored) {
        awaitExit(TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
      }
    }

    private void awaitExit(long timeoutMillis) throws InterruptedException {
      // the executor does not start a request that is cancelled before its start
      if (myStarted) {
        //noinspection ResultOfMethodCallIgnored
        myExited.await(timeoutMillis, TimeUnit.MILLISECONDS);
      }
    }

    private boolean hasExited() {
      return !myStarted || myExited.getCount() == 0;
    }

    void setRequestFuture(Future<?> requestFuture) {
      synchronized (this) {
        myRequestFuture = requestFuture;
        notifyAll();
      }
    }

    public InvokeThread<E> getOwner() {
      return myOwner;
    }

    public boolean isDone() {
      assert myRequestFuture != null;
      return myRequestFuture.isDone() && ourWorkerRequest.get() == null;
    }

    @Override
    public String toString() {
      return String.valueOf(myId);
    }
  }

  protected final EventQueue<E> myEvents;
  private final Job myWorkJob;

  private WorkerThreadRequest<E> myCurrentRequest = null;

  /**
   * Creates a manager with the process job shared by all workers. The owner completes this job after final disposal.
   * The subclass starts the first worker after its initialization.
   */
  protected InvokeThread(@NotNull Job workJob) {
    myWorkJob = workJob;
    myEvents = new EventQueue<>(PrioritizedTask.Priority.values().length);
  }

  protected abstract void processEvent(@NotNull E e);

  private static @NotNull CoroutineContext ambientContextWithoutJobs() {
    return ThreadContext.currentThreadContext().minusKey(Job.Key).minusKey(BlockingJob.Companion);
  }

  protected void startNewWorkerThread() {
    startNewWorkerThread(null, 0);
  }

  /**
   * Starts a new worker. With a {@code previousRequest}, the new worker becomes the current request at once,
   * but it processes no event before the previous worker exits, or before {@code previousRequestTimeoutMillis} pass.
   * So the previous worker does not process the queue after its last command, and the two workers do not run commands in parallel.
   */
  protected void startNewWorkerThread(@Nullable WorkerThreadRequest<?> previousRequest, long previousRequestTimeoutMillis) {
    // myCurrentRequest has to be updated atomically with calling setRequestFuture
    // otherwise we may have asserts triggering inside workerRequest.requestStop etc.
    synchronized (this) {
      assertCurrentThreadIsActive();

      final WorkerThreadRequest<E> workerRequest = new WorkerThreadRequest<>(this, myWorkJob, previousRequest, previousRequestTimeoutMillis);
      WorkerThreadRequest<E> oldRequest = myCurrentRequest; // just for logging
      myCurrentRequest = workerRequest;
      if (LOG.isDebugEnabled()) {
        LOG.debug("Started new worker thread request " + workerRequest + ", was " + oldRequest);
      }
      // the executor captures the submitter context for the worker's whole lifetime; keep the jobs out of it
      ThreadContext.installThreadContext(ambientContextWithoutJobs(), true, () -> {
        workerRequest.setRequestFuture(ApplicationManager.getApplication().executeOnPooledThread(workerRequest));
        return Unit.INSTANCE;
      });
    }
  }

  protected static boolean assertCurrentThreadIsActive() {
    InvokeThread<?> thread = currentThread();
    if (thread == null) {
      return true;
    }
    WorkerThreadRequest<?> currentRequest = thread.getCurrentRequest();
    WorkerThreadRequest<?> threadRequest = getCurrentThreadRequest();
    if (currentRequest != threadRequest) {
      if (currentRequest.myPreviousRequest == threadRequest) {
        return false;
      }
      String message =
        "Expected worker request " + threadRequest + " instead of " + currentRequest + " closed=" + thread.myEvents.isClosed();
      reportCommandError(new IllegalStateException(message)); // do not throw AssertionError in tests, we need to return false here
      return false;
    }
    return true;
  }

  // Extracted to have a separate method for @Async.Execute
  private void doProcessEvent(@Async.Execute E event) {
    processEvent(event);
  }

  private void run(final @NotNull WorkerThreadRequest<?> threadRequest) {
    try {
      DumbModeAccessType.RELIABLE_DATA_ONLY.ignoreDumbMode(() -> ProgressManager.getInstance().runProcess(() -> {
        while (true) {
          try {
            if (threadRequest.isStopRequested()) {
              break;
            }

            if (!assertCurrentThreadIsActive()) {
              break;
            }

            E event = myEvents.get();
            threadRequest.myCurrentEventToken.set(UNTRACKED_EVENT);
            doProcessEvent(event);
          }
          catch (VMDisconnectedException | EventQueueClosedException ignored) {
            break;
          }
          catch (ProcessCanceledException ignored) {
          }
          catch (CompletionException e) {
            if (e.getCause() instanceof VMDisconnectedException) {
              break;
            }
            reportCommandError(e);
          }
          catch (RuntimeException e) {
            if (e.getCause() instanceof InterruptedException) {
              break;
            }
            reportCommandError(e);
          }
          catch (Throwable e) {
            reportCommandError(e);
          }
          finally {
            threadRequest.myCurrentEventToken.set(null);
          }
        }
      }, threadRequest.myProgressIndicator));
    }
    finally {
      threadRequest.finishEventProcessing();
      finishWorker(threadRequest);

      if (LOG.isDebugEnabled()) {
        LOG.debug("Request " + threadRequest + " exited");
      }
    }
  }

  private void finishWorker(WorkerThreadRequest<?> request) {
    List<E> remaining;
    synchronized (this) {
      if (request != myCurrentRequest) return;
      if (!myEvents.isClosed()) {
        startNewWorkerThread();
        return;
      }
      remaining = myEvents.clearQueue();
    }
    processRemaining(remaining);
  }

  public void processRemaining() {
    processRemaining(myEvents.clearQueue());
  }

  private void processRemaining(List<E> remaining) {
    for (E event : remaining) {
      try {
        processEvent(event);
      }
      catch (Throwable ignored) {
      }
    }
  }

  private static void reportCommandError(Throwable e) {
    try {
      LOG.error(e);
    }
    catch (AssertionError ignored) {
      //do not destroy commands processing
    }
  }

  public static InvokeThread<?> currentThread() {
    final WorkerThreadRequest<?> request = getCurrentThreadRequest();
    return request != null ? request.getOwner() : null;
  }

  public boolean schedule(@NotNull @Async.Schedule E r) {
    if (LOG.isDebugEnabled()) {
      LOG.debug("schedule " + r + " in " + this);
    }
    setCommandManagerThread(r);
    return myEvents.put(r, r.getPriority().ordinal());
  }

  public boolean pushBack(@NotNull E r) {
    if (LOG.isDebugEnabled()) {
      LOG.debug("pushBack " + r + " in " + this);
    }
    setCommandManagerThread(r);
    return myEvents.pushBack(r, r.getPriority().ordinal());
  }

  @ApiStatus.Internal
  public void setCommandManagerThread(E event) {
    if (event instanceof DebuggerCommandImpl command) {
      command.setCommandManagerThread$intellij_java_debugger_impl((DebuggerManagerThreadImpl)this);
    }
  }

  protected boolean trySwitchToRequest(@NotNull WorkerThreadRequest<E> newRequest) {
    WorkerThreadRequest<?> currentThreadRequest = getCurrentThreadRequest();
    LOG.assertTrue(currentThreadRequest != null);
    synchronized (this) {
      if (currentThreadRequest != myCurrentRequest || myEvents.isClosed() || myEvents.hasPendingTermination()) {
        return false;
      }
      if (newRequest.myCurrentEventToken.get() != null) {
        newRequest.myCurrentEventToken.set(UNTRACKED_EVENT);
      }
      myCurrentRequest = newRequest;
      if (LOG.isDebugEnabled()) {
        LOG.debug("Switched current request from " + currentThreadRequest + " to " + newRequest);
      }
    }

    currentThreadRequest.requestStop();
    return true;
  }

  public WorkerThreadRequest<E> getCurrentRequest() {
    synchronized (this) {
      return myCurrentRequest;
    }
  }

  public static WorkerThreadRequest<?> getCurrentThreadRequest() {
    return ourWorkerRequest.get();
  }

  public synchronized void close() {
    myEvents.close();
    LOG.debug("Closing evaluation");
  }
}
