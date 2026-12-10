// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.processor.clazz.log;

import de.plushnikov.intellij.plugin.processor.clazz.log.AbstractLogProcessor.LoggerInitializerParameter;
import de.plushnikov.intellij.plugin.processor.clazz.log.CustomLogParser.LoggerInitializerDeclaration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;

import static java.util.Arrays.asList;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;


public class CustomLogParserTest {

  public static String[] invalid() {
    return new String[] {
      "", "abc", "abc def ()", "C.m()()())", "C C.m(123)"
    };
  }

  // lombok itself validates these, do we need to validate them too?
  public static String[] invalidButPassing() {
    return new String[] {
      "123 456.789()", "A   B   .  .  .  ()"
    };
  }

  public static String[] validType() {
    return new String[] {
      "A.m()", "A A.m()", "A.m()(NAME,TOPIC)"
    };
  }

  @ParameterizedTest
  @MethodSource("invalid")
  public void parseLoggerTypeInvalid(String invalid) {
    assertNull(CustomLogParser.parseLoggerType(invalid));
  }

  @ParameterizedTest
  @MethodSource("validType")
  public void parseLoggerTypeValid(String valid) {
    assertEquals("A", CustomLogParser.parseLoggerType(valid));
  }

  public static String[] validInitializer() {
    return new String[] {
      "A B.m()", "B.m()", "B.m(NAME,NULL)(TOPIC)"
    };
  }

  @ParameterizedTest
  @MethodSource("invalid")
  public void parseLoggerInitializerInvalid(String invalid) {
    assertNull(CustomLogParser.parseLoggerInitializer(invalid));
  }

  @ParameterizedTest
  @MethodSource("validInitializer")
  public void parseLoggerInitializerValid(String valid) {
    assertEquals("B.m(%s)", CustomLogParser.parseLoggerInitializer(valid));
  }

  @ParameterizedTest
  @MethodSource("invalid")
  public void parseInitializerParametersInvalid(String invalid) {
    assertNull(CustomLogParser.parseInitializerParameters(invalid));
  }

  public static String[] invalidParameters() {
    return new String[] {
      "B.m(XYZ)", "B.m()()", "B.m(NAME,,NULL)", "B.m(NAME)(NAME,TOPIC)(NULL)", "B.m(NAME)(NAME,TOPIC)(NULL,TOPIC)"
    };
  }

  @SuppressWarnings("ArraysAsListWithZeroOrOneArgument") // makes it more symmetric
  public static T[] validParameters() {
    return new T[] {
      t("B.m()", null, asList()),
      t("B.m(NAME)", null, asList(LoggerInitializerParameter.NAME)),
      t("B.m(TYPE)", null, asList(LoggerInitializerParameter.TYPE)),
      t("B.m(NULL)", null, asList(LoggerInitializerParameter.NULL)),

      t("B.m(NAME,NULL,NAME)", null,
        asList(LoggerInitializerParameter.NAME, LoggerInitializerParameter.NULL, LoggerInitializerParameter.NAME)),
      t("B.m(NAME,TOPIC)", asList(LoggerInitializerParameter.NAME, LoggerInitializerParameter.TOPIC), null),
      t("B.m(TOPIC,TOPIC)(NULL)", asList(LoggerInitializerParameter.TOPIC, LoggerInitializerParameter.TOPIC),
        asList(LoggerInitializerParameter.NULL)),
      t("B.m()(TOPIC,TYPE)", asList(LoggerInitializerParameter.TOPIC, LoggerInitializerParameter.TYPE), asList())
    };
  }

  @ParameterizedTest
  @MethodSource("invalidParameters")
  public void parseInitializerParametersInvalid2(String invalid) {
    assertNull(CustomLogParser.parseInitializerParameters(invalid));
  }

  @ParameterizedTest
  @MethodSource("validParameters")
  public void parseInitializerParametersValid(T valid) {
    assertEquals(valid.declaration, CustomLogParser.parseInitializerParameters(valid.input));
  }

  // utils


  private static class T {
    private final String input;
    private final LoggerInitializerDeclaration declaration;

    T(String input, LoggerInitializerDeclaration declaration) {
      this.input = input;
      this.declaration = declaration;
    }

    @Override
    public String toString() {
      return input;
    }
  }

  private static T t(String input, List<LoggerInitializerParameter> withTopic, List<LoggerInitializerParameter> withoutTopic) {
    return new T(input, new LoggerInitializerDeclaration(withTopic, withoutTopic));
  }
}
