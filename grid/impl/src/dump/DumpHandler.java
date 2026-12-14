package com.intellij.database.dump;

import com.intellij.concurrency.AsyncFutureFactory;
import com.intellij.concurrency.AsyncFutureResult;
import com.intellij.database.DataGridBundle;
import com.intellij.database.datagrid.DataGridNotifications;
import com.intellij.database.datagrid.GridColumn;
import com.intellij.database.datagrid.GridDataProducer;
import com.intellij.database.datagrid.GridDataRequest;
import com.intellij.database.datagrid.GridUtilCore;
import com.intellij.database.datagrid.ModelIndexSet;
import com.intellij.database.extractors.DataExtractor;
import com.intellij.database.extractors.DataExtractorFactory;
import com.intellij.database.extractors.ExtractionConfig;
import com.intellij.database.extractors.ExtractorConfig;
import com.intellij.database.extractors.ObjectFormatter;
import com.intellij.database.run.actions.DumpSourceNameProvider;
import com.intellij.util.io.Out;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.util.NotNullFunction;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.intellij.util.containers.JBIterable;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.concurrency.AsyncPromise;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public abstract class DumpHandler<T> {
  private static final Logger LOG = Logger.getInstance(DumpHandler.class);

  protected final Project myProject;
  protected final JBIterable<? extends T> mySources;
  protected final DumpSourceNameProvider<T> myNameProvider;
  protected final @NlsContexts.ProgressTitle String myTitle;
  private final DataExtractorFactory myFactory;
  protected final ExtractionConfig myConfig;
  protected final ExtractionHelper myManager;

  private final Set<String> myErrors = new LinkedHashSet<>();

  private long myLength;
  protected int myRowsCount;
  private int myProcessedCount;

  protected DumpHandler(@NotNull Project project,
                        @NotNull JBIterable<? extends T> sources,
                        @NotNull DumpSourceNameProvider<T> nameProvider,
                        @NotNull ExtractionHelper manager,
                        @NotNull String displayName,
                        @NotNull DataExtractorFactory factory,
                        @NotNull ExtractionConfig config) {
    myProject = project;
    myManager = manager;
    mySources = sources;
    myNameProvider = nameProvider;
    myTitle = myManager.getTitle(displayName);
    myFactory = factory;
    myConfig = config;
  }

  protected abstract @NotNull ExtractorConfig createExtractorConfig(@NotNull T source, @Nullable Project project);

  protected int getSubQueryIndex(@NotNull T source) {
    return 0;
  }

  protected abstract int getResultSetIndex(@NotNull T source);

  protected abstract @Nullable ModelIndexSet<GridColumn> getSelectedColumns(@NotNull T source);

  protected abstract @Nullable AsyncPromise<Void> run(@NotNull T source,
                                                      @NotNull DataExtractor extractor,
                                                      @NotNull Out out,
                                                      @NotNull DumpHandlerParameters dumpParameters);

  protected abstract @NlsSafe @Nullable String getDatabaseSystemName();

  protected abstract @Nullable String getProducerName();

  protected abstract @Nullable String getSourceName(int count);

  protected @Nullable ObjectFormatter getFormatter(@NotNull T source) {
    return null;
  }

  protected @NotNull NotNullFunction<DataExtractor, GridDataRequest> newSimpleRunner(final @NotNull GridDataProducer producer,
                                                                                     final GridDataRequest.GridDataRequestOwner owner,
                                                                                     @NotNull Out out,
                                                                                     @NotNull DumpHandlerParameters dumpParameters) {
    return extractor -> {
      GridDataRequest request = createDumpRequest(owner, extractor, out, null, dumpParameters);
      producer.processRequest(request);
      return request;
    };
  }

  protected final boolean isSingleSource() {
    return mySources.skip(1).isEmpty();
  }

  private void processError(@Nullable Throwable th) {
    if (th == null) return;
    if (th instanceof ProcessCanceledException pce) throw pce;
    if (myErrors.add(GridUtilCore.getLongMessage(th).trim())) LOG.warn(th);
  }

  private @NlsSafe @NotNull String getErrorSummary() {
    StringBuilder sb = new StringBuilder();
    for (String error : myErrors) {
      sb.append(error).append(error.endsWith(".") ? "\n" : ".\n");
    }
    return sb.toString();
  }

  public void performDump() {
    Task.Backgroundable task = buildTask(myFactory);
    if (task == null) return;
    ProgressManager.getInstance().run(task);
  }

  public Task.Backgroundable buildTask(@NotNull DataExtractorFactory factory) {
    ThreadingAssertions.assertEventDispatchThread();
    List<DumpSource<T>> dumpSources = prepareSources(factory);
    if (dumpSources.isEmpty()) return null;
    return buildTask(dumpSources);
  }

  private Task.@NotNull Backgroundable buildTask(List<DumpSource<T>> dumpSources) {
    return new Task.Backgroundable(myProject, myTitle) {
      @Override
      public void run(@NotNull ProgressIndicator indicator) {
        indicator.setText(DataGridBundle.message("progress.text.initializing.output"));
        indicator.setIndeterminate(true);
        processWithIndicator(dumpSources, indicator);
      }
    };
  }

  private void processWithIndicator(List<DumpSource<T>> dumpSources, @NotNull ProgressIndicator indicator) {
    Out previousOutput = null;
    try {
      for (DumpSource<T> dumpSource : dumpSources) {
        indicator.checkCanceled();
        if (dumpSource.extractor == null) continue;
        previousOutput = processSource(dumpSource, indicator, previousOutput);
      }
    }
    catch (ProcessCanceledException ignore) {
    }
    finally {
      dumpFinished(previousOutput);
    }
  }

  private @NotNull List<DumpSource<T>> prepareSources(@NotNull DataExtractorFactory factory) {
    return mySources
      .map(s -> prepareSource(factory, s))
      .filter(p -> p != null)
      .toList();
  }

  private @Nullable DumpSource<T> prepareSource(@NotNull DataExtractorFactory factory, T sourceData) {
    int subQueryIndex = getSubQueryIndex(sourceData);
    int resultSetIndex = getResultSetIndex(sourceData);
    ModelIndexSet<GridColumn> selectedColumns = getSelectedColumns(sourceData);
    String queryText = myNameProvider.getQueryText(sourceData);
    if (queryText == null) { // I see no reason to just ignore extractions with a null query if we allow empty string queries
      queryText = "";
    }
    String name = myNameProvider.getName(sourceData);
    DataExtractor extractor = factory.createExtractor(createExtractorConfig(sourceData, myProject));
    return extractor != null ?
           new DumpSource<>(sourceData, extractor, new DumpHandlerParameters(selectedColumns, queryText, subQueryIndex, resultSetIndex, name)) :
           null;
  }

  private static class DumpSource<T> {
    final T sourceData;
    final DataExtractor extractor;
    final DumpHandlerParameters dumpParameters;

    private DumpSource(
      @NotNull T sourceData,
      @NotNull DataExtractor extractor,
      @NotNull DumpHandlerParameters dumpParameters)
    {
      this.sourceData = sourceData;
      this.extractor = extractor;
      this.dumpParameters = dumpParameters;
    }
  }

  private void dumpFinished(@Nullable Out lastOutput) {
    try {
      String systemName = getDatabaseSystemName();
      DumpInfo info = new DumpInfo(
        systemName != null ? systemName : DataGridBundle.message("notification.title.data.dump"),
        getErrorSummary(),
        getSourceName(myProcessedCount),
        getProducerName(),
        myRowsCount,
        myProcessedCount
      );
      if (lastOutput != null && myManager.isSingleFileMode()) lastOutput.close();
      myManager.after(myProject, info);
    }
    catch (Exception e) {
      String message = e.getMessage();
      if (message == null) {
        LOG.warn(e);
        return;
      }
      NotificationGroupManager.getInstance().getNotificationGroup(DataGridNotifications.EXTRACTORS_GROUP_ID)
        .createNotification(DataGridBundle.message("notification.title.data.dump"), message, NotificationType.ERROR)
        .setDisplayId("DumpHandler.error")
        .notify(myProject);
    }
  }

  private @Nullable Out processSource
    (@NotNull DumpSource<T> dumpSource,
     @NotNull ProgressIndicator indicator,
     @Nullable Out previousOutput
    ) {
    AsyncFutureResult<Object> result = AsyncFutureFactory.getInstance().createAsyncFutureResult();
    Out output;
    try {
      output = refreshOut(dumpSource.dumpParameters.name, dumpSource.extractor, previousOutput);
    }
    catch (Exception e) {
      processError(e);
      return null;
    }
    indicator.setText(DataGridBundle.message("progress.text.running.query"));
    AsyncPromise<Void> promise = run(dumpSource.sourceData, dumpSource.extractor, output, dumpSource.dumpParameters);
    if (promise == null) return output;
    promise.onProcessed(o -> result.set(true));
    try {
      result.get();
    }
    catch (Exception e) {
      processError(e);
    }
    finally {
      myProcessedCount++;
      sourceDumped(dumpSource.extractor, output);
    }
    return output;
  }

  private @NotNull Out refreshOut(
    @Nullable String name,
    @NotNull DataExtractor extractor,
    @Nullable Out previousOutput
  ) throws Exception {
    if (myManager.isSingleFileMode() && previousOutput != null) {
      if (previousOutput instanceof ByteArrayOutputStream arrayOutput && extractor.supportsText()) {
        if (arrayOutput.size() > myLength) arrayOutput.write("\n".getBytes(StandardCharsets.UTF_8));
        myLength = arrayOutput.size();
      }
      return previousOutput;
    }
    return myManager.createOut(name, extractor);
  }

  private void sourceDumped(@NotNull DataExtractor extractor, @NotNull Out out) {
    if (myManager.isSingleFileMode()) return;

    try {
      myManager.sourceDumped(extractor, out);
      out.close();
    }
    catch (Exception ex) {
      processError(ex);
    }
  }

  protected abstract @NotNull GridDataRequest createDumpRequest(@NotNull GridDataRequest.GridDataRequestOwner owner,
                                                                DataExtractor extractor,
                                                                @NotNull Out out,
                                                                @Nullable String name,
                                                                @NotNull DumpHandlerParameters dumpParameters);

  public static class DumpHandlerParameters {
    public final ModelIndexSet<GridColumn> selectedColumns;
    public final String queryText;
    public final int subQueryIndex;
    public final int resultSetIndex;
    private final String name;

    private DumpHandlerParameters(@Nullable ModelIndexSet<GridColumn> selectedColumns,
                                  @NotNull String queryText,
                                  int subQueryIndex,
                                  int resultSetIndex,
                                  @Nullable String name) {
      this.selectedColumns = selectedColumns;
      this.queryText = queryText;
      this.subQueryIndex = subQueryIndex;
      this.resultSetIndex = resultSetIndex;
      this.name = name;
    }
  }
}
