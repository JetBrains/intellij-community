// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.compiler;

import com.intellij.debugger.DebuggerManagerEx;
import com.intellij.debugger.SourcePosition;
import com.intellij.debugger.engine.ContextUtil;
import com.intellij.debugger.engine.DebugProcessImpl;
import com.intellij.debugger.engine.DebuggerUtils;
import com.intellij.debugger.engine.SuspendContextImpl;
import com.intellij.debugger.engine.SuspendManager;
import com.intellij.debugger.engine.evaluation.CodeFragmentKind;
import com.intellij.debugger.engine.evaluation.EvaluateException;
import com.intellij.debugger.engine.evaluation.EvaluationContextImpl;
import com.intellij.debugger.engine.evaluation.TextWithImportsImpl;
import com.intellij.debugger.engine.events.DebuggerContextCommandImpl;
import com.intellij.debugger.impl.DebuggerContextImpl;
import com.intellij.debugger.impl.DebuggerContextUtil;
import com.intellij.debugger.impl.DebuggerSession;
import com.intellij.debugger.impl.PrioritizedTask;
import com.intellij.debugger.ui.impl.watch.WatchItemDescriptor;
import com.intellij.execution.configurations.RunProfile;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.process.OSProcessHandler;
import com.intellij.execution.process.OSProcessUtil;
import com.intellij.execution.process.ProcessEvent;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.process.ProcessListener;
import com.intellij.execution.process.ProcessOutputType;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.impl.DebugUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestLoggerFactory;
import com.intellij.util.ExceptionUtil;
import com.intellij.util.concurrency.Semaphore;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.plugins.groovy.runner.GroovyScriptRunConfiguration;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs a Groovy script under the debugger and evaluates expressions at its breakpoints.
 * Create it with {@link GroovyCompilerFixturesKt#groovyDebuggerFixture}.
 */
@TestOnly
public final class GroovyDebugger {
  private static final int ourTimeout = 60000;

  private final GroovyCompilerFixture myCompiler;
  private final Logger myLogger;
  private final String myTestStartedLogMessage;

  GroovyDebugger(@NotNull GroovyCompilerFixture compiler, @NotNull Logger logger, @NotNull String testStartedLogMessage) {
    myCompiler = compiler;
    myLogger = logger;
    myTestStartedLogMessage = testStartedLogMessage;
  }

  public @NotNull Logger getLogger() {
    return myLogger;
  }

  /**
   * The log message at the start of the test. {@link TestLoggerFactory#dumpLogToStdout} dumps the log after it.
   */
  public @NotNull String getTestStartedLogMessage() {
    return myTestStartedLogMessage;
  }

  @Nullable
  public DebugProcessImpl getDebugProcess() {
    final DebuggerSession session = getDebugSession();
    return (session == null ? null : session.getProcess());
  }

  @Nullable
  public DebuggerSession getDebugSession() {
    return DebuggerManagerEx.getInstanceEx(myCompiler.getProject()).getContext().getDebuggerSession();
  }

  public void runDebugger(final RunProfile configuration, Runnable cl) throws RuntimeException {
    try {
      EdtTestUtil.runInEdtAndWait(
        () -> myCompiler.runConfiguration(DefaultDebugExecutor.class, new ProcessListener() {
          @Override
          public void onTextAvailable(@NotNull ProcessEvent event, @NotNull Key outputType) {
            if (ProcessOutputType.isStderr(outputType)) {
              System.out.println(event.getText());
            }
          }
        }, configuration, null)
      );
      getLogger().debug("after start");
      cl.run();
    }
    catch (Throwable t) {
      //noinspection CallToPrintStackTrace
      t.printStackTrace();
      throw new RuntimeException(t);
    }
    finally {
      final DebugProcessImpl process = getDebugProcess();
      ProcessHandler handler = (process == null ? null : process.getProcessHandler());
      resume();
      if (handler != null && !handler.waitFor(ourTimeout)) {
        if (handler instanceof OSProcessHandler osProcessHandler) {
          OSProcessUtil.killProcessTree(osProcessHandler.getProcess());
        }
        else {
          System.out.println("can't terminate " + handler);
        }

        //noinspection ThrowFromFinallyBlock
        throw new AssertionError("too long waiting for process termination");
      }
    }
  }

  /**
   * Starts the script {@code script} of the main module under the debugger, and runs {@code cl}.
   */
  public void runDebugger(PsiFile script, Runnable cl) throws RuntimeException {
    GroovyScriptRunConfiguration configuration = myCompiler.createScriptConfiguration(script.getVirtualFile().getPath(), myCompiler.getModule());
    runDebugger(configuration, cl);
  }

  /**
   * Adds a line breakpoint in the file {@code fileName} of the temp directory.
   */
  public void addBreakpoint(final String fileName, int line) {
    final AtomicReference<VirtualFile> file = new AtomicReference<>();
    EdtTestUtil.runInEdtAndWait(() -> file.set(myCompiler.getFixture().getTempDirFixture().getFile(fileName)));
    addBreakpoint(file.get(), line);
  }

  public void addBreakpoint(final VirtualFile file, final int line) {
    EdtTestUtil.runInEdtAndWait(() -> DebuggerManagerEx.getInstanceEx(myCompiler.getProject()).getBreakpointManager()
      .addLineBreakpoint(FileDocumentManager.getInstance().getDocument(file), line));
  }

  public void waitForBreakpoint() throws RuntimeException {
    getLogger().debug("waitForBreakpoint");
    final Semaphore semaphore = new Semaphore();
    semaphore.down();
    final DebugProcessImpl process = getDebugProcess();
    // wait for all events processed
    process.getManagerThread().invoke(PrioritizedTask.Priority.NORMAL, () -> semaphore.up());

    assertTrue(semaphore.waitFor(ourTimeout), "Too long debugger actions");

    int i = 0;
    SuspendManager suspendManager = process.getSuspendManager();
    while (i++ < ourTimeout / 10 &&
           suspendManager.getPausedContext() == null &&
           !process.getProcessHandler().isProcessTerminated()) {
      try {
        Thread.sleep(10);
      }
      catch (InterruptedException e) {
        throw new RuntimeException(e);
      }
    }
    SuspendContextImpl context = suspendManager.getPausedContext();
    assertNotNull(context, "too long process, terminated=" + process.getProcessHandler().isProcessTerminated());
  }

  public void resume() {
    if (getDebugSession() == null) return;

    getDebugProcess().getManagerThread()
      .invoke(getDebugProcess().createResumeCommand(getDebugProcess().getSuspendManager().getPausedContext()));
  }

  public SourcePosition getSourcePosition() {
    return managed(() -> ContextUtil.getSourcePosition(evaluationContext()));
  }

  public EvaluationContextImpl evaluationContext() {
    final SuspendContextImpl suspendContext = getDebugProcess().getSuspendManager().getPausedContext();
    return new EvaluationContextImpl(suspendContext, suspendContext.getFrameProxy());
  }

  public void eval(final String codeText, String expected) {
    eval(codeText, expected, null);
  }

  public void eval(final String codeText, String expected, FileType fileType) {
    final Semaphore semaphore = new Semaphore();
    semaphore.down();

    final AtomicReference<EvaluationContextImpl> ctx = new AtomicReference<>();
    final WatchItemDescriptor item = new WatchItemDescriptor(myCompiler.getProject(),
                                                             new TextWithImportsImpl(CodeFragmentKind.EXPRESSION, codeText, "", fileType));
    managed(() -> {
      ctx.set(evaluationContext());
      item.setContext(ctx.get());
      item.updateRepresentation(ctx.get(), () -> {
      });
      semaphore.up();
      return null;
    });
    assert semaphore.waitFor(ourTimeout) : "too long evaluation: " + item.getLabel() + " " + item.getEvaluateException();

    String result = managed(() -> {
      try {
        EvaluateException e = item.getEvaluateException();
        if (e != null) return ExceptionUtil.getThrowableText(e);
        return DebuggerUtils.getValueAsString(ctx.get(), item.getValue());
      }
      catch (EvaluateException ex) {
        return ExceptionUtil.getThrowableText(ex);
      }
    });
    assertEquals(expected, result);
  }

  public <T> T managed(Supplier<T> cl) {
    DebuggerContextImpl ctx = DebuggerContextUtil.createDebuggerContext(getDebugSession(),
                                                                        getDebugProcess().getSuspendManager().getPausedContext());
    ManagedCommand<T> command = new ManagedCommand<>(ctx, cl);
    ctx.getManagerThread().invoke(command);
    boolean finished = command.getSemaphore().waitFor(ourTimeout);
    assertTrue(finished, "Too long debugger action");
    return command.getResult();
  }

  private static final class ManagedCommand<T> extends DebuggerContextCommandImpl {
    public ManagedCommand(@NotNull DebuggerContextImpl debuggerContext, Supplier<? extends T> action) {
      super(debuggerContext);
      mySemaphore = new Semaphore();
      mySemaphore.down();
      myAction = action;
    }

    public Semaphore getSemaphore() {
      return mySemaphore;
    }

    public T getResult() {
      return myResult;
    }

    @Override
    public void threadAction(@NotNull SuspendContextImpl suspendContext) {
      try {
        myResult = myAction.get();
      }
      finally {
        mySemaphore.up();
      }
    }

    @Override
    protected void commandCancelled() {
      System.out.println(DebugUtil.currentStackTrace());
    }

    private final Semaphore mySemaphore;
    private final Supplier<? extends T> myAction;
    private T myResult;
  }
}