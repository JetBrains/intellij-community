package com.intellij.database.dump;

import com.intellij.database.datagrid.BaseObjectNormalizer;
import com.intellij.database.datagrid.DataGrid;
import com.intellij.database.datagrid.GridColumn;
import com.intellij.database.datagrid.GridDataConsumer;
import com.intellij.database.datagrid.GridDataProducer;
import com.intellij.database.datagrid.GridDataRequest;
import com.intellij.database.datagrid.GridModel;
import com.intellij.database.datagrid.GridPagingModel;
import com.intellij.database.datagrid.GridRow;
import com.intellij.database.datagrid.IdentityDataProducer;
import com.intellij.database.extractors.DataExtractor;
import com.intellij.database.extractors.DataExtractorFactory;
import com.intellij.database.extractors.ExtractionConfig;
import com.intellij.database.run.actions.DumpSourceNameProvider;
import com.intellij.util.io.Out;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Objects;

import static com.intellij.database.run.ui.DataAccessType.DATABASE_DATA;

public abstract class BaseGridHandler extends GridHandler {

  public BaseGridHandler(@NotNull Project project,
                         @NotNull DataGrid target,
                         @NotNull DumpSourceNameProvider<DataGrid> nameProvider,
                         @NotNull ExtractionHelper manager,
                         @NotNull DataExtractorFactory factory,
                         @NotNull ExtractionConfig config) {
    super(project, target, nameProvider, manager, factory, config);
  }

  @Override
  protected int getSubQueryIndex(@NotNull DataGrid source) {
    return 0;
  }

  @Override
  protected int getResultSetIndex(@NotNull DataGrid source) {
    return 0;
  }

  @Override
  protected @Nullable GridDataProducer getProducer(@NotNull DataGrid source, int subQueryIndex, int resulSetIndex) {
    GridPagingModel<GridRow, GridColumn> pageModel = source.getDataHookup().getPageModel();
    GridModel<GridRow, GridColumn> model = source.getDataModel(DATABASE_DATA);
    if (pageModel.isFirstPage() && pageModel.isLastPage() && !hasTruncatedData(model.getColumns(), model.getRows())) {
      return new IdentityDataProducer(new GridDataConsumer.Composite(),
                                      model.getColumns(),
                                      new ArrayList<>(model.getRows()),
                                      0,
                                      0,
                                      new BaseObjectNormalizer());
    }
    return createProducer(source, resulSetIndex);
  }

  protected abstract GridDataProducer createProducer(@NotNull DataGrid grid, int index);

  @Override
  protected @Nullable String getProducerName() {
    return null;
  }

  @Override
  protected @NotNull GridDataRequest createDumpRequest(@NotNull DataGrid source,
                                                       @NotNull DataExtractor extractor,
                                                       @NotNull Out out,
                                                       @NotNull DumpHandlerParameters dumpParameters) {
    return new DumpRequestImpl(dumpParameters.queryText, dumpParameters.selectedColumns, extractor,
                               Objects.requireNonNull(out), null, myConfig, size -> myRowsCount += size);
  }
}
