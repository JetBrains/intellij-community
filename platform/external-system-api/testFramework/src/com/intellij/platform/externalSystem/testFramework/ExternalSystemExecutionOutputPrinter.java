// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.externalSystem.testFramework;

import com.intellij.execution.process.ProcessOutputType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId;
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener;
import com.intellij.openapi.externalSystem.service.notification.ExternalSystemProgressNotificationManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.util.ExceptionUtil;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Writes the output of each external system task to a file in the {@code testlog/syncOutput} directory of the system directory.
 */
public final class ExternalSystemExecutionOutputPrinter {
  private ExternalSystemExecutionOutputPrinter() {
  }

  /**
   * Writes the output of each external system task to its own file until {@code parentDisposable} is disposed.
   */
  public static void install(@NotNull Disposable parentDisposable) {
    var outputPrinter = new ExecutionOutputPrinter(parentDisposable);
    var notificationManager = ExternalSystemProgressNotificationManager.getInstance();
    var notificationListener = new ExternalSystemTaskNotificationListener() {

      @Override
      public void onStart(@NotNull String projectPath, @NotNull ExternalSystemTaskId id) {
        try {
          outputPrinter.open(id);
        }
        catch (IOException e) {
          throw new RuntimeException(e);
        }
        outputPrinter.print(id, "Sync: %s\n".formatted(id), ProcessOutputType.SYSTEM);
        outputPrinter.print(id, "Project: %s\n".formatted(projectPath), ProcessOutputType.SYSTEM);
        outputPrinter.print(id, "\n", ProcessOutputType.SYSTEM);
      }

      @Override
      public void onTaskOutput(@NotNull ExternalSystemTaskId id, @NotNull String text, @NotNull ProcessOutputType processOutputType) {
        outputPrinter.print(id, text, processOutputType);
      }

      @Override
      public void onFailure(@NotNull String projectPath, @NotNull ExternalSystemTaskId id, @NotNull Exception exception) {
        outputPrinter.print(id, ExceptionUtil.getThrowableText(exception), ProcessOutputType.STDERR);
      }

      @Override
      public void onEnd(@NotNull String projectPath, @NotNull ExternalSystemTaskId id) {
        outputPrinter.close(id);
      }
    };
    notificationManager.addNotificationListener(notificationListener, parentDisposable);
  }

  @SuppressWarnings("UseOfSystemOutOrSystemErr")
  private static final class ExecutionOutputPrinter {

    private final @NotNull Disposable myParentDisposable;
    private final @NotNull ConcurrentHashMap<ExternalSystemTaskId, PrintStream> myStreams = new ConcurrentHashMap<>();

    private ExecutionOutputPrinter(@NotNull Disposable disposable) {
      myParentDisposable = disposable;
    }

    private void open(@NotNull ExternalSystemTaskId id) throws IOException {
      var outputDir = Files.createDirectories(PathManager.getSystemDir().resolve("testlog", "syncOutput"));
      var outputFile = Files.createTempFile(outputDir, FileUtil.sanitizeFileName(id.toString()) + "_", ".txt");
      var outputStream = new PrintStream(Files.newOutputStream(outputFile), true, StandardCharsets.UTF_8);
      myStreams.put(id, outputStream);
      Disposer.register(myParentDisposable, () -> close(id));

      System.out.println("Sync output: " + outputFile.toUri());
    }

    private void print(@NotNull ExternalSystemTaskId id, @NotNull String text, @NotNull ProcessOutputType processOutputType) {
      var stream = myStreams.get(id);
      if (stream != null) stream.print(text);
      if (processOutputType.isStderr()) System.err.print(text);
    }

    private void close(@NotNull ExternalSystemTaskId id) {
      var stream = myStreams.remove(id);
      if (stream != null) {
        stream.flush();
        stream.close();
      }
    }
  }
}
