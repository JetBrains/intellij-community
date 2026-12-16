/*
 * Copyright 2000-2017 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.testFramework.propertyBased;

import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.codeInsight.completion.CodeCompletionHandlerBase;
import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupElementDecorator;
import com.intellij.codeInsight.lookup.LookupElementPresentation;
import com.intellij.codeInsight.lookup.LookupEvent;
import com.intellij.codeInsight.lookup.LookupEx;
import com.intellij.codeInsight.lookup.LookupManager;
import com.intellij.codeInsight.lookup.impl.LookupImpl;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.actionSystem.EditorActionManager;
import com.intellij.openapi.editor.actionSystem.TypedAction;
import com.intellij.openapi.editor.ex.util.EditorUtil;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Comparing;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiPlainText;
import com.intellij.psi.PsiReference;
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageEditorUtil;
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageUtil;
import com.intellij.psi.util.PsiUtilBase;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.fixtures.TestLookupElementPresentation;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.UIUtil;
import junit.framework.TestCase;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.jetCheck.Generator;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.intellij.diagnostic.ControlFlowExceptionsKt.rethrowControlFlowException;

public class InvokeCompletion extends ActionOnFile {
  private static final Logger LOG = Logger.getInstance(InvokeCompletion.class);
  private final CompletionPolicy myPolicy;

  public InvokeCompletion(@NotNull PsiFile file, @NotNull CompletionPolicy policy) {
    super(file);
    myPolicy = policy;
  }

  @Override
  public void performCommand(@NotNull Environment env) {
    int offset = EdtTestUtil.runInEdtAndGet(() -> {
      int position = generateDocOffset(env, null);
      env.logMessage("Invoke basic completion at " + MadTestingUtil.getPositionDescription(position, getDocument()));
      return position;
    });

    String selectionCharacters = myPolicy.getPossibleSelectionCharacters();
    char c = selectionCharacters.charAt(env.generateValue(Generator.integers(0, selectionCharacters.length() - 1), null));
    performActionAt(offset, c, env);
  }

  private void performActionAt(int offset, char completionChar, Environment env) {
    Project project = getProject();
    Editor editor = EdtTestUtil.runInEdtAndGet(() -> {
      Editor opened = FileEditorManager.getInstance(project).openTextEditor(new OpenFileDescriptor(project, getVirtualFile(), 0), true);
      assert opened != null;
      PsiDocumentManager.getInstance(project).commitAllDocuments();
      opened.getCaretModel().moveToOffset(offset);
      return opened;
    });
    assert editor != null;

    CharSequence textBefore = editor.getDocument().getImmutableCharSequence();

    MadTestingUtil.restrictChangesToDocument(editor.getDocument(), () -> {
      Disposable raiseCompletionLimit = Disposer.newDisposable();
      Registry.get("ide.completion.variant.limit").setValue(100_000, raiseCompletionLimit);
      try {
        Completion completion = EdtTestUtil.runInEdtAndGet(() -> {
          PsiTestUtil.checkPsiStructureWithCommit(getFile(), file -> PsiTestUtil.checkStubsMatchText(file));
          Editor caretEditor = InjectedLanguageUtil.getEditorForInjectedLanguageNoCommit(editor, getFile());
          return invokeCompletion(caretEditor, Objects.requireNonNull(PsiUtilBase.getPsiFileInEditor(caretEditor, project)));
        });
        checkAndSelectCompletion(completion, completionChar, env);
        EdtTestUtil.runInEdtAndWait(() -> PsiTestUtil.checkPsiStructureWithCommit(getFile(), file -> PsiTestUtil.checkStubsMatchText(file)));
      }
      catch (Throwable e) {
        rethrowControlFlowException(e);
        LOG.debug("Text before completion:\n" + textBefore);
        env.logMessage("Error happened, the file's text before invoking printed to the debug log, search for 'Text before completion' there");
        throw e;
      }
      finally {
        Disposer.dispose(raiseCompletionLimit);
        EdtTestUtil.runInEdtAndWait(() -> LookupManager.getInstance(project).hideActiveLookup());
        UIUtil.dispatchAllInvocationEvents();
      }
    });
  }

  private record Completion(Editor editor, int caretOffset, long stampBefore, String expectedVariant,
                            boolean prefixEqualsExpected, boolean shouldCheckDuplicates) { }

  private Completion invokeCompletion(@NotNull Editor editor, @NotNull PsiFile file) {
    int caretOffset = editor.getCaretModel().getOffset();

    PsiElement leaf = file.findElementAt(TargetElementUtil.adjustOffset(file, getDocument(), caretOffset));
    PsiReference ref = TargetElementUtil.findReference(editor);

    String expectedVariant = leaf == null || leaf instanceof PsiPlainText ? null : myPolicy.getExpectedVariant(editor, file, leaf, ref);
    boolean prefixEqualsExpected = isPrefixEqualToExpectedVariant(caretOffset, leaf, ref, expectedVariant);
    boolean shouldCheckDuplicates = myPolicy.shouldCheckDuplicates(editor, file, file.findElementAt(caretOffset));
    long stampBefore = getDocument().getModificationStamp();

    new CodeCompletionHandlerBase(CompletionType.BASIC).invokeCompletion(getProject(), editor);
    return new Completion(editor, caretOffset, stampBefore, expectedVariant, prefixEqualsExpected, shouldCheckDuplicates);
  }

  private void checkAndSelectCompletion(Completion completion, char completionChar, Environment env) {
    Editor editor = completion.editor();
    String expectedVariant = completion.expectedVariant();
    String notFound = ". Please either fix completion so that the variant is suggested, " +
                      "or, if absolutely needed, tweak CompletionPolicy to exclude it.";

    LookupEx lookup = LookupManager.getActiveLookup(editor);
    if (lookup == null) {
      if (editor.getCaretModel().getOffset() != completion.caretOffset() ||
          editor.getDocument().getModificationStamp() != completion.stampBefore()) {
        env.logMessage("Completion item was auto-inserted");
        return;
      }
      env.logMessage("No lookup");
      if (expectedVariant == null || completion.prefixEqualsExpected() || !checkHighlightingErrorsAtCaret(editor, env, expectedVariant)) {
        return;
      }

      TestCase.fail("No lookup, but expected '" + expectedVariant + "' among completion variants" + notFound);
    }

    List<LookupElement> items = lookup.getItems();
    if (expectedVariant != null) {
      LookupElement sameItem = EdtTestUtil.runInEdtAndGet(() -> ContainerUtil.find(items, e ->
        e.getAllLookupStrings().stream().anyMatch(s -> Comparing.equal(s, expectedVariant, e.isCaseSensitive()))));
      if (sameItem == null && !checkHighlightingErrorsAtCaret(editor, env, expectedVariant)) {
        return;
      }
      TestCase.assertNotNull("No variant '" + expectedVariant + "' among " + items + notFound, sameItem);
    }

    EdtTestUtil.runInEdtAndWait(() -> {
      if (completion.shouldCheckDuplicates()) {
        checkNoDuplicates(items);
      }
      LookupElement item = env.generateValue(Generator.sampledFrom(items), null);
      env.logMessage("Select '" + item + "' with '" + StringUtil.escapeStringCharacters(String.valueOf(completionChar)) + "'");
      lookup.setCurrentItem(item);
      if (LookupEvent.isSpecialCompletionChar(completionChar)) {
        ((LookupImpl)lookup).finishLookup(completionChar, item);
      }
      else {
        EditorActionManager.getInstance();
        TypedAction.getInstance().actionPerformed(editor, completionChar, EditorUtil.getEditorDataContext(lookup.getTopLevelEditor()));
      }
      // The lookup can stay open after the typed character. Its async tasks wait for a commit, and some tests disable the background commit.
      PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
    });
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
  }

  private boolean checkHighlightingErrorsAtCaret(Editor editor, Environment env, String expectedVariant) {
    Editor hostEditor = InjectedLanguageEditorUtil.getTopLevelEditor(editor);
    List<HighlightInfo> infos = InvokeIntention.highlightErrors(getProject(), hostEditor);
    int caretOffset = hostEditor.getCaretModel().getOffset();
    boolean hasErrors = ContainerUtil.exists(infos, i -> i.containsInclusive(caretOffset));
    if (hasErrors) {
      env.logMessage("Found syntax errors at the completion point, skipping expected completion check for '" + expectedVariant + "'");
      return false;
    }
    return true;
  }

  private boolean isPrefixEqualToExpectedVariant(int caretOffset, PsiElement leaf, PsiReference ref, String expectedVariant) {
    if (expectedVariant == null) return false;

    int expectedEnd = ref != null ? ref.getRangeInElement().getEndOffset() + ref.getElement().getTextRange().getStartOffset() :
                      leaf != null ? leaf.getTextRange().getEndOffset() :
                      0;
    return expectedEnd == caretOffset && getFile().getText().substring(0, caretOffset).endsWith(expectedVariant);
  }

  private void checkNoDuplicates(List<? extends LookupElement> items) {
    Map<List<?>, LookupElement> presentations = new HashMap<>();
    for (LookupElement item : items) {
      LookupElementPresentation p = TestLookupElementPresentation.renderReal(item);
      if (seemsTruncated(p.getItemText()) || seemsTruncated(p.getTailText()) || seemsTruncated(p.getTypeText())) {
        continue;
      }

      List<Object> info = Arrays.asList(TestLookupElementPresentation.unwrapIcon(p.getIcon()),
                                        p.getItemText(), p.getItemTextForeground(), p.isItemTextBold(), p.isItemTextUnderlined(),
                                        p.getTailFragments(),
                                        p.getTypeText(), TestLookupElementPresentation.unwrapIcon(p.getTypeIcon()), p.isTypeGrayed(),
                                        p.isStrikeout());
      var prev = presentations.put(info, item);
      if (prev != null && !myPolicy.areDuplicatesOk(prev, item)) {
        Function<LookupElement, String> itemInfoFn = it ->
          it + ";" + Stream.iterate(it, Objects::nonNull, i -> i instanceof LookupElementDecorator<?> dec ? dec.getDelegate() : null)
            .map(i -> i.getClass().getName()).collect(Collectors.joining("->"));
        TestCase.fail("Duplicate suggestions: " + p + "(item1: " + itemInfoFn.apply(prev) + "; item2:" + itemInfoFn.apply(item) + ")");
      }
    }
  }

  private static boolean seemsTruncated(String text) {
    return text != null && text.contains("...");
  }

}
