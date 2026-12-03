// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.internal;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

public class DumpTestEnvironmentTest {
  @Test
  public void testSecretParameters() {
    assertTrue(isSecretParameter("bla-token"));
    assertTrue(isSecretParameter("bla.secret.param"));
    assertTrue(isSecretParameter("idea.pasSword"));
    assertTrue(isSecretParameter("npm.auth.KEY"));
  }

  private static boolean isSecretParameter(String name) {
    for (String word : name.split("\\W+")) {
      if (word.equalsIgnoreCase("secret") ||
          word.equalsIgnoreCase("token") ||
          word.equalsIgnoreCase("key") ||
          word.equalsIgnoreCase("password")) {
        return true;
      }
    }

    return false;
  }
}
