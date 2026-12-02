// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.updater;

import java.util.List;
import java.util.Objects;

public record ValidationResult(
  Kind kind,
  String path,
  Action action,
  @UpdaterUI.Message String message,
  String details,
  List<Option> options
) implements Comparable<ValidationResult> {
  public enum Kind {
    INFO, CONFLICT, ERROR
  }

  public enum Action {
    CREATE, UPDATE, DELETE, VALIDATE
  }

  public enum Option {
    NONE, IGNORE, KEEP, REPLACE, DELETE, KILL_PROCESS
  }

  public ValidationResult(Kind kind, String path, Action action, @UpdaterUI.Message String message, Option... options) {
    this(kind, path, action, message, "", List.of(options));
  }

  public ValidationResult(Kind kind, String path, Action action, @UpdaterUI.Message String message, String details, Option... options) {
    this(kind, path, action, message, details, List.of(options));
  }

  @Override
  public String toString() {
    var prefix = switch (kind) {
      case CONFLICT -> "?";
      case ERROR -> "!";
      case INFO -> "";
    };
    return prefix + action + " " + path + ": " + message + " (" + options + ")";
  }

  @Override
  public boolean equals(Object o) {
    return this == o || (
      o instanceof ValidationResult result &&
      kind == result.kind &&
      path.equals(result.path) &&
      action == result.action &&
      message.equals(result.message) &&
      options.equals(result.options)
    );
  }

  @Override
  public int hashCode() {
    return Objects.hash(kind, path, action, message, options);
  }

  @Override
  public int compareTo(ValidationResult o) {
    return path.compareToIgnoreCase(o.path);
  }
}
