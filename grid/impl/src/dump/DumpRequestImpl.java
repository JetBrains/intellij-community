package com.intellij.database.dump;


import com.intellij.database.datagrid.GridColumn;
import com.intellij.database.datagrid.GridDataConsumer;
import com.intellij.database.datagrid.GridDataRequest;
import com.intellij.database.datagrid.GridRow;
import com.intellij.database.datagrid.ModelIndexSet;
import com.intellij.database.extractors.DataExtractor;
import com.intellij.database.extractors.ExtractionConfig;
import com.intellij.util.io.Out;
import com.intellij.openapi.util.UserDataHolderBase;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.concurrency.AsyncPromise;

import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

public class DumpRequestImpl extends UserDataHolderBase implements GridDataRequest, GridDataConsumer {
  private final AsyncPromise<Void> promise = new AsyncPromise<>();
  private final DumpRequestDelegate myDelegate;

  public DumpRequestImpl(@NotNull String query,
                         @Nullable ModelIndexSet<GridColumn> columns,
                         @NotNull DataExtractor extractor,
                         @NotNull Out out,
                         @Nullable String name,
                         @NotNull ExtractionConfig config,
                         @NotNull Consumer<Integer> addRowCount) {
    myDelegate = new DumpRequestDelegate(0, query, columns, extractor, out, name, config, addRowCount);
  }

  @Override
  public void setColumns(int subQueryIndex, int resultSetIndex, GridColumn @NotNull [] columns, int firstRowNum) {
    myDelegate.setColumns(subQueryIndex, resultSetIndex, columns, firstRowNum);
  }

  @Override
  public void setInReference(@NotNull Object reference) {
    myDelegate.setInReference(reference);
  }

  @Override
  public void updateColumns(GridColumn @NotNull [] columns) {
    myDelegate.updateColumns(columns);
  }

  @Override
  public void setOutReferences(@NotNull Set<Object> references) {
    myDelegate.setOutReferences(references);
  }

  @Override
  public void addRows(@NotNull List<? extends GridRow> rows) {
    myDelegate.addRows(rows);
  }

  @Override
  public void afterLastRowAdded(int total) {
    myDelegate.afterLastRowAdded(total);
  }

  @Override
  public @NotNull AsyncPromise<Void> getPromise() {
    return promise;
  }
}