// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.extension.postfix;

public class LombokVarPostfixTemplate extends LombokVarValPostfixTemplate {

  public LombokVarPostfixTemplate() {
    super("varl", "lombok.var name = expr", "lombok.var");
  }
}
