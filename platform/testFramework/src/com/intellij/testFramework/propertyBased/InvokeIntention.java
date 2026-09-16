// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.propertyBased;

import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInsight.intention.IntentionActionDelegate;
import com.intellij.codeInsight.intention.impl.ShowIntentionActionsHandler;
import com.intellij.codeInsight.intention.impl.preview.IntentionPreviewPopupUpdateProcessor;
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo;
import com.intellij.codeInspection.SuppressIntentionAction;
import com.intellij.injected.editor.EditorWindow;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.modcommand.ModCompositeCommand;
import com.intellij.modcommand.ModUpdateReferences;
import com.intellij.modcommand.Presentation;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.impl.PushedFilePropertiesUpdater;
import com.intellij.openapi.util.Conditions;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiComment;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtilBase;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl;
import com.intellij.ui.UiInterceptors;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.jetbrains.jetCheck.Generator;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.intellij.diagnostic.ControlFlowExceptionsKt.rethrowControlFlowException;

public class InvokeIntention extends ActionOnFile {
  private static final Logger LOG = Logger.getInstance(InvokeIntention.class);
  private final IntentionPolicy myPolicy;

  public InvokeIntention(@NotNull PsiFile file, @NotNull IntentionPolicy policy) {
    super(file);
    myPolicy = policy;
  }

  @Override
  public void performCommand(@NotNull Environment env) {
    int offset = EdtTestUtil.runInEdtAndGet(() -> {
      PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
      int position = generateDocOffset(env, null);
      env.logMessage("Go to " + MadTestingUtil.getPositionDescription(position, getDocument()));
      return position;
    });

    doInvokeIntention(offset, env);
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
  }

  private static @Nullable IntentionAction chooseIntention(@NotNull Environment env, List<? extends IntentionAction> actions) {
    if (actions.isEmpty()) {
      env.logMessage("No intentions found");
      return null;
    }

    IntentionAction result = env.generateValue(Generator.sampledFrom(actions).noShrink(), null);
    env.logMessage("Invoke intention " + MadTestingUtil.getIntentionDescription(result));
    return result;
  }

  protected void doInvokeIntention(int offset, Environment env) {
    Project project = getProject();
    Editor editor = EdtTestUtil.runInEdtAndGet(() ->
      FileEditorManager.getInstance(project).openTextEditor(new OpenFileDescriptor(project, getVirtualFile(), offset), true));
    assert editor != null;

    boolean containsErrorElements = EdtTestUtil.runInEdtAndGet(() -> MadTestingUtil.containsErrorElements(getFile().getViewProvider()));
    boolean hasErrors = !highlightErrors(project, editor).isEmpty() || containsErrorElements;

    PsiFile file = EdtTestUtil.runInEdtAndGet(() -> PsiUtilBase.getPsiFileInEditor(editor, project));
    assert file != null;
    List<IntentionAction> intentions = EdtTestUtil.runInEdtAndGet(() -> getAvailableIntentions(editor, file));
    List<IntentionAction> available = containsErrorElements ? intentions : wrapAndCheck(env, editor, file, hasErrors, intentions);
    IntentionAction intention = EdtTestUtil.runInEdtAndGet(() -> chooseIntention(env, available));
    if (intention == null) return;

    Disposable disposable = Disposer.newDisposable();
    Ref<String> textBefore = Ref.create();
    try {
      IntentionResult result = EdtTestUtil.runInEdtAndGet(() ->
        invokeAndCheck(offset, env, editor, file, intention, containsErrorElements, hasErrors, disposable, textBefore));
      if (result == null) return;
      if (result.checkHighlighting()) {
        checkNoNewErrors(project, editor, result.description(), myPolicy);
      }
      if (result.comments() != null) {
        EdtTestUtil.runInEdtAndWait(() -> {
          List<String> fileComments = extractCommentsReformattedToSingleWhitespace(file);
          for (String comment : result.comments()) {
            if (!fileComments.contains(comment)) {
              throw new AssertionError("Lost comment '" + comment + "' during " + result.description());
            }
          }
        });
      }
    }
    catch (Throwable error) {
      rethrowControlFlowException(error);
      LOG.debug("Error occurred, text before intention invocation:\n" + textBefore.get());
      env.logMessage("Error happened, the file's text before invoking printed to the debug log, search for 'text before intention invocation' there");
      throw error;
    }
    finally {
      EdtTestUtil.runInEdtAndWait(() -> Disposer.dispose(disposable));
    }
  }

