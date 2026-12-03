// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.idea.maven.execution;

import com.intellij.execution.process.ProcessOutputType;
import com.intellij.execution.process.ProcessOutputTypes;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.Pair;
import com.intellij.util.WaitFor;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class MavenSimpleConsoleTest {


  @Test
  public void testSmoke() {
    doTest(false, new String[]{
             "first\n",
             "second\n",
             "third\n"
           },
           """
             first
             second
             third
             """
    );
  }

  @Test
  public void testIncompleteLine() {
    doTest(false, new String[]{
             "fi",
             "rst\n",
             "second\n",
             "third\n"
           },
           """
             first
             second
             third
             """
    );
  }

  @Test
  public void testIncompleteLineNewLine() {
    doTest(false, new String[]{
             "fi",
             "rst\n",
             "second\n",
             "third",
             "\n"
           },
           """
             first
             second
             third
             """
    );
  }

  @Test
  public void testFilterSpy() {
    doTest(false, new String[]{
             "fi",
             "rst\n",
             "second\n",
             "[IJ]-spy-output\n",
             "third",
             "\n"
           },
           """
             first
             second
             third
             """
    );
  }

  @Test
  public void testShortStrings() {
    doTest(false, new String[]{
             "1\n",
             "2\n",
             "three\n",
             "[IJ]-spy-output\n",
             "end\n",
             "\n"
           },
           "1\n2\nthree\nend\n\n"
    );
  }

  @Test
  public void testFilterSpySplittedTimes() {
    doTest(false, new String[]{
             "fi",
             "rst\n",
             "second\n",
             "[IJ]-spy-output",
             "-and-this-is-still-spy-output",
             "-and-this-is-still-spy-output again\n",
             "and this is is not",
             "\n"
           },
           "first\nsecond\nand this is is not\n"
    );
  }

  @Test
  public void testFilterSpySeveralTimes() {
    doTest(false, new String[]{
             "fi",
             "rst\n",
             "second\n",
             "[IJ]-spy-output-1\n",
             "[IJ]-spy-output-2\n",
             "third\n",
             "[IJ]-spy-output-3\n",
             "end\n"
           },
           "first\nsecond\nthird\nend\n"
    );
  }

  @Test
  public void testFilterSpySeveralTimesIdea221227() {
    doTest(false, new String[]{
             "fi",
             "rst\n",
             "second\n",
             "[IJ]",
             "-spy-output-",
             "\n",
             "[IJ]-spy-output-3\n",
             "third\n"
           },
           "first\nsecond\nthird\n"
    );
  }

  @Test
  public void testDoNotFilterSpy() {
    doTest(true, new String[]{
             "fi",
             "rst\n",
             "second\n",
             "[IJ]-spy-output-1\n",
             "[IJ]-spy-output-2\n",
             "third\n",
             "[IJ]-spy-output-3\n",
             "end\n"
           },
           """
             first
             second
             [IJ]-spy-output-1
             [IJ]-spy-output-2
             third
             [IJ]-spy-output-3
             end
             """
    );
  }

  @Test
  public void testFilterMaven4OutputNoColor() {
    doTest(false, new String[]{
             "fi",
             "rst\n",
             "second\n",
             "[INFO] [stdout] [IJ]-spy-output-1\n",
             "[INFO] [stdout] [IJ]-spy-output-2\n",
             "third\n",
             "[INFO] [stdout] [IJ]-spy-output-3\n",
             "end\n"
           },
           """
             first
             second
             third
             end
             """,
           true
    );
  }

  @Test
  public void testFilterMaven4OutputColor() {
    doTest(false, new String[]{
             "fi",
             "rst\n",
             "second\n",
             "[\u001B[1m\u001B[94mINFO\u001B[0m] [stdout] [IJ]-spy-output-1\n",
             "[\u001B[1m\u001B[94mINFO\u001B[0m] [stdout] [IJ]-spy-output-1\n",
             "third\n",
             "[\u001B[1m\u001B[94mINFO\u001B[0m] [stdout] [IJ]-spy-output-1\n",
             "end\n"
           },
           """
             first
             second
             third
             end
             """,
           true
    );
  }

  @Test
  public void testAnsiColors() {
    List<Pair<String, Key<Object>>> expected = List.of(
      new Pair<>("[", Key.create("color1")),
      new Pair<>("INFO", Key.create("color2")),
      new Pair<>("]\n", Key.create("color1"))
    );
    List<Pair<String, Key<Object>>> actual = new ArrayList<>();
    MavenSimpleConsoleEventsBuffer buffer =
      new MavenSimpleConsoleEventsBuffer.Builder((l, k) -> actual.add(new Pair<>(l, k))).build();
    for (var item : expected) {
      buffer.addText(item.first, item.second);
    }
    assertEquals(expected, actual);
  }

  @Test
  public void testProcessOutputDuringDebuggerDetach() throws Exception {
    var flushStarted = new CompletableFuture<Void>();
    var nextStdout = Pair.create("b\n", ProcessOutputType.STDOUT);
    var stdoutThread = Thread.currentThread();
    var output = new CopyOnWriteArrayList<Pair<String, Key<Object>>>();
    var buffer = new MavenSimpleConsoleEventsBuffer.Builder((text, type) -> {
      if (text.equals("a") && flushStarted.complete(null)) {
        var stdoutWait = new WaitFor(10_000) {
          @Override
          protected boolean condition() {
            if (output.contains(nextStdout)) return true;
            if (stdoutThread.getState() != Thread.State.BLOCKED) return false;
            var stack = stdoutThread.getStackTrace();
            return stack.length > 0 &&
                   stack[0].getClassName().equals(MavenSimpleConsoleEventsBuffer.class.getName() + "$TypedBuffer") &&
                   stack[0].getMethodName().equals("append");
          }
        };
        assertTrue(stdoutWait.isConditionRealized(), "The stdout writer did not reach the buffer");
      }
      output.add(Pair.create(text, type));
    }).build();

    buffer.addText("a", ProcessOutputType.STDOUT);
    var detach = CompletableFuture.runAsync(() -> buffer.addText("detached\n", ProcessOutputType.SYSTEM));
    flushStarted.get(30, TimeUnit.SECONDS);
    buffer.addText(nextStdout.first, nextStdout.second);
    detach.get(30, TimeUnit.SECONDS);
    assertEquals(List.of(Pair.create("a", ProcessOutputType.STDOUT),
                         Pair.create("detached\n", ProcessOutputType.SYSTEM),
                         nextStdout), output);
  }

  private static void doTest(boolean showSpyOutput, String[] text, String expected) {
    doTest(showSpyOutput, text, expected, false);
  }

  private static void doTest(boolean showSpyOutput, String[] text, String expected, boolean maven4) {
    StringBuilder actual = new StringBuilder();
    MavenSimpleConsoleEventsBuffer buffer =
      new MavenSimpleConsoleEventsBuffer.Builder((l, k) -> actual.append(l))
        .withSpyOutput(showSpyOutput)
        .build();
    for (String s : text) {
      buffer.addText(s, (Key<Object>)ProcessOutputTypes.STDOUT);
    }
    assertEquals(expected, actual.toString());
  }
}