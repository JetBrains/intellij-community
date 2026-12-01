// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.provider;

import com.intellij.openapi.util.Key;

import java.util.Collection;

public final class LombokUserDataKeys {
  public static final Key<Collection<String>> AUGMENTED_ANNOTATIONS = Key.create("lombok.augmented.annotations");
}