  private record IntentionResult(String description, boolean checkHighlighting, @Nullable Collection<String> comments) { }

  private @Nullable IntentionResult invokeAndCheck(int offset, Environment env, Editor editor, PsiFile file, IntentionAction intention,
                                                   boolean containsErrorElements, boolean hasErrors, Disposable disposable,
                                                   Ref<String> textBefore) {
    Project project = getProject();
    if (myPolicy.shouldCheckPreview(intention) && intention.getElementToMakeWritable(file) == file) {
      checkPreview(intention, editor);
    }

    String intentionString = intention.toString();

    boolean checkComments = myPolicy.checkComments(intention) && PsiTreeUtil
                                                                   .getParentOfType(file.findElementAt(offset), PsiComment.class, false) == null;
    Collection<String> comments = checkComments
                                  ? extractCommentsReformattedToSingleWhitespace(file)
                                  : null;

    boolean mayBreakCode = myPolicy.mayBreakCode(intention, editor, file);
    Document changedDocument = getDocumentToBeChanged(intention);
    textBefore.set(changedDocument == null ? null : changedDocument.getText());
    Long stampBefore = changedDocument == null ? null : changedDocument.getModificationStamp();

    var r = new Runnable() {
      boolean actionSuppressed = false;
      
      @Override
      public void run() {
        ModCommandAction action = intention.asModCommandAction();
        if (action == null) {
          CodeInsightTestFixtureImpl.invokeIntention(intention, file, editor);
          return;
        }
        ActionContext context = ActionContext.from(editor, file);
        Presentation presentation = ActionUtil.underModalProgress(project, "", () -> action.getPresentation(context));
        if (presentation == null) {
          throw new IllegalStateException("Unexpectedly no presentation for " + action.getFamilyName());
        }
        ModCommand command = filterCommand(ActionUtil.underModalProgress(project, "", () -> action.perform(context)));
        String validationMessage = validateCommand(command);
        if (validationMessage != null) {
          LOG.warn("Skip command: " + presentation.name() + " (" + validationMessage + ")");
          actionSuppressed = true;
        } else {
          CommandProcessor.getInstance().executeCommand(
            project, () -> ModCommandExecutor.getInstance().executeInteractively(context, command, editor), null, null);
          UIUtil.dispatchAllInvocationEvents();
        }
      }

      private static @NotNull ModCommand filterCommand(@NotNull ModCommand command) {
        if (command instanceof ModCompositeCommand compositeCommand &&
            ContainerUtil.exists(compositeCommand.unpack(), c -> c instanceof ModUpdateReferences)) {
          return compositeCommand.unpack().stream().filter(c -> !(c instanceof ModUpdateReferences)).reduce(ModCommand::andThen)
            .orElse(ModCommand.nop());
        }
        return command;
      }

      private @Nullable String validateCommand(ModCommand command) {
        List<ModCommand> commands = command.unpack();
        if (commands.isEmpty()) return "Does nothing";
        for (ModCommand modCommand : commands) {
          String error = myPolicy.validateCommand(modCommand);
          if (error != null) {
            return error;
          }
        }
        return null;
      }
    };

    UiInterceptors.register(new RandomActivityInterceptor(env, disposable));
    if (containsErrorElements) {
      Registry.get("ide.check.structural.psi.text.consistency.in.tests").setValue(false, disposable);
      Disposer.register(disposable, () -> restoreAfterPotentialPsiTextInconsistency());
    }

    Pair<PsiFile, Editor> pair = ShowIntentionActionsHandler.chooseFileForAction(file, editor, intention);
    if (pair != null && pair.second instanceof EditorWindow) {
      // intentions too often break wildly when invoked inside injection :(
      // todo remove return when IDEA-187613, IDEA-187427, IDEA-194969 are fixed
      return null;
    }

    if (changedDocument != null) {
      MadTestingUtil.restrictChangesToDocument(changedDocument, r);
    }
    else {
      r.run();
    }

    if (changedDocument != null &&
        PsiDocumentManager.getInstance(project).isDocumentBlockedByPsi(changedDocument)) {
      throw new AssertionError("Document is left blocked by PSI");
    }
    if (!hasErrors && !r.actionSuppressed && stampBefore != null &&
        stampBefore.equals(changedDocument.getModificationStamp())) {
      String message = "No change was performed in the document";
      if (intention.startInWriteAction()) {
        message += ".\nIf it's by design that " + intentionString + " doesn't change source files, " +
                   "it should return false from 'startInWriteAction'";
      }
      throw new AssertionError(message);
    }

    PsiTestUtil.checkPsiStructureWithCommit(getFile(), psiFile -> PsiTestUtil.checkStubsMatchText(psiFile));

    return new IntentionResult(intentionString, !mayBreakCode && !hasErrors, comments);
  }

