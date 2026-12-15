// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring;

import com.intellij.testFramework.junit5.RegistryKey;
import com.intellij.testFramework.junit5.TestApplication;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The tests of {@link IntroduceFunctionalVariableTest} with the dialog answers given to the ModCommand.
 */
@TestApplication
@RegistryKey(key = "refactoring.introduceFunctionalVariable.modCommand", value = "true")
public class IntroduceFunctionalVariableOnModCommandTest extends IntroduceFunctionalVariableTest {
  /** The ModCommand reports the error by a message, which fails a test, where the legacy handler shows a hint. */
  @Override
  @Test
  public void testNoSuggestionForInaccessibleInterface() {
    RuntimeException error = assertThrows(RuntimeException.class, super::testNoSuggestionForInaccessibleInterface);
    assertEquals("No applicable functional interfaces found", error.getMessage());
  }

  /** The ModCommand reports an error of the extract method by a message, as above. */
  @Override
  @Test
  public void testIgnoreMethodObjectSuggestion() {
    RuntimeException error = assertThrows(RuntimeException.class, super::testIgnoreMethodObjectSuggestion);
    assertEquals("""
                   Cannot perform refactoring.
                   There are multiple output values for the selected code fragment:
                       x : int,
                       y : int.""", error.getMessage());
  }
}
