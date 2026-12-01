// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.language;

import com.intellij.lexer.FlexAdapter;

public class LombokConfigLexerAdapter extends FlexAdapter {
  public LombokConfigLexerAdapter() {
    super(new LombokConfigLexer(null));
  }
}
