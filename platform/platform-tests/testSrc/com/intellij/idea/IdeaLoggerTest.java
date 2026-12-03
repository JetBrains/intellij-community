// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.idea;

import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.diagnostic.AsyncLogKt;
import com.intellij.openapi.diagnostic.Attachment;
import com.intellij.openapi.diagnostic.ExceptionWithAttachments;
import com.intellij.openapi.diagnostic.IdeaLogRecord;
import com.intellij.openapi.diagnostic.IdeaLogRecordFormatter;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.diagnostic.UnhandledException;
import com.intellij.openapi.diagnostic.UnhandledExceptionKind;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.util.Pair;
import com.intellij.testFramework.junit5.TestApplication;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class IdeaLoggerTest {
  @BeforeEach
  public void clearErrorsOccurred() {
    IdeaLogger.ourErrorsOccurred = null;
  }

  @AfterEach
  public void dropCaches() {
    IdeaLogger.dropFrequentExceptionsCaches();
    IdeaLogger.ourErrorsOccurred = null;
  }

  private static void log(Logger logger, Level priority, String message, Throwable t) {
    if (priority == Level.WARNING) {
      logger.warn(message, t);
    }
    else if (priority == Level.SEVERE) {
      logger.error(message, t);
    }
  }

  @Test
  public void testExceptionDoesNotGetLoggedTwice() {
    for (Level level : new Level[]{Level.SEVERE, Level.WARNING}) {
      Map<Level, List<Pair<String, Throwable>>> diags = new ConcurrentHashMap<>();
      Throwable t = new Throwable(level.toString());
      Logger logger = getDelegate(diags);

      log(logger, level, null, t);
      log(logger, level, null, t);
      AsyncLogKt.awaitLogQueueProcessed();

      assertEquals(1, diags.size(), "Too many " + level + " posted: " + diags);
      assertEquals(1, diags.get(level).size(), "Too many " + level + " posted: " + diags);

      Pair<String, Throwable> first = diags.get(level).get(0);
      assertSame(t, first.second, "Second error doesn't contain throwable: " + first);
    }
  }

  /// A wrapper has only a few construction sites, so `IdeaLogger` must count the real cause. See IJPL-254578.
  @Test
  public void testUnhandledExceptionsWithDifferentCausesAreBothLogged() {
    Map<Level, List<Pair<String, Throwable>>> diags = new ConcurrentHashMap<>();
    Logger logger = getDelegate(diags);

    // One message, two stacks. Only the stack of the cause tells the two apart.
    // The loop keeps one construction site for the wrapper, as `processUnhandledException` has in production.
    for (Throwable cause : List.of(causeFromFirstFrame(), causeFromSecondFrame())) {
      logger.error(null, new UnhandledException(cause, true));
    }
    AsyncLogKt.awaitLogQueueProcessed();

    assertEquals(2, diags.get(Level.SEVERE).size(), "Both unhandled exceptions must be logged: " + diags);
  }

  @Test
  public void testTheSameUnhandledExceptionIsLoggedOnce() {
    Map<Level, List<Pair<String, Throwable>>> diags = new ConcurrentHashMap<>();
    Throwable cause = new Throwable("boom");
    Logger logger = getDelegate(diags);

    logger.error(null, new UnhandledException(cause, true));
    logger.error(null, new UnhandledException(cause, true));
    AsyncLogKt.awaitLogQueueProcessed();

    assertEquals(1, diags.get(Level.SEVERE).size(), "A repeated exception must be muted: " + diags);
  }

  @Test
  public void testUnhandledExceptionIsWrittenAsItsRealCause() {
    Map<Level, List<Pair<String, Throwable>>> diags = new ConcurrentHashMap<>();
    Throwable cause = new Throwable("boom");
    Logger logger = getDelegate(diags);

    logger.error(null, new UnhandledException(cause, true));
    AsyncLogKt.awaitLogQueueProcessed();

    Throwable written = diags.get(Level.SEVERE).getFirst().second;
    String text = IdeaLogRecordFormatter.formatThrowable(written);
    assertFalse(text.contains(UnhandledException.class.getName()), "The log text must not name the wrapper: " + text);
    assertEquals(IdeaLogRecordFormatter.formatThrowable(cause), text);
  }

  /// A test framework throws `ourErrorsOccurred`, so a developer must not read the wrapper there. See IJPL-254578.
  @Test
  public void testErrorsOccurredNamesTheRealCause() {
    Throwable cause = new Throwable("boom");
    Logger logger = getDelegate(new ConcurrentHashMap<>());

    logger.error(null, new UnhandledException(cause, true));

    assertSame(cause, IdeaLogger.ourErrorsOccurred.getCause(), "`ourErrorsOccurred` must name the real cause");
  }

  /// IJPL-238686 In production, nothing reads `ourErrorsOccurred`, so the logger must not keep the error there.
  /// A kept error holds the classes of its stack, for example the classes of an unloaded plugin.
  @Test
  public void testErrorsOccurredStaysEmptyInProduction() {
    Logger logger = getDelegate(new ConcurrentHashMap<>());

    PluginManagerCore.isUnitTestMode = false;
    try {
      logger.error("boom", new IllegalStateException("boom"));
    }
    finally {
      PluginManagerCore.isUnitTestMode = true;
    }
    AsyncLogKt.awaitLogQueueProcessed();

    assertNull(IdeaLogger.ourErrorsOccurred, "The logger must keep no error in production");
  }

  /// A wrapper can hold a control-flow exception, and the caller must get that exception back.
  @Test
  public void testUnhandledControlFlowExceptionIsRethrownAsItsRealCause() {
    ProcessCanceledException cause = new ProcessCanceledException();
    Logger logger = getDelegate(new ConcurrentHashMap<>());

    Throwable thrown = assertThrows(ProcessCanceledException.class, () -> logger.error(null, new UnhandledException(cause, true)));

    assertSame(cause, thrown, "The caller must get the real cause, not the wrapper");
  }

  /// `error` builds a new throwable for the attachments, and the kind must survive that. See IJPL-254578.
  @Test
  public void testAttachmentsKeepTheKind() {
    List<LogRecord> records = new CopyOnWriteArrayList<>();
    Logger logger = getDelegate(new ConcurrentHashMap<>(), records);

    logger.error("msg", new UnhandledException(new Throwable("attached"), true), new Attachment("a.txt", "hello"));
    AsyncLogKt.awaitLogQueueProcessed();

    LogRecord record = withThrowable(records);
    assertEquals(UnhandledExceptionKind.INTERACTIVE,
                 ((IdeaLogRecord)record).getUnhandledExceptionKind(), "The kind must survive the attachments");
    assertTrue(record.getThrown() instanceof ExceptionWithAttachments,
               "The attachments must survive too, but was: " + record.getThrown());
  }

  /// `error` with attachments counted the throwable, and then it delegated to the overload that counts again.
  /// The second count muted the call. One call must count once. See IJPL-254578.
  @Test
  public void testOneCallWithNoAttachmentIsLoggedOnce() {
    Map<Level, List<Pair<String, Throwable>>> diags = new ConcurrentHashMap<>();
    Throwable t = new Throwable("boom");
    Logger logger = getDelegate(diags);

    logger.error("msg", t, Attachment.EMPTY_ARRAY);
    AsyncLogKt.awaitLogQueueProcessed();

    assertEquals(1, diags.getOrDefault(Level.SEVERE, List.of()).size(), "One call must write one record: " + diags);
  }

  /// The guard for every handler on the root logger. A handler reads the record, so the record must hold
  /// the real cause. Only the kind travels apart. See IJPL-254578 and `IdeaLogRecord`.
  @Test
  public void testTheRecordHoldsTheRealCauseAndTheKindApart() {
    List<LogRecord> records = new CopyOnWriteArrayList<>();
    Throwable cause = new Throwable("boom");
    Logger logger = getDelegate(new ConcurrentHashMap<>(), records);

    logger.error("msg", new UnhandledException(cause, true));
    AsyncLogKt.awaitLogQueueProcessed();

    LogRecord record = withThrowable(records);
    assertSame(cause, record.getThrown(), "A handler must get the real cause");
    assertTrue(record instanceof IdeaLogRecord, "The kind needs an `IdeaLogRecord`, but was: " + record.getClass());
    assertEquals(UnhandledExceptionKind.INTERACTIVE, ((IdeaLogRecord)record).getUnhandledExceptionKind());
    assertEquals("", record.getLoggerName(), "`Logger.log(LogRecord)` sets no name, so `JulLogger` must");
  }

  @Test
  public void testTheRecordOfAHandledExceptionIsHandled() {
    List<LogRecord> records = new CopyOnWriteArrayList<>();
    Throwable t = new Throwable("boom");
    Logger logger = getDelegate(new ConcurrentHashMap<>(), records);

    logger.error("msg", t);
    AsyncLogKt.awaitLogQueueProcessed();

    LogRecord record = withThrowable(records);
    assertSame(t, record.getThrown());
    if (record instanceof IdeaLogRecord ideaLogRecord) {
      assertEquals(UnhandledExceptionKind.HANDLED,
                   ideaLogRecord.getUnhandledExceptionKind(),
                   "An exception that was handled is handled");
    }
  }

  private static LogRecord withThrowable(@NotNull List<LogRecord> records) {
    List<LogRecord> withThrowable = new ArrayList<>();
    for (LogRecord record : records) {
      if (record.getThrown() != null) withThrowable.add(record);
    }
    assertEquals(1, withThrowable.size(), "Exactly one record must hold a throwable: " + withThrowable);
    return withThrowable.getFirst();
  }

  private static Throwable causeFromFirstFrame() {
    return new Throwable("boom");
  }

  private static Throwable causeFromSecondFrame() {
    return new Throwable("boom");
  }

  @NotNull
  private static Logger getDelegate(@NotNull Map<? super Level, List<Pair<String, Throwable>>> diags) {
    return getDelegate(diags, new CopyOnWriteArrayList<>());
  }

  /// Captures `LogRecord`, because `IdeaLogger` uses both `log(Level, String, Throwable)` and `log(LogRecord)`.
  /// Every `log` overload of the JDK ends in `log(LogRecord)`, so one override sees them all.
  @NotNull
  private static Logger getDelegate(@NotNull Map<? super Level, List<Pair<String, Throwable>>> diags,
                                    @NotNull List<LogRecord> records) {
    java.util.logging.Logger julLogger = new java.util.logging.Logger("", null) {
      @Override
      public void log(LogRecord record) {
        records.add(record);
        if (record.getThrown() != null) {
          diags.computeIfAbsent(record.getLevel(), _ -> new ArrayList<>())
            .add(Pair.create(String.valueOf(record.getMessage()), record.getThrown()));
        }
      }
    };
    julLogger.setLevel(Level.INFO);
    IdeaLogger logger = new IdeaLogger(julLogger);
    assertTrue(IdeaLogger.isMutingFrequentExceptionsEnabled());
    return logger;
  }
}
