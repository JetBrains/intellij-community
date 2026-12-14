package com.intellij.database.datagrid;

import com.intellij.database.extractors.BaseObjectFormatter;
import com.intellij.database.extractors.ObjectFormatter;
import org.jetbrains.annotations.NotNull;

public class BaseObjectNormalizerProvider implements ObjectNormalizerProvider {
  @Override
  public @NotNull ObjectNormalizer createNormalizer() {
    return new BaseObjectNormalizer();
  }

  @Override
  public @NotNull ObjectFormatter getCoupledFormatter() {
    return new BaseObjectFormatter();
  }
}
