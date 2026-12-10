package com.intellij.database.datagrid;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NlsContexts;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;

public interface GridErrorInfo {
  @Nullable
  Throwable getOriginalThrowable();

  @NotNull
  @NlsContexts.NotificationContent
  @NlsContexts.DetailedDescription
  String getMessage();
  @NotNull List<Fix> getFixes();

  interface Fix {
    @Nls
    String getName();

    void apply(@NotNull Project project);
  }

  static @NotNull GridErrorInfo create(@Nls @NotNull String message) {
    return new SimpleGridErrorInfo(message, null);
  }

  static @NotNull GridErrorInfo create(@NotNull Throwable throwable) {
    return new SimpleGridErrorInfo(GridUtilCore.getLongMessage(throwable), throwable);
  }
}

final class SimpleGridErrorInfo implements GridErrorInfo {
  private final @Nls String myMessage;
  private final Throwable myThrowable;

  SimpleGridErrorInfo(@Nls @NotNull String message, @Nullable Throwable throwable) {
    myMessage = message;
    myThrowable = throwable;
  }

  @Override
  public @NotNull String getMessage() {
    return myMessage;
  }

  @Override
  public @Nullable Throwable getOriginalThrowable() {
    return myThrowable;
  }

  @Override
  public @NotNull List<Fix> getFixes() {
    return Collections.emptyList();
  }
}
