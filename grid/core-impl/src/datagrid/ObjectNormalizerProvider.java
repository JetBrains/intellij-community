package com.intellij.database.datagrid;

import com.intellij.database.extractors.ObjectFormatter;
import org.jetbrains.annotations.NotNull;

public interface ObjectNormalizerProvider {
  @NotNull
  ObjectNormalizer createNormalizer();

  @NotNull
  ObjectFormatter getCoupledFormatter();
}
