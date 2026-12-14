package com.intellij.database.datagrid;

import org.jetbrains.annotations.NotNull;

/**
 * The grid side of the dump pipeline. The database bus uses {@code DataProducer}.
 */
public interface GridDataProducer {

  void processRequest(@NotNull GridDataConsumer request);
}
