// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.lombokconfig;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LombokNullAnnotationLibraryCustomTest {

  @Test
  void testParseCustom() {
    String valueCustom = "custom:type_use:some.nonNull:some.nullable";

    LombokNullAnnotationLibrary result = LombokNullAnnotationLibraryCustom.parseCustom(valueCustom);

    assertNotNull(result, "The result should not be null");
    assertTrue(result.isTypeUse());
    assertEquals("some.nonNull", result.getNonNullAnnotation());
    assertEquals("some.nullable", result.getNullableAnnotation());
  }

  @Test
  void testParseCustomWithoutType() {
    String valueCustom = "custom:some.nonNull:some.nullable";

    LombokNullAnnotationLibrary result = LombokNullAnnotationLibraryCustom.parseCustom(valueCustom);

    assertNotNull(result, "The result should not be null");
    assertFalse(result.isTypeUse());
    assertEquals("some.nonNull", result.getNonNullAnnotation());
    assertEquals("some.nullable", result.getNullableAnnotation());
  }

  @Test
  void testParseCustomWithoutCustom() {
    String valueCustom = "type_use:some.nonNull:some.nullable";

    LombokNullAnnotationLibrary result = LombokNullAnnotationLibraryCustom.parseCustom(valueCustom);

    assertNull(result, "The result should be null as the input string doesn't start with 'custom:'");
  }

  @Test
  void testParseCustomWithoutValidAnnotations() {
    String valueCustom = "custom:type_use:some%nonNull:some.1nullable";

    LombokNullAnnotationLibrary result = LombokNullAnnotationLibraryCustom.parseCustom(valueCustom);

    assertNull(result, "The result should be null as the annotations are not valid");
  }
}