  private void checkPreview(IntentionAction intention, Editor editor) {
    IntentionAction unwrapped = IntentionActionDelegate.unwrap(intention);
    // Suppress actions are under submenu, no preview is generated for them anyway
    if (unwrapped instanceof SuppressIntentionAction) return;
    IntentionPreviewInfo previewInfo;
    try {
      // Should not require EDT or write-action
      previewInfo = ApplicationManager.getApplication().executeOnPooledThread(
        () -> ReadAction.compute(
          () -> IntentionPreviewPopupUpdateProcessor.getPreviewInfo(getProject(), intention, getFile(), editor))
      ).get();
    }
    catch (Exception e) {
      throw new RuntimeException(
        "Intention action " + MadTestingUtil.getIntentionDescription(intention) + " fails during preview", e);
    }
    if (previewInfo == null || previewInfo == IntentionPreviewInfo.EMPTY ||
        previewInfo == IntentionPreviewInfo.FALLBACK_DIFF) {
      throw new RuntimeException(
        "Intention action " + MadTestingUtil.getIntentionDescription(intention) + " is not preview-friendly");
    }
    // TODO: check that preview text is the same as actual text
    //       may require explicit formatting
  }

  private @NotNull List<IntentionAction> wrapAndCheck(Environment env, Editor editor, PsiFile file, boolean hasErrors,
                                                     List<IntentionAction> intentions) {
    Wrapping wrapping = EdtTestUtil.runInEdtAndGet(() -> wrapElement(env, editor, file, intentions));
    if (wrapping == null) return intentions;

    List<String> messages = new ArrayList<>();
    if (EdtTestUtil.runInEdtAndGet(() -> MadTestingUtil.containsErrorElements(getFile().getViewProvider()))) {
      messages.add("File contains parse errors after wrapping");
    }
    else {
      boolean newHasErrors = !highlightErrors(getProject(), editor).isEmpty();
      if (newHasErrors != hasErrors) {
        messages.add(newHasErrors ? "File contains errors after wrapping" : "File errors were fixed after wrapping");
      }
    }
    return EdtTestUtil.runInEdtAndGet(() -> checkWrappedIntentions(editor, wrapping, messages));
  }

  private record Wrapping(PsiFile file, int offset, TextRange range, String prefix, String suffix,
                          Map<String, IntentionAction> originalActions) { }

