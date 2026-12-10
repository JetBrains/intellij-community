// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.changeSignature;

import com.intellij.refactoring.changeSignature.ParameterInfo;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.List;

/**
 * The new parameter list of a method, as the value of {@link ModPlanChangeSignatureOptions#PARAMETERS}. The engine parses the option
 * once, so a provider gets a typed value and parses no text. The fields are the fields of the legacy {@link ParameterInfo}, so a
 * provider can convert each parameter to the legacy value with no loss.
 * <p>
 * The text has one parameter on each line: the old index, the name, the type text and the default value, separated by a tab. A line with
 * three fields has no default value. A line with four fields has a default value, which can be empty. In a field, a backslash escapes
 * a tab ({@code \t}), a line feed ({@code \n}), a carriage return ({@code \r}) and a backslash ({@code \\}). The lines are not
 * trimmed, unlike the lines that {@link com.intellij.refactoring.modplan.ModPlanOptionValues} reads. A trim removes the last tab of an
 * empty default value.
 * <p>
 * For example, {@code "0\tname\tString\n-1\tcount\tint\t0"} keeps the first old parameter as {@code String name} and adds the new
 * parameter {@code int count}, with the argument {@code 0} in each call.
 *
 * @param parameters the parameters of the method after the change, in their new order
 */
public record ModPlanSignatureChange(@NotNull @Unmodifiable List<Parameter> parameters) {
  private static final char FIELD_SEPARATOR = '\t';
  private static final char LINE_SEPARATOR = '\n';
  private static final char ESCAPE = '\\';

  public ModPlanSignatureChange {
    parameters = List.copyOf(parameters);
  }

  /**
   * @return the change that {@code text} describes, see {@link ModPlanSignatureChange}; a change with no parameters for an empty text;
   * null if a line has a wrong number of fields, an old index that is not a number or is less than {@link Parameter#NEW_PARAMETER},
   * an empty name, an empty type text or a wrong escape
   */
  public static @Nullable ModPlanSignatureChange parse(@NotNull String text) {
    List<Parameter> parameters = new ArrayList<>();
    for (String rawLine : text.split(String.valueOf(LINE_SEPARATOR), -1)) {
      // A line break of Windows leaves a carriage return at the end of the line. An escaped carriage return is not at the end.
      String line = rawLine.endsWith("\r") ? rawLine.substring(0, rawLine.length() - 1) : rawLine;
      if (line.isEmpty()) continue;
      Parameter parameter = parseLine(line);
      if (parameter == null) return null;
      parameters.add(parameter);
    }
    return new ModPlanSignatureChange(parameters);
  }

  /**
   * @return the text of this change, which {@link #parse} reads back as an equal change; an empty text for no parameters
   */
  public @NotNull @NonNls String format() {
    StringBuilder text = new StringBuilder();
    for (Parameter parameter : parameters) {
      if (!text.isEmpty()) text.append(LINE_SEPARATOR);
      text.append(parameter.oldIndex())
        .append(FIELD_SEPARATOR).append(escape(parameter.name()))
        .append(FIELD_SEPARATOR).append(escape(parameter.typeText()));
      String defaultValue = parameter.defaultValue();
      if (defaultValue != null) {
        text.append(FIELD_SEPARATOR).append(escape(defaultValue));
      }
    }
    return text.toString();
  }

  private static @Nullable Parameter parseLine(@NotNull String line) {
    // The limit -1 keeps the last field when it is empty, so an empty default value stays an empty default value.
    String[] fields = line.split(String.valueOf(FIELD_SEPARATOR), -1);
    if (fields.length != 3 && fields.length != 4) return null;
    int oldIndex;
    try {
      oldIndex = Integer.parseInt(fields[0]);
    }
    catch (NumberFormatException e) {
      return null;
    }
    if (oldIndex < Parameter.NEW_PARAMETER) return null;
    String name = unescape(fields[1]);
    String typeText = unescape(fields[2]);
    if (name == null || name.isEmpty() || typeText == null || typeText.isEmpty()) return null;
    if (fields.length == 3) return new Parameter(oldIndex, name, typeText, null);
    String defaultValue = unescape(fields[3]);
    return defaultValue == null ? null : new Parameter(oldIndex, name, typeText, defaultValue);
  }

  private static @NotNull String escape(@NotNull String field) {
    StringBuilder result = new StringBuilder(field.length());
    for (int i = 0; i < field.length(); i++) {
      char c = field.charAt(i);
      switch (c) {
        case ESCAPE -> result.append(ESCAPE).append(ESCAPE);
        case '\t' -> result.append(ESCAPE).append('t');
        case '\n' -> result.append(ESCAPE).append('n');
        case '\r' -> result.append(ESCAPE).append('r');
        default -> result.append(c);
      }
    }
    return result.toString();
  }

  /** @return the field without its escapes; null if a backslash is the last character or is followed by an unknown character */
  private static @Nullable String unescape(@NotNull String field) {
    StringBuilder result = new StringBuilder(field.length());
    for (int i = 0; i < field.length(); i++) {
      char c = field.charAt(i);
      if (c != ESCAPE) {
        result.append(c);
        continue;
      }
      if (++i == field.length()) return null;
      switch (field.charAt(i)) {
        case ESCAPE -> result.append(ESCAPE);
        case 't' -> result.append('\t');
        case 'n' -> result.append('\n');
        case 'r' -> result.append('\r');
        default -> {
          return null;
        }
      }
    }
    return result.toString();
  }

  /**
   * One parameter of the method after the change.
   *
   * @param oldIndex     the index of the parameter in the old parameter list; {@link #NEW_PARAMETER} for a new parameter
   * @param name         the name of the parameter after the change
   * @param typeText     the type of the parameter after the change, as the language writes it
   * @param defaultValue the argument that the change adds to each call of the method for a new parameter; null if there is none
   */
  public record Parameter(int oldIndex, @NotNull String name, @NotNull String typeText, @Nullable String defaultValue) {
    /** The old index of a new parameter, the same value as in the legacy change signature. */
    public static final int NEW_PARAMETER = ParameterInfo.NEW_PARAMETER;

    /**
     * @throws IllegalArgumentException if {@code oldIndex} is less than {@link #NEW_PARAMETER}, or the name or the type text is empty:
     *                                  {@link ModPlanSignatureChange#parse} reads no such parameter
     */
    public Parameter {
      if (oldIndex < NEW_PARAMETER) {
        throw new IllegalArgumentException("Wrong old index: " + oldIndex);
      }
      if (name.isEmpty()) {
        throw new IllegalArgumentException("Empty name");
      }
      if (typeText.isEmpty()) {
        throw new IllegalArgumentException("Empty type text");
      }
    }
  }
}
