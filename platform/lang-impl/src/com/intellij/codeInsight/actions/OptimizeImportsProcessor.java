// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.actions;

import com.intellij.codeInsight.CodeInsightBundle;
import com.intellij.codeInsight.daemon.ReferenceImporter;
import com.intellij.formatting.service.FormattingService;
import com.intellij.formatting.service.FormattingServiceUtil;
import com.intellij.lang.ImportOptimizer;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.impl.ImaginaryEditor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.EmptyRunnable;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.NlsContexts.HintText;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiCompiledElement;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiLanguageInjectionHost;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiRecursiveElementWalkingVisitor;
import com.intellij.psi.PsiReference;
import com.intellij.psi.impl.source.codeStyle.CoreCodeStyleUtil;
import com.intellij.util.SmartList;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;

import static com.intellij.codeInsight.actions.OptimizeImportsProcessor.NotificationInfo.NOTHING_CHANGED_NOTIFICATION;
import static com.intellij.codeInsight.actions.OptimizeImportsProcessor.NotificationInfo.SOMETHING_CHANGED_WITHOUT_MESSAGE_NOTIFICATION;

public class OptimizeImportsProcessor extends AbstractLayoutCodeProcessor {
  private final List<NotificationInfo> myOptimizerNotifications = new SmartList<>();
  private final boolean myAddUnambiguousImports;

  public OptimizeImportsProcessor(@NotNull Project project) {
    this(project, ProjectTarget.INSTANCE, getCommandName(), null, false, true);
  }

  public OptimizeImportsProcessor(@NotNull Project project, @NotNull Module module) {
    this(project, new ModuleTarget(module), getCommandName(), null, false, true);
  }

  public OptimizeImportsProcessor(@NotNull Project project,
                                  @NotNull PsiDirectory directory,
                                  boolean includeSubdirs,
                                  boolean processOnlyVcsChangedFiles) {
    this(project, new DirectoryTarget(directory, includeSubdirs), getCommandName(), null, processOnlyVcsChangedFiles, true);
  }

  public OptimizeImportsProcessor(@NotNull Project project, @NotNull PsiFile file) {
    this(project, new SinglePsiFileTarget(file), getCommandName(), null, false, true);
  }

  public OptimizeImportsProcessor(@NotNull Project project, PsiFile @NotNull [] files, @Nullable Runnable postRunnable) {
    this(project, files, getCommandName(), postRunnable);
  }

  public OptimizeImportsProcessor(@NotNull Project project,
                                  PsiFile @NotNull [] files,
                                  @NotNull @NlsContexts.Command String commandName,
                                  @Nullable Runnable postRunnable) {
    this(project, files, commandName, postRunnable, true);
  }

  /**
   * @param addUnambiguousImports whether to also add the unambiguous missing imports when the user enables it in the settings.
   *                              Pass {@code false} to only remove unused imports and order the rest, whatever the settings are.
   */
  @ApiStatus.Internal
  public OptimizeImportsProcessor(@NotNull Project project,
                                  PsiFile @NotNull [] files,
                                  @NotNull @NlsContexts.Command String commandName,
                                  @Nullable Runnable postRunnable,
                                  boolean addUnambiguousImports) {
    this(project, new PsiFilesTarget(Arrays.asList(files)), commandName, postRunnable, false, addUnambiguousImports);
  }

  private OptimizeImportsProcessor(@NotNull Project project,
                                   @NotNull LayoutCodeTarget target,
                                   @NotNull @NlsContexts.Command String commandName,
                                   @Nullable Runnable postRunnable,
                                   boolean processChangedTextOnly,
                                   boolean addUnambiguousImports) {
    super(project, target, getProgressText(), commandName, processChangedTextOnly);
    setPostRunnable(postRunnable);
    myAddUnambiguousImports = addUnambiguousImports;
  }

  public OptimizeImportsProcessor(@NotNull AbstractLayoutCodeProcessor previousProcessor) {
    super(previousProcessor, getCommandName(), getProgressText());
    myAddUnambiguousImports = true;
  }

  @Override
  protected boolean needsReadActionToPrepareTask() {
    return false;
  }

  /**
   * Ensures {@link ImportOptimizer#getActionMode} is honoured for the file:
   * <ul>
   *   <li>if every applicable {@link ImportOptimizer} returns the default
   *   {@link ImportOptimizer.ActionMode#WRITE_COMMAND_ACTION},
   *   the result of {@link OptimizeImportsProcessor#prepareWriteTask} is run under write action as usual.</li>
   *   <li>if any optimizer requests {@link ImportOptimizer.ActionMode#EDT}, the platform
   *   opens only the undo command (no write action). The result of {@link OptimizeImportsProcessor#prepareWriteTask}
   *   (i.e. the {@code Runnable} produced by {@link ImportOptimizer#processFile})
   *   is then expected to enter a write action itself, e.g. via
   *   {@link com.intellij.openapi.application.ex.ApplicationEx#runWriteActionWithCancellableProgressInDispatchThread},
   *   so a long unambiguous auto-import resolve can be cancelled instead of freezing EDT (IDEA-388816).</li>
   * </ul>
   */
  @ApiStatus.Experimental
  @Override
  protected final boolean isRunTaskInWriteAction(@NotNull VirtualFile virtualFile) {
    return anyOptimizerRequiresDefaultWriteAction(virtualFile, myProject);
  }

