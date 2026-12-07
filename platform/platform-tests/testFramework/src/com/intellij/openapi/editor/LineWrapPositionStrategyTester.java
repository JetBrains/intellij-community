// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor;

import com.intellij.openapi.editor.impl.SoftWrapEngine;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.TestOnly;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * The JUnit 6 replacement of {@link AbstractLineWrapPositionStrategyTest}.
 * <p>
 * A test calls the static helpers with its strategy, for example {@code doTest(new DefaultLineWrapPositionStrategy(), "a <WRAP>b<EDGE>c")}.
 * The document text marks the expected wrap offset with {@code <WRAP>} and the maximum preferred offset with {@code <EDGE>}.
 * The text must hold one line.
 * <p>
 * The helpers give the strategy a {@link Project} stub and a {@link Document} stub, as the jmock mocks of the old base did.
 * The project stub fails on each call.
 * The document stub answers only {@code getCharsSequence}, {@code getLineNumber}, and {@code getLineStartOffset(0)} and {@code getLineEndOffset(0)}.
 * It fails on each other call.
 * The helpers compare the offsets with {@code assertSame}, as the old base did.
 */
@TestOnly
public final class LineWrapPositionStrategyTester {
  private static final String EDGE_MARKER = "<EDGE>";
  private static final String WRAP_MARKER = "<WRAP>";

  private LineWrapPositionStrategyTester() {
  }

  public static void doTest(@NotNull LineWrapPositionStrategy strategy, @NotNull String document) {
    doTest(strategy, document, true);
  }

  public static void doTest(@NotNull LineWrapPositionStrategy strategy, @NotNull String document, boolean allowToBeyondMaxPreferredOffset) {
    Context context = new Context(document);
    context.init();
    int actual = strategy.calculateWrapPosition(
      createDocumentStub(context.document), createProjectStub(), 0, context.document.length(), context.edgeIndex,
      allowToBeyondMaxPreferredOffset, true
    );
    assertSame(context.wrapIndex, actual);
  }

  public static void doTestDefaultWrap(@NotNull LineWrapPositionStrategy strategy, @NotNull String text, int expectedResult) {
    int offset = SoftWrapEngine.findWrapPosition(text, text.length() - 1, 1, strategy);
    assertSame(expectedResult, offset);
  }

  private static @NotNull Project createProjectStub() {
    return createStub(Project.class, (method, args) -> {
      throw unexpectedCall(method);
    });
  }

  private static @NotNull Document createDocumentStub(@NotNull String text) {
    return createStub(Document.class, (method, args) -> {
      switch (method.getName()) {
        case "getCharsSequence":
          if (args == null) return text;
          break;
        case "getLineNumber":
          if (args != null && args.length == 1) return 0;
          break;
        case "getLineStartOffset":
          if (args != null && args.length == 1 && (Integer)args[0] == 0) return 0;
          break;
        case "getLineEndOffset":
          if (args != null && args.length == 1 && (Integer)args[0] == 0) return text.length();
          break;
      }
      throw unexpectedCall(method);
    });
  }

  private interface StubAnswer {
    Object answer(@NotNull Method method, Object[] args);
  }

  private static <T> @NotNull T createStub(@NotNull Class<T> type, @NotNull StubAnswer answer) {
    Object stub = Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
      if (method.getDeclaringClass() == Object.class) {
        switch (method.getName()) {
          case "equals":
            return proxy == args[0];
          case "hashCode":
            return System.identityHashCode(proxy);
          case "toString":
            return type.getSimpleName() + " stub";
        }
      }
      return answer.answer(method, args);
    });
    return type.cast(stub);
  }

  private static @NotNull AssertionError unexpectedCall(@NotNull Method method) {
    return new AssertionError("Unexpected call of the stub: " + method);
  }

  /**
   * Parses the test data.
   * <p>
   * The class is line-oriented. It expects a document without line feeds.
   */
  private static final class Context {
    private final StringBuilder buffer = new StringBuilder();
    private final String rawDocument;

    private String document;
    private int index;
    private int wrapIndex = -1;
    private int tmpWrapIndex;
    private int edgeIndex;
    private int tmpEdgeIndex;

    Context(String rawDocument) {
      if (rawDocument.contains("\n")) {
        throw new IllegalArgumentException(
          String.format("Don't expect to test multi-line documents but the one is detected: '%s'", rawDocument)
        );
      }
      this.rawDocument = rawDocument;
    }

    void init() {
      tmpWrapIndex = rawDocument.indexOf(WRAP_MARKER);
      tmpEdgeIndex = rawDocument.indexOf(EDGE_MARKER);
      if (tmpWrapIndex >= 0 && tmpEdgeIndex >= 0) {
        if (tmpWrapIndex < tmpEdgeIndex) {
          processWrap();
          processMaxPreferredIndex();
        }
        else {
          processMaxPreferredIndex();
          processWrap();
        }
      }
      else {
        if (tmpWrapIndex >= 0) {
          processWrap();
        }
        if (tmpEdgeIndex >= 0) {
          processMaxPreferredIndex();
        }
      }

      buffer.append(rawDocument.substring(index));
      document = buffer.toString();
      if (edgeIndex <= 0) {
        edgeIndex = document.length();
      }
    }

    private void processWrap() {
      buffer.append(rawDocument, index, tmpWrapIndex);
      index = tmpWrapIndex + WRAP_MARKER.length();
      wrapIndex = buffer.length();
      if (rawDocument.indexOf(WRAP_MARKER, index) >= 0) {
        throw new IllegalArgumentException(String.format("More than one wrap indicator is found at the document '%s'", rawDocument));
      }
    }

    private void processMaxPreferredIndex() {
      buffer.append(rawDocument, index, tmpEdgeIndex);
      index = tmpEdgeIndex + EDGE_MARKER.length();
      edgeIndex = buffer.length();
      if (rawDocument.indexOf(EDGE_MARKER, index) >= 0) {
        throw new IllegalArgumentException(String.format("More than one max preferred offset is found at the document '%s'", rawDocument));
      }
    }
  }
}
