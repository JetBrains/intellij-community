// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.execution;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

public class MessageTest {
  @Test
  public void messageBundleTest() {
    Assertions.assertNotEquals(
      "!message.error.happened.0!",
      ExecutionBundle.message("message.error.happened.0", "value"),
      "ExecutionBundle.properties was broken"
    );
  }
}
