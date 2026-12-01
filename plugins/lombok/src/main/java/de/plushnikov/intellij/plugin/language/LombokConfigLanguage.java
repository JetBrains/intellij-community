// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.language;

import com.intellij.lang.Language;

public class LombokConfigLanguage extends Language {
  public static final LombokConfigLanguage INSTANCE = new LombokConfigLanguage();

  private LombokConfigLanguage() {
    super("Lombok.Config");
  }
}