  private @Nullable Wrapping wrapElement(Environment env, Editor editor, PsiFile file, List<IntentionAction> intentions) {
    int offset = editor.getCaretModel().getOffset();
    PsiElement currentElement = file.findElementAt(offset);
    if (currentElement == null) return null;
    /*
     * When start offset of the element exactly equals to offset in the editor, we have a dubious situation
     * which we'd like to avoid: sometimes intention looks what's on the left of caret, but we add a parenthesis there and things changed.
     * E.g. "a" + <caret>"b" allows to join plus, but "a" + (<caret>"b") does not, and this looks legit as the intention reacts on plus,
     * not on literal.
     */
    List<PsiElement> elementsToWrap = ContainerUtil.filter(myPolicy.getElementsToWrap(currentElement),
                                                           e -> e.getTextRange().getStartOffset() != offset);
    if (elementsToWrap.isEmpty()) return null;

    Project project = getProject();
    Map<String, IntentionAction> names = intentions.stream()
      .collect(Collectors.toMap(action -> action.getText(), Function.identity(), (a, b) -> a));
    PsiElement elementToWrap = env.generateValue(Generator.sampledFrom(elementsToWrap).noShrink(), null);
    String text = elementToWrap.getText();
    String prefix = myPolicy.getWrapPrefix();
    String suffix = myPolicy.getWrapSuffix();
    env.logMessage("Wrap '" + StringUtil.shortenTextWithEllipsis(text.replaceAll("\\s+", " "), 50, 10) +
                   "' with '" + prefix + "..." + suffix + "' and rerun daemon");
    TextRange range = elementToWrap.getTextRange();
    PsiFile containingFile = currentElement.getContainingFile();
    WriteCommandAction.runWriteCommandAction(project, () -> {
      getDocument().insertString(range.getEndOffset(), suffix);
      getDocument().insertString(range.getStartOffset(), prefix);
      editor.getCaretModel().moveToOffset(offset + prefix.length());
    });
    return new Wrapping(containingFile, offset, range, prefix, suffix, names);
  }

  private @NotNull List<IntentionAction> checkWrappedIntentions(Editor editor, Wrapping wrapping, List<String> messages) {
    String prefix = wrapping.prefix();
    String suffix = wrapping.suffix();
    TextRange range = wrapping.range();
    Map<String, IntentionAction> names = wrapping.originalActions();
    List<IntentionAction> intentions = getAvailableIntentions(editor, wrapping.file());
    Map<String, IntentionAction> namesWithParentheses = intentions.stream().collect(Collectors.toMap(IntentionAction::getText, Function.identity(), (a, b) -> a));
    Map<String, IntentionAction> added = new HashMap<>(namesWithParentheses);
    added.keySet().removeAll(names.keySet());
    Map<String, IntentionAction> removed = new HashMap<>(names);
    removed.keySet().removeAll(namesWithParentheses.keySet());
    Function<String, String> cleaner = name -> name.replace(prefix, "").replace(suffix, "");
    // Exclude pairs like "Extract if (!foo)" and "Extract if (!(foo))"
    for (Iterator<String> iterator = added.keySet().iterator(); iterator.hasNext(); ) {
      String newName = iterator.next();
      String stripped = cleaner.apply(newName);
      if (removed.keySet().removeIf(n -> cleaner.apply(n).equals(stripped))) {
        iterator.remove();
      }
    }
    if (!added.isEmpty()) {
      messages.add("Intentions added after parenthesizing:\n" + describeIntentions(added));
    }
    if (!removed.isEmpty()) {
      messages.add("Intentions removed after parenthesizing:\n" + describeIntentions(removed));
    }
    if (!messages.isEmpty()) {
      WriteCommandAction.runWriteCommandAction(getProject(), () -> {
        getDocument().deleteString(range.getStartOffset(), range.getStartOffset() + prefix.length());
        getDocument().deleteString(range.getEndOffset(), range.getEndOffset() + suffix.length());
        editor.getCaretModel().moveToOffset(wrapping.offset());
      });
      intentions = getAvailableIntentions(editor, wrapping.file());
      Map<String, IntentionAction> namesBackAgain = intentions.stream().collect(Collectors.toMap(IntentionAction::getText, Function.identity(), (a, b) -> a));
      if (!namesBackAgain.keySet().equals(names.keySet())) {
        if (namesBackAgain.keySet().equals(namesWithParentheses.keySet())) {
          messages.add(0, "Unstable result: intentions changed after parenthesizing, but remain the same when parentheses removed");
        }
        else {
          messages
            .add(0, "Unstable result: intentions changed after parenthesizing, but restored in a different way when parentheses removed");
        }
      }
      LOG.debug("Error occurred, file text before adding parentheses:\n" + wrapping.file().getText());
      throw new AssertionError(String.join("\n", messages));
    }
    return intentions;
  }

