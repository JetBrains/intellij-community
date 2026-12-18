// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.diagnostic;

import com.intellij.openapi.util.text.StringUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.PrintWriter;
import java.io.Writer;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.logging.Formatter;
import java.util.logging.LogRecord;

public class IdeaLogRecordFormatter extends Formatter {
  private static final String LINE_SEPARATOR = System.lineSeparator();

  private final long logCreation;
  private final boolean withDateTime;

  public IdeaLogRecordFormatter() {
    this(true);
  }

  public IdeaLogRecordFormatter(boolean withDateTime) {
    this(withDateTime, null);
  }

  public IdeaLogRecordFormatter(boolean withDateTime, @Nullable IdeaLogRecordFormatter copyFrom) {
    this.withDateTime = withDateTime;
    logCreation = copyFrom == null ? System.currentTimeMillis() : copyFrom.getStartedMillis();
  }

  protected long getStartedMillis() {
    return logCreation;
  }

  @Override
  public String format(LogRecord record) {
    long recordMillis = record.getMillis(), startedMillis = getStartedMillis();
    StringBuilder sb = new StringBuilder();

    if (withDateTime) {
      LocalDateTime date = LocalDateTime.ofInstant(Instant.ofEpochMilli(recordMillis), ZoneId.systemDefault());
      sb.append(date.getYear());
      sb.append('-');
      appendWithPadding(sb, Integer.toString(date.getMonthValue()), 2, '0');
      sb.append('-');
      appendWithPadding(sb, Integer.toString(date.getDayOfMonth()), 2, '0');
      sb.append(' ');
      appendWithPadding(sb, Integer.toString(date.getHour()), 2, '0');
      sb.append(':');
      appendWithPadding(sb, Integer.toString(date.getMinute()), 2, '0');
      sb.append(':');
      appendWithPadding(sb, Integer.toString(date.getSecond()), 2, '0');
      sb.append(',');
      appendWithPadding(sb, Long.toString(recordMillis % 1000), 3, '0');
      sb.append(' ');
    }

    sb.append('[');
    appendWithPadding(sb, startedMillis == 0 ? "-------" : String.valueOf(recordMillis - startedMillis), 7, ' ');
    sb.append("] ");

    appendWithPadding(sb, LogLevel.getPrettyLevelName(record.getLevel()), 6, ' ');

    sb.append(" - ")
      .append(smartAbbreviate(record.getLoggerName()))
      .append(" - ")
      .append(formatMessage(record))
      .append(LINE_SEPARATOR);

    if (record.getThrown() != null) {
      appendThrowable(record.getThrown(), sb);
    }

    return sb.toString();
  }

  private static void appendWithPadding(StringBuilder sb, String s, int width, char padChar) {
    for (int i = 0, padding = width - s.length(); i < padding; i++) sb.append(padChar);
    sb.append(s);
  }

  @ApiStatus.Internal
  public static String smartAbbreviate(String category) {
    if (category == null) return null;

    StringBuilder result = new StringBuilder();
    int pos = 0, nextDot;
    if (category.startsWith("#")) {
      result.append('#');
      pos++;
    }
    if (!(category.startsWith("com.intellij", pos) ||
          category.startsWith("com.jetbrains", pos) ||
          category.startsWith("org.jetbrains", pos))) {
      return category;
    }
    while ((nextDot = category.indexOf('.', pos)) >= 0) {
      result.append(category.charAt(pos)).append('.');
      pos = nextDot + 1;
    }
    result.append(category.substring(pos));
    return result.toString();
  }

  public static @NotNull String formatThrowable(@NotNull Throwable thrown) {
    StringBuilder sb = new StringBuilder();
    appendThrowable(thrown, sb);
    return sb.toString();
  }

  private static void appendThrowable(Throwable thrown, StringBuilder sb) {
    // An `UnhandledException` is a wrapper. Report the real cause. See IJPL-254578.
    Throwable realCause = UnhandledException.unwrapIfUnhandled(thrown).getRealCause();
    HeadAndTailWriter writer = new HeadAndTailWriter();
    realCause.printStackTrace(new PrintWriter(writer));
    writer.appendTo(sb);
  }

  /**
   * Keeps only the first {@link #MAX_HEAD_LINES} and the last {@link #MAX_TAIL_LINES} non-empty lines of the text written to it,
   * so a huge stack trace is never held in memory whole.
   */
  private static final class HeadAndTailWriter extends Writer {
    private static final int MAX_HEAD_LINES = 1024;
    private static final int MAX_TAIL_LINES = 256;

    private final StringBuilder myHead = new StringBuilder();
    private int myHeadLines;
    private final ArrayDeque<String> myTail = new ArrayDeque<>();
    private final StringBuilder myTailBreaks = new StringBuilder();
    private boolean myTailCut;
    private final StringBuilder myLine = new StringBuilder();

    @Override
    public void write(@NotNull String str, int off, int len) {
      int end = off + len;
      while (off < end) {
        int lf = str.indexOf('\n', off);
        if (lf < 0 || lf >= end) {
          myLine.append(str, off, end);
          return;
        }
        myLine.append(str, off, lf + 1);
        endLine();
        off = lf + 1;
      }
    }

    @Override
    public void write(char @NotNull [] buf, int off, int len) {
      write(new String(buf, off, len), 0, len);
    }

    /**
     * An empty line does not count toward the cap, as in the old count over {@link StringUtil#splitByLines(String)}.
     * In the tail, empty lines wait in {@link #myTailBreaks} and join the next line; once the tail is cut,
     * they are dropped, since the split of the cut text drops them too.
     */
    private void endLine() {
      boolean empty = "\n".contentEquals(myLine) || "\r\n".contentEquals(myLine);
      if (myTail.isEmpty() && (empty || myHeadLines < MAX_HEAD_LINES)) {
        myHead.append(myLine);
        if (!empty) {
          myHeadLines++;
        }
      }
      else if (empty) {
        if (!myTailCut) {
          myTailBreaks.append(myLine);
        }
      }
      else {
        if (myTailBreaks.length() == 0) {
          myTail.addLast(myLine.toString());
        }
        else {
          myTail.addLast(myTailBreaks.append(myLine).toString());
          myTailBreaks.setLength(0);
        }
        if (myTail.size() > MAX_TAIL_LINES) {
          myTail.removeFirst();
          myTailCut = true;
        }
      }
      myLine.setLength(0);
    }

    void appendTo(@NotNull StringBuilder sb) {
      if (myLine.length() > 0) {
        endLine();
      }
      if (myTailCut) {
        myHead.append("\t...\n");
      }
      for (String line : myTail) {
        myHead.append(line);
      }
      if (myTailCut) {
        sb.append(String.join(LINE_SEPARATOR, StringUtil.splitByLines(myHead.toString())));
      }
      else {
        sb.append(myHead).append(myTailBreaks);
      }
    }

    @Override
    public void flush() { }

    @Override
    public void close() { }
  }
}