  /**
   * Decides whether the platform must open a {@link com.intellij.openapi.command.WriteCommandAction} around
   * the {@code Runnable} produced by {@link ImportOptimizer#processFile} (the default {@code AbstractLayoutCodeProcessor}
   * behaviour), or whether it must only open an undo command and let the {@code Runnable} enter its own write action
   * on EDT (the {@link ImportOptimizer.ActionMode#EDT} path).
   * @return {@code true} if at least one applicable optimizer/importer requests
   * {@link ImportOptimizer.ActionMode#WRITE_COMMAND_ACTION}, or the file is not resolvable.
   */
  private static boolean anyOptimizerRequiresDefaultWriteAction(@NotNull VirtualFile virtualFile,
                                                                @NotNull Project project) {
    return ReadAction.nonBlocking(() -> {
      PsiFile file = PsiManager.getInstance(project).findFile(virtualFile);
      if (file == null) return true;
      for (ImportOptimizer optimizer : findUsableOptimizers(file)) {
        for (PsiFile psi : file.getViewProvider().getAllFiles()) {
          if (optimizer.supports(psi) && optimizer.getActionMode() == ImportOptimizer.ActionMode.WRITE_COMMAND_ACTION) {
            return true;
          }
        }
      }
      for (ReferenceImporter importer : ReferenceImporter.EP_NAME.getExtensionList()) {
        if (importer.isAddUnambiguousImportsOnTheFlyEnabled(file) &&
            importer.getActionMode() == ImportOptimizer.ActionMode.WRITE_COMMAND_ACTION) {
          return true;
        }
      }
      return false;
    }).executeSynchronously();
  }

  @Override
  protected @NotNull Callable<Boolean> prepareWriteTask(@NotNull PsiFile psiFile, boolean processChangedTextOnly) {
    awaitFileCodeStyleSettingsBlocking(psiFile);

    final List<Runnable> runnablesSuspendOptimizers = OptimizeImportsSuspendHelper.collectSuspendOptimizers(psiFile);

    return ReadAction.nonBlocking(() -> {
      if (!psiFile.isValid()) {
        return emptyCallable();
      }

      List<Runnable> runnables = new SmartList<>();
      runnables.addAll(collectOptimizers(psiFile));
      runnables.addAll(runnablesSuspendOptimizers);
      if (runnables.isEmpty()) {
        return emptyCallable();
      }

      List<BooleanSupplier> hints = !myAddUnambiguousImports ||
                                    ApplicationManager.getApplication().isDispatchThread() ||
                                    DumbService.isDumb(psiFile.getProject())
                                    ? Collections.emptyList()
                                    : collectAutoImports(psiFile);

      Callable<Boolean> writeTask = () -> {
        ThreadingAssertions.assertEventDispatchThread();
        CoreCodeStyleUtil.setSequentialProcessingAllowed(false);
        try {
          for (Runnable runnable : runnables) {
            runnable.run();
            myOptimizerNotifications.add(getNotificationInfo(runnable));
          }
          putNotificationInfoIntoCollector();
          fixAllImportsSilently(psiFile, hints);
        }
        finally {
          CoreCodeStyleUtil.setSequentialProcessingAllowed(true);
        }
        return true;
      };
      return writeTask;
    }).executeSynchronously();
  }

  /**
   * walk PSI and for each unresolved reference ask {@link ReferenceImporter} how to import it
   */
  private static @NotNull List<BooleanSupplier> collectAutoImports(@NotNull PsiFile file) {
    if (file instanceof PsiCompiledElement) return List.of();
    Document document = PsiDocumentManager.getInstance(file.getProject()).getDocument(file);
    if (document == null) return List.of();
    Editor editor = new ImaginaryEditor(file.getProject(), document);
    List<ReferenceImporter> referenceImporters = ContainerUtil.filter(
      ReferenceImporter.EP_NAME.getExtensionList(),
      importer -> importer.isAddUnambiguousImportsOnTheFlyEnabled(file));
    if (referenceImporters.isEmpty()) {
      return Collections.emptyList();
    }
    List<BooleanSupplier> result = new ArrayList<>();
    file.accept(new PsiRecursiveElementWalkingVisitor() {
      @Override
      public void visitElement(@NotNull PsiElement element) {
        if (!(element instanceof PsiLanguageInjectionHost)) { // ignore contributed references from languages and plugins
          for (PsiReference reference : element.getReferences()) {
            if (reference.resolve() == null) {
              for (ReferenceImporter importer : referenceImporters) {
                BooleanSupplier action = importer.computeAutoImportAtOffset(editor, file, element.getTextRange().getStartOffset(), true);
                if (action != null) {
                  result.add(action);
                }
              }
            }
          }
        }

        super.visitElement(element);
      }
    });

    return result;
  }

