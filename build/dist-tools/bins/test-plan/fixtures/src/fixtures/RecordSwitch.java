// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package fixtures;

/** A switch on a record pattern: javac writes the constants of `invokedynamic` and `ldc` of a dynamic constant. */
public final class RecordSwitch {
  private static final int LIMIT = 3;

  record Pair(Object first, Object second) {
  }

  enum Color {RED, GREEN}

  static String describe(Object value) {
    return switch (value) {
      case Pair(String first, String second) -> first + second;
      case Pair pair -> "pair";
      case Color color when color == Color.RED -> "red";
      default -> "other " + LIMIT;
    };
  }
}
