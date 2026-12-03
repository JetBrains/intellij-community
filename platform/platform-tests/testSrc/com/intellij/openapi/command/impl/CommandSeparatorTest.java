// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.command.impl;

import com.intellij.openapi.command.CommandEvent;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.UndoConfirmationPolicy;
import com.intellij.openapi.command.impl.cmd.CmdEvent;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;


@TestApplication
public final class CommandSeparatorTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  private CommandSeparator separator;
  private List<State> separatorOutput;

  @BeforeEach
  public void setUp() {
    separatorOutput = new ArrayList<>();
    separator = createSeparator(separatorOutput);
  }

  @Test
  public void testCC() {
    EdtTestUtil.runInEdtAndWait(() -> {
      startCommand();
      finishCommand();
      assertResult(
        "separator must forward start-finish pair as is",
        State.COMMAND_STARTED,
        State.COMMAND_FINISHED
      );
    });
  }

  @Test
  public void testTT() {
    EdtTestUtil.runInEdtAndWait(() -> {
      startTransparent();
      finishTransparent();
      assertResult(
        "separator must forward transparent start-finish pair as is",
        State.TRANSPARENT_STARTED,
        State.TRANSPARENT_FINISHED
      );
    });
  }

  @Test
  public void testCTTC() {
    EdtTestUtil.runInEdtAndWait(() -> {
      startCommand();
      startTransparent();
      finishTransparent();
      finishCommand();
      assertResult(
        "separator must drop nested transparent start-finish pair",
        State.COMMAND_STARTED,
        State.COMMAND_FINISHED
      );
    });
  }

  @Test
  public void testTCCT() {
    EdtTestUtil.runInEdtAndWait(() -> {
      startTransparent();
      startCommand();
      finishCommand();
      finishTransparent();
      assertResult(
        "separator must drop nested start-finish pair",
        State.TRANSPARENT_STARTED,
        State.TRANSPARENT_FINISHED
      );
    });
  }

  @Test
  public void testCTCT() {
    EdtTestUtil.runInEdtAndWait(() -> {
      startCommand();
      startTransparent();
      finishCommand();
      finishTransparent();
      assertResult(
        "separator must linearize overlapping commands",
        State.COMMAND_STARTED,
        State.COMMAND_FINISHED,
        State.TRANSPARENT_STARTED,
        State.TRANSPARENT_FINISHED
      );
    });
  }

  @Test
  public void testTCTC() {
    EdtTestUtil.runInEdtAndWait(() -> {
      startTransparent();
      startCommand();
      finishTransparent();
      finishCommand();
      assertResult(
        "separator must linearize overlapping commands",
        State.TRANSPARENT_STARTED,
        State.TRANSPARENT_FINISHED
      );
    });
  }

  @Test
  public void testCCCC() {
    EdtTestUtil.runInEdtAndWait(() -> {
      startCommand();
      finishCommand();
      startCommand();
      finishCommand();
      assertResult(
        "separator must forward start-finish pair as is",
        State.COMMAND_STARTED,
        State.COMMAND_FINISHED,
        State.COMMAND_STARTED,
        State.COMMAND_FINISHED
      );
    });
  }

  @Test
  public void testTTTT() {
    EdtTestUtil.runInEdtAndWait(() -> {
      startTransparent();
      finishTransparent();
      startTransparent();
      finishTransparent();
      assertResult(
        "separator must forward transparent start-finish pair as is",
        State.TRANSPARENT_STARTED,
        State.TRANSPARENT_FINISHED,
        State.TRANSPARENT_STARTED,
        State.TRANSPARENT_FINISHED
      );
    });
  }

  @Test
  public void testEmpty() {
    EdtTestUtil.runInEdtAndWait(() -> {
      assertResult("separator must be empty if no commands were added");
    });
  }

  @Test
  public void testNestedCommandFails() {
    EdtTestUtil.runInEdtAndWait(() -> {
      startCommand();
      assertThrows(
        IllegalStateException.class,
        () -> startCommand()
      );
    });
  }

  @Test
  public void testNestedTransparentFails() {
    EdtTestUtil.runInEdtAndWait(() -> {
      startTransparent();
      assertThrows(
        IllegalStateException.class,
        () -> startTransparent()
      );
    });
  }

  @Test
  public void testFinishBeforeStartFails() {
    EdtTestUtil.runInEdtAndWait(() -> {
      assertThrows(
        IllegalStateException.class,
        () -> finishCommand()
      );
    });
  }

  @Test
  public void testTransparentFinishBeforeStartFails() {
    EdtTestUtil.runInEdtAndWait(() -> {
      assertThrows(
        IllegalStateException.class,
        () -> finishTransparent()
      );
    });
  }

  private void startCommand() {
    separator.commandStarted(createCommandEvent());
  }

  private void finishCommand() {
    separator.commandFinished(createCommandEvent());
  }

  private void startTransparent() {
    separator.undoTransparentActionStarted();
  }

  private void finishTransparent() {
    separator.undoTransparentActionFinished();
  }

  private void assertResult(String message, State... expected) {
    assertEquals(
      List.of(expected),
      separatorOutput,
      message
    );
    assertTrue(
      separator.isInitialState(),
      "start-finish pair must leave the separator in the initial state but actual: " + separator.toString()
    );
  }

  private @NotNull CommandEvent createCommandEvent() {
    return new CommandEvent(
      CommandProcessor.getInstance(),
      () -> {},
      "command",
      new Object(),
      projectFixture.get(),
      UndoConfirmationPolicy.DEFAULT,
      false,
      null
    );
  }

  private static @NotNull CommandSeparator createSeparator(List<State> output) {
    return new CommandSeparator(new SeparatedCommandListener() {
      @Override
      public void onCommandStarted(@NotNull CmdEvent cmdStartEvent) {
        output.add(cmdStartEvent.isTransparent() ? State.TRANSPARENT_STARTED : State.COMMAND_STARTED);
      }

      @Override
      public void onCommandFinished(@NotNull CmdEvent cmdFinishEvent) {
        output.add(cmdFinishEvent.isTransparent() ? State.TRANSPARENT_FINISHED : State.COMMAND_FINISHED);
      }

      @Override
      public void onCommandFakeFinished(@NotNull CmdEvent cmdFakeFinishEvent) {
      }
    });
  }

  private enum State {
    COMMAND_STARTED,
    COMMAND_FINISHED,
    TRANSPARENT_STARTED,
    TRANSPARENT_FINISHED,
  }
}
