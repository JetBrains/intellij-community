// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.java.testRepeat.rt;

import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.LauncherInterceptor;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;

/**
 * Repeats the tests of a Gradle test worker JVM. The IDE init script adds this interceptor to the test task.
 * The init script sets the system properties only for a task that can repeat.
 * <p>
 * The interceptor wraps the {@link Launcher} in a proxy, so a method that a newer JUnit Platform adds is forwarded and not abstract.
 * Only {@code execute(LauncherDiscoveryRequest, TestExecutionListener...)} repeats, because a {@code TestPlan} can execute only once.
 */
public final class GradleTestRepeatInterceptor implements LauncherInterceptor {
  private static final String MODE_PROPERTY = "idea.gradle.test.repeat.mode";
  private static final String COUNT_PROPERTY = "idea.gradle.test.repeat.count";
  private static final String DIRECTORY_PROPERTY = "idea.gradle.test.repeat.dir";
  // A system property is shared by all class loaders of the JVM, so a launcher that a test creates sees it.
  private static final String ACTIVE_PROPERTY = "idea.gradle.test.repeat.active";
  private static final String STOP_MARKER = "stop";

  // The names of GradleTestRepeatMode in the IDE.
  private static final String N_TIMES = "N_TIMES";
  private static final String UNTIL_FAILURE = "UNTIL_FAILURE";
  private static final String UNTIL_SUCCESS = "UNTIL_SUCCESS";
  private static final String UNTIL_STOPPED = "UNTIL_STOPPED";

  @Override
  public <T> T intercept(Invocation<T> invocation) {
    T result = invocation.proceed();
    String mode = System.getProperty(MODE_PROPERTY);
    if (!(result instanceof Launcher) || !Arrays.asList(N_TIMES, UNTIL_FAILURE, UNTIL_SUCCESS, UNTIL_STOPPED).contains(mode)) {
      return result;
    }
    RepeatingHandler handler = new RepeatingHandler((Launcher)result, mode);
    @SuppressWarnings("unchecked")
    T launcher = (T)Proxy.newProxyInstance(Launcher.class.getClassLoader(), new Class<?>[]{Launcher.class}, handler);
    return launcher;
  }

  @Override
  public void close() {
  }

  private static final class RepeatingHandler implements InvocationHandler {
    private final Launcher delegate;
    private final String mode;

    private RepeatingHandler(Launcher delegate, String mode) {
      this.delegate = delegate;
      this.mode = mode;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
      String name = method.getName();
      if (name.equals("equals") && method.getParameterCount() == 1) {
        return proxy == args[0];
      }
      if (name.equals("hashCode") && method.getParameterCount() == 0) {
        return System.identityHashCode(proxy);
      }
      if (name.equals("execute") && args != null && args.length == 2 && args[0] instanceof LauncherDiscoveryRequest &&
          System.getProperty(ACTIVE_PROPERTY) == null) {
        System.setProperty(ACTIVE_PROPERTY, "true");
        try {
          repeat(method, args);
        }
        finally {
          System.clearProperty(ACTIVE_PROPERTY);
        }
        return null;
      }
      return invokeDelegate(method, args);
    }

    private void repeat(Method execute, Object[] args) throws Throwable {
      String directory = System.getProperty(DIRECTORY_PROPERTY);
      Path repeatDirectory = directory == null ? null : Paths.get(directory);
      if (N_TIMES.equals(mode)) {
        int count = Math.max(1, Integer.getInteger(COUNT_PROPERTY, 1));
        for (int i = 0; i < count; i++) {
          invokeDelegate(execute, args);
        }
      }
      else {
        boolean isUntilFailure = UNTIL_FAILURE.equals(mode);
        boolean isUntilStopped = UNTIL_STOPPED.equals(mode);
        Path stopMarker = isUntilFailure && repeatDirectory != null ? repeatDirectory.resolve(STOP_MARKER) : null;
        FailureListener failureListener = new FailureListener();
        TestExecutionListener[] listeners = (TestExecutionListener[])args[1];
        TestExecutionListener[] listenersWithFailureListener = Arrays.copyOf(listeners, listeners.length + 1);
        listenersWithFailureListener[listeners.length] = failureListener;
        Object[] argsWithFailureListener = {args[0], listenersWithFailureListener};
        while (true) {
          failureListener.failed = false;
          try {
            invokeDelegate(execute, argsWithFailureListener);
          }
          catch (Throwable t) {
            // The worker fails, so the other workers of the task must stop as after a failed test.
            if (isUntilFailure) {
              createStopMarker(repeatDirectory);
            }
            throw t;
          }
          // A repetition with no test cannot change the result, so the next one cannot end the loop.
          // Gradle reports a selection with no test only after the worker ends.
          if (!failureListener.hasTests) {
            return;
          }
          if (isUntilStopped) {
            continue;
          }
          if (failureListener.failed == isUntilFailure) {
            if (isUntilFailure) {
              createStopMarker(repeatDirectory);
            }
            return;
          }
          // A failure in another worker of the task stops this worker.
          if (stopMarker != null && Files.exists(stopMarker)) {
            return;
          }
        }
      }
    }

    private Object invokeDelegate(Method method, Object[] args) throws Throwable {
      try {
        return method.invoke(delegate, args);
      }
      catch (InvocationTargetException e) {
        throw e.getCause();
      }
    }
  }

  private static void createStopMarker(Path repeatDirectory) {
    if (repeatDirectory == null) {
      return;
    }
    try {
      Files.createDirectories(repeatDirectory);
      Files.createFile(repeatDirectory.resolve(STOP_MARKER));
    }
    catch (IOException ignored) {
      // The tests run without the marker.
    }
  }

  private static final class FailureListener implements TestExecutionListener {
    private volatile boolean failed;
    private volatile boolean hasTests;

    @Override
    public void testPlanExecutionStarted(TestPlan testPlan) {
      hasTests = testPlan.containsTests();
    }

    @Override
    public void executionFinished(TestIdentifier testIdentifier, TestExecutionResult testExecutionResult) {
      if (testExecutionResult.getStatus() == TestExecutionResult.Status.FAILED) {
        failed = true;
      }
    }
  }
}
