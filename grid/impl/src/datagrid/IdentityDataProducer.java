package com.intellij.database.datagrid;

import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.List;

/**
* @author gregsh
*/
public class IdentityDataProducer implements GridDataProducer {
  private final GridDataConsumer myConsumer;
  private final List<? extends GridColumn> myColumns;
  private final List<? extends GridRow> myRows;
  private final int mySubQueryIndex;
  private final int myResultSetIndex;
  private final ObjectNormalizer myNormalizer;

  public IdentityDataProducer(GridDataConsumer consumer, List<? extends GridColumn> columns, List<? extends GridRow> rows,
                              int subQueryIndex, int resultSetIndex, @NotNull ObjectNormalizer normalizer) {
    myConsumer = consumer;
    myColumns = columns;
    myRows = rows;
    mySubQueryIndex = subQueryIndex;
    myResultSetIndex = resultSetIndex;
    myNormalizer = normalizer;
  }

  @Override
  public void processRequest(@NotNull GridDataRequest r) {
    GridDataConsumer consumer = r instanceof GridDataConsumer ?
                                new GridDataConsumer.Composite(Arrays.asList(myConsumer, (GridDataConsumer)r)) :
                                myConsumer;
    int rowNum = myRows.isEmpty() ? 0 : myRows.get(0).getRowNum();

    try {
      consumer.setColumns(mySubQueryIndex, myResultSetIndex, myColumns.toArray(new GridColumn[0]), rowNum);
      ObjectNormalizer.convertRows(myNormalizer, myRows, myColumns);
      doAddRows(consumer, myRows);
      consumer.afterLastRowAdded(myRows.size());
      r.getPromise().setResult(null);
    }
    catch (Exception e) {
      r.getPromise().setError(e);
    }
  }

  protected void doAddRows(GridDataConsumer handler, List<? extends GridRow> rows) {
    handler.addRows(rows);
  }
}
