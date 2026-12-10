// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.thirdparty;

import de.plushnikov.intellij.plugin.processor.field.AccessorsInfo;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;

public class LombokUtilsAllWitherTest {

  private final List<String> result = new ArrayList<>();

  private void makeResults(String fieldName, boolean isBoolean) {
    result.clear();

    final AccessorsInfo accessorsInfo = AccessorsInfo.DEFAULT;
    result.addAll(LombokUtils.toAllWitherNames(accessorsInfo, fieldName, isBoolean));
  }

  @Test
  public void testToAllWitherNames_NonBoolean() {
    makeResults("myField", false);

    assertThat(result, is(Collections.singletonList("withMyField")));
  }

  @Test
  public void testToAllWitherNames_NonBoolean_Uppercase() {
    makeResults("myField", false);

    assertThat(result, is(Collections.singletonList("withMyField")));
  }

  @Test
  public void testToAllWitherNames_NonBoolean_Uppercase_Multiple() {
    makeResults("MYField", false);

    assertThat(result, is(Collections.singletonList("withMYField")));
  }

  @Test
  public void testToAllWitherNames_Boolean() {
    makeResults("myField", true);

    assertThat(result, is(Collections.singletonList("withMyField")));
  }

  @Test
  public void testToAllWitherNames_Boolean_Uppercase() {
    makeResults("MyField", true);

    assertThat(result, is(Collections.singletonList("withMyField")));
  }

  @Test
  public void testToAllWitherNames_Boolean_is_Lowercase() {
    makeResults("ismyField", true);

    assertThat(result, is(Collections.singletonList("withIsmyField")));
  }

  @Test
  public void testToAllWitherNames_Boolean_is_Uppercase() {
    makeResults("isMyField", true);

    assertThat(result, is(Arrays.asList("withIsMyField", "withMyField")));
  }

  @Test
  public void testToAllWitherNames_Boolean_IS() {
    makeResults("ISmyField", true);

    assertThat(result, is(Collections.singletonList("withISmyField")));
  }

  @SuppressWarnings("NonAsciiCharacters")
  @Test
  public void testToAllWitherNames_NonBoolean_SpecialCharacter() {
    makeResults("ß", false);

    assertThat(result, is(Collections.singletonList("withß")));
  }

  @SuppressWarnings("NonAsciiCharacters")
  @Test
  public void testToAllWitherNames_NonBoolean_MultipleSpecialCharacters() {
    makeResults("ßßß", false);

    assertThat(result, is(Collections.singletonList("withßßß")));
  }

  @SuppressWarnings("NonAsciiCharacters")
  @Test
  public void testToAllWitherNames_NonBoolean_Cyrillic() {
    makeResults("ы", false);

    assertThat(result, is(Collections.singletonList("withЫ")));
  }
}
