// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.lombokconfig;

public interface LombokNullAnnotationLibrary {
  String getNonNullAnnotation();

  String getNullableAnnotation();

  boolean isTypeUse();
}
