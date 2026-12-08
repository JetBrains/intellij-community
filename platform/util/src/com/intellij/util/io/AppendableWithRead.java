package com.intellij.util.io;

import org.jetbrains.annotations.NotNull;

public interface AppendableWithRead extends Appendable {
  @NotNull String getString();
}