  private static String describeIntentions(Map<String, IntentionAction> intentionMap) {
    return intentionMap.entrySet().stream()
      .map(entry -> MadTestingUtil.getIntentionDescription(entry.getKey(), entry.getValue()))
      .map("\t"::concat)
      .collect(Collectors.joining("\n"));
  }

  private void restoreAfterPotentialPsiTextInconsistency() {
    WriteAction.run(() -> PushedFilePropertiesUpdater.getInstance(getProject()).filePropertiesChanged(getVirtualFile(), Conditions.alwaysTrue()));
  }

  protected List<String> extractCommentsReformattedToSingleWhitespace(PsiFile file) {
    return PsiTreeUtil.findChildrenOfType(file, PsiComment.class)
                      .stream()
                      .filter(myPolicy::trackComment)
                      .map(PsiElement::getText)
                      .map(text -> text.replaceAll("[\\s*]+", " "))
                      .map(text -> text.replaceAll("\\{@link .*?}", "{@link}"))
                      .collect(Collectors.toList());
  }

  private static void checkNoNewErrors(Project project, Editor editor, String intentionString, IntentionPolicy policy) {
    List<HighlightInfo> errors = ContainerUtil.filter(highlightErrors(project, editor), info -> policy.shouldTolerateIntroducedError(info));
    if (!errors.isEmpty()) {
      throw new AssertionError("New highlighting errors introduced after invoking " + intentionString +
                               "\nIf this is correct, add it to IntentionPolicy#mayBreakCode." +
                               "\nErrors found: " + StringUtil.join(errors, InvokeIntention::shortInfoText, ","));
    }
  }

  private static @NotNull String shortInfoText(HighlightInfo info) {
    return "'" + info.getDescription() + "'(" + info.startOffset + "," + info.endOffset + ")";
  }

  static @NotNull @Unmodifiable List<HighlightInfo> highlightErrors(Project project, Editor editor) {
    List<HighlightInfo> infos = RehighlightAllEditors.highlightEditor(editor, project);
    return ContainerUtil.filter(infos, i -> i.getSeverity() == HighlightSeverity.ERROR);
  }

  private @Nullable Document getDocumentToBeChanged(IntentionAction intention) {
    PsiElement changedElement = intention.getElementToMakeWritable(getFile());
    PsiFile changedFile = changedElement == null ? null : changedElement.getContainingFile();
    return changedFile == null ? null : changedFile.getViewProvider().getDocument();
  }

  private List<IntentionAction> getAvailableIntentions(Editor editor, PsiFile file) {
    List<IntentionAction> actions =
      ContainerUtil.filter(CodeInsightTestFixtureImpl.getAvailableIntentions(editor, file), myPolicy::mayInvokeIntention);
    if (actions.isEmpty()) return Collections.emptyList();

    // skip only after checking intentions for applicability, to catch possible exceptions from them
    int offset = editor.getCaretModel().getOffset();
    if (MadTestingUtil.isAfterError(file, offset) || MadTestingUtil.isAfterError(file, offset - 1)) {
      return Collections.emptyList();
    }

    return actions;
  }
}
