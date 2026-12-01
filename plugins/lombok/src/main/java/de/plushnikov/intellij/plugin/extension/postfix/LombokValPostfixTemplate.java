// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.extension.postfix;

public class LombokValPostfixTemplate extends LombokVarValPostfixTemplate {

  public LombokValPostfixTemplate() {
    super("val", "lombok.val name = expr", "lombok.val");
  }
}