  private static void fixAllImportsSilently(@NotNull PsiFile file, @NotNull List<? extends BooleanSupplier> actions) {
    ThreadingAssertions.assertEventDispatchThread();
    if (actions.isEmpty()) return;
    Document document = PsiDocumentManager.getInstance(file.getProject()).getDocument(file);
    if (document == null) return;
    for (BooleanSupplier action : actions) {
      action.getAsBoolean();
    }
  }

  /**
   * The import optimizers of the file that the dumb mode allows, as {@link DumbService#isUsableInCurrentContext} decides.
   * In the dumb mode, only the dumb-aware optimizers stay.
   */
  static @NotNull List<ImportOptimizer> findUsableOptimizers(@NotNull PsiFile file) {
    FormattingService service = FormattingServiceUtil.findImportsOptimizingService(file);
    DumbService dumbService = DumbService.getInstance(file.getProject());
    return ContainerUtil.filter(service.getImportOptimizers(file), dumbService::isUsableInCurrentContext);
  }

  static @NotNull List<Runnable> collectOptimizers(@NotNull PsiFile file) {
    List<Runnable> runnables = new SmartList<>();
    List<PsiFile> files = file.getViewProvider().getAllFiles();
    for (ImportOptimizer optimizer : findUsableOptimizers(file)) {
      for (PsiFile psiFile : files) {
        if (optimizer.supports(psiFile)) {
          runnables.add(optimizer.processFile(psiFile));
        }
      }
    }
    return runnables;
  }

  /**
   * Returns {@code true} when {@link #collectOptimizers} finds an optimizer for the file.
   * It does not call {@link ImportOptimizer#processFile}.
   */
  static boolean hasOptimizers(@NotNull PsiFile file) {
    var files = file.getViewProvider().getAllFiles();
    for (ImportOptimizer optimizer : findUsableOptimizers(file)) {
      for (PsiFile psiFile : files) {
        if (optimizer.supports(psiFile)) {
          return true;
        }
      }
    }
    return false;
  }

  private static @NotNull NotificationInfo getNotificationInfo(@NotNull Runnable runnable) {
    if (runnable instanceof ImportOptimizer.CollectingInfoRunnable infoRunnable) {
      String optimizerMessage = infoRunnable.getUserNotificationInfo();
      return optimizerMessage == null ? NOTHING_CHANGED_NOTIFICATION : new NotificationInfo(optimizerMessage);
    }
    if (runnable == EmptyRunnable.getInstance()) {
      return NOTHING_CHANGED_NOTIFICATION;
    }
    return SOMETHING_CHANGED_WITHOUT_MESSAGE_NOTIFICATION;
  }

  private void putNotificationInfoIntoCollector() {
    LayoutCodeInfoCollector collector = getInfoCollector();
    if (collector == null) {
      return;
    }

    boolean atLeastOneOptimizerChangedSomething = false;
    for (NotificationInfo info : myOptimizerNotifications) {
      atLeastOneOptimizerChangedSomething |= info.isSomethingChanged();
      if (info.getMessage() != null) {
        collector.setOptimizeImportsNotification(info.getMessage());
        return;
      }
    }

    String hint = atLeastOneOptimizerChangedSomething ? CodeInsightBundle.message("hint.text.imports.optimized") : null;
    collector.setOptimizeImportsNotification(hint);
  }

  static final class NotificationInfo {
    static final NotificationInfo NOTHING_CHANGED_NOTIFICATION = new NotificationInfo(false, null);
    static final NotificationInfo SOMETHING_CHANGED_WITHOUT_MESSAGE_NOTIFICATION = new NotificationInfo(true, null);

    private final boolean mySomethingChanged;
    private final @HintText String myMessage;

    NotificationInfo(@NotNull @HintText String message) {
      this(true, message);
    }

    public boolean isSomethingChanged() {
      return mySomethingChanged;
    }

    public @HintText String getMessage() {
      return myMessage;
    }

    private NotificationInfo(boolean isSomethingChanged, @Nullable @HintText String message) {
      mySomethingChanged = isSomethingChanged;
      myMessage = message;
    }
  }

  private static @NotNull @NlsContexts.ProgressText String getProgressText() {
    return CodeInsightBundle.message("progress.text.optimizing.imports");
  }

  public static @NotNull @NlsContexts.Command String getCommandName() {
    return CodeInsightBundle.message("process.optimize.imports");
  }
}
