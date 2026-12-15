// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.build;

import com.intellij.build.events.BuildEvent;
import com.intellij.execution.filters.Filter;
import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.execution.process.AnsiEscapeDecoder;
import com.intellij.execution.process.ProcessOutputType;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.psi.search.GlobalSearchScope;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * @author Vladislav.Soroka
 */
public final class BuildTextConsoleView extends ConsoleViewImpl implements BuildProgressListener {

  // Regex to find the cursor up ("ESC[nA}") escape sequence in a line
  private static final Pattern CURSOR_UP = Pattern.compile("\u001B\\[(\\d*)A");

  private final AnsiEscapeDecoder myAnsiEscapeDecoder = new AnsiEscapeDecoder();
  private final List<EditorCustomizer> myEditorCustomizers;

  @ApiStatus.Internal
  public BuildTextConsoleView(
    @NotNull Project project,
    boolean viewer,
    @NotNull List<? extends Filter> executionFilters,
    @NotNull List<EditorCustomizer> editorCustomizers
  ) {
    super(project, GlobalSearchScope.allScope(project), viewer, true);
    this.myEditorCustomizers = editorCustomizers;
    executionFilters.forEach(this::addMessageFilter);
  }

  public BuildTextConsoleView(
    @NotNull Project project,
    boolean viewer,
    @NotNull List<? extends Filter> executionFilters
  ) {
    this(project, viewer, executionFilters, new ArrayList<>());
  }

  @Override
  protected @NotNull EditorEx doCreateConsoleEditor() {
    var editor = super.doCreateConsoleEditor();
    myEditorCustomizers.forEach(customizer -> customizer.customize(editor));
    return editor;
  }

  @Override
  public void onEvent(@NotNull Object buildId, @NotNull BuildEvent event) { }

  /**
   * @deprecated Use the {@link ConsoleViewImpl#print} function instead
   */
  @Deprecated
  public void append(@NotNull String text, boolean isStdOut) {
    print(text, isStdOut ? ProcessOutputType.STDOUT : ProcessOutputType.STDERR);
  }

  public void print(@NotNull String text, @NotNull Key<?> outputType) {
    escapeText(text, outputType, (decodedText, attributes) ->
      print(decodedText, ConsoleViewContentType.getConsoleViewType(attributes))
    );
  }

  /**
   * Decodes the ANSI escape codes in the text.
   * The cursor up code {@code ESC[nA} removes the lines above, as {@link #removeLinesAbove} does.
   * The decoder drops the other control codes, for example {@code ESC[K}.
   */
  private void escapeText(@NotNull String text, @NotNull Key<?> outputType, @NotNull AnsiEscapeDecoder.ColoredTextAcceptor acceptor) {
    Matcher matcher = CURSOR_UP.matcher(text);
    int start = 0;
    while (matcher.find()) {
      myAnsiEscapeDecoder.escapeText(text.substring(start, matcher.start()), outputType, acceptor);
      String count = matcher.group(1);
      removeLinesAbove(count.isEmpty() ? 1 : Integer.parseInt(count));
      start = matcher.end();
    }
    myAnsiEscapeDecoder.escapeText(text.substring(start), outputType, acceptor);
  }

  @ApiStatus.Internal
  public static void print(
    @NotNull ConsoleViewImpl consoleView,
    @NotNull String text,
    @NotNull Key<?> outputType,
    @NotNull Object textId
  ) {
    if (consoleView instanceof BuildTextConsoleView buildTextConsoleView) {
      buildTextConsoleView.escapeText(text, outputType, (decodedText, attributes) ->
        buildTextConsoleView.printWithReference(decodedText, ConsoleViewContentType.getConsoleViewType(attributes), textId)
      );
    }
    else {
      consoleView.printWithReference(text, ConsoleViewContentType.getConsoleViewType(outputType), textId);
    }
  }

  @ApiStatus.Internal
  public static void print(@NotNull ConsoleView consoleView, @NotNull String text, @NotNull Key<?> outputType) {
    if (consoleView instanceof BuildTextConsoleView buildTextConsoleView) {
      // Route through the ANSI-decoding print so that escape sequences in the build output are converted into text
      // attributes instead of leaking into the console document (mirrors the old per-node console).
      buildTextConsoleView.print(text, outputType);
    }
    else {
      consoleView.print(text, ConsoleViewContentType.getConsoleViewType(outputType));
    }
  }

  @ApiStatus.Internal
  @FunctionalInterface
  public interface EditorCustomizer {
    void customize(@NotNull EditorEx editor);
  }
}

