// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.template.postfix.completion;

import com.intellij.codeInsight.completion.CompletionSorter;
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo;
import com.intellij.codeInsight.intention.preview.IntentionPreviewUtils;
import com.intellij.codeInsight.lookup.AutoCompletionPolicy;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupElementCustomPreviewHolder;
import com.intellij.codeInsight.lookup.LookupElementWeigher;
import com.intellij.codeInsight.template.CustomTemplateCallback;
import com.intellij.codeInsight.template.postfix.settings.PostfixTemplatesSettings;
import com.intellij.codeInsight.template.postfix.templates.LanguagePostfixTemplate;
import com.intellij.codeInsight.template.postfix.templates.PostfixLiveTemplate;
import com.intellij.codeInsight.template.postfix.templates.PostfixModExpander;
import com.intellij.codeInsight.template.postfix.templates.PostfixTemplate;
import com.intellij.codeInsight.template.postfix.templates.PostfixTemplateProvider;
import com.intellij.codeInsight.template.postfix.templates.PostfixTemplatesUtils;
import com.intellij.icons.AllIcons;
import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcompletion.ModCompletionItem;
import com.intellij.modcompletion.ModCompletionItemPresentation;
import com.intellij.modcompletion.ModCompletionItemProvider;
import com.intellij.modcompletion.ModCompletionResult;
import com.intellij.openapi.command.undo.UndoUtil;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.MarkupText;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiCodeFragment;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.impl.source.PsiFileImpl;
import com.intellij.psi.templateLanguages.TemplateLanguageUtil;
import com.intellij.psi.util.PsiUtilCore;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.VisibleForTesting;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Provides postfix templates as {@link ModCompletionItem}s for use in ModCompletion.
 * Discovers applicable postfix templates at the current offset and emits a completion item
 * for each template that supports {@link PostfixTemplate#createModExpander()}.
 */
public final class PostfixTemplateModCompletionItemProvider implements ModCompletionItemProvider {

  @Override
  public void provideItems(@NotNull CompletionContext context, @NotNull ModCompletionResult sink) {
    PostfixTemplatesSettings settings = PostfixTemplatesSettings.getInstance();
    if (!settings.isPostfixTemplatesEnabled()) return;

    PsiFile file = context.originalFile();
    int offset = context.offset();
    if (offset <= 0) return;

    var language = PsiUtilCore.getLanguageAtOffset(file, offset);

    for (PostfixTemplateProvider provider : LanguagePostfixTemplate.LANG_EP.allForLanguage(language)) {
      ProgressManager.checkCanceled();
      CharSequence fileContent = file.getFileDocument().getCharsSequence();
      String key = PostfixLiveTemplate.computeTemplateKeyWithoutContextChecking(provider, context.getProject(), language, fileContent, offset);
      if (key == null) continue;

      // The checks that do not need the copy of the file come first: without a template for the key, the file is not copied.
      // The dumb mode check is the first of them: a template that is not dumb-aware can read an index in each of its methods.
      // The collection of the templates does this check, because a set of templates calls `hashCode` of each of its templates.
      DumbService dumbService = DumbService.getInstance(context.getProject());
      List<PostfixTemplate> templates = new ArrayList<>();
      for (PostfixTemplate template : PostfixTemplatesUtils.getAvailableTemplates(provider, dumbService::isUsableInCurrentContext)) {
        ProgressManager.checkCanceled();
        //doesn't support `..`
        //so no mod command postfix for `..`
        if (!template.getKey().startsWith(key)) continue;
        if (!template.isEnabled(provider)) continue;
        if (!template.isApplicableForModCommand()) continue;
        if (template.createModExpander() == null) continue;
        templates.add(template);
      }
      if (templates.isEmpty()) continue;

      int newOffset = offset - key.length();
      PsiFile copyFile = copyWithoutKey(file, fileContent, newOffset, offset);
      provider.prepareCopyForModCommand(copyFile, newOffset);

      Document copyDocument = copyFile.getFileDocument();
      PsiElement copyContext = CustomTemplateCallback.getContext(copyFile, newOffset > 0 ? newOffset - 1 : newOffset);

      for (PostfixTemplate template : templates) {
        ProgressManager.checkCanceled();
        if (!template.isApplicable(copyContext, copyDocument, newOffset)) continue;
        sink.accept(new PostfixModCompletionItem(provider, template, key));
      }
    }
  }

  /**
   * A copy of {@code file} with the text {@code fileContent} without the range from {@code start} to {@code end}.
   * <p>
   * The copy of a plain file is a copy of its tree, and the key is then removed from the copy.
   * The code blocks that the original file did not parse stay not parsed in the copy.
   * The copy from the text, as {@link PostfixLiveTemplate#copyFile} makes it, marks each node as generated,
   * and the mark parses each code block of the file.
   * <p>
   * The copy of a code fragment is a code fragment with the same kind and context.
   * It gets the text {@code fileContent} without the key, and not a tree copy with the key removed.
   * For a tree copy of a code fragment, {@link PsiFileImpl#setOriginalFile} finds a cycle
   * in the copies of the view provider and throws.
   * <p>
   * An injected fragment, a file with more than one root, and a file whose tree does not match its document
   * get the copy from the text.
   */
  private static @NotNull PsiFile copyWithoutKey(@NotNull PsiFile file, @NotNull CharSequence fileContent, int start, int end) {
    Project project = file.getProject();
    if (file instanceof PsiFileImpl &&
        !(file instanceof PsiCodeFragment) &&
        file.getViewProvider().getAllFiles().size() == 1 &&
        !InjectedLanguageManager.getInstance(project).isInjectedFragment(file)) {
      PsiFileImpl copy = (PsiFileImpl)file.copy();
      Document copyDocument = copy.getFileDocument();
      if (StringUtil.equals(copyDocument.getCharsSequence(), fileContent)) {
        copy.setOriginalFile(TemplateLanguageUtil.getBaseFile(file));
        VirtualFile copyVirtualFile = copy.getVirtualFile();
        if (copyVirtualFile != null) {
          UndoUtil.disableUndoFor(copyVirtualFile);
        }
        copyDocument.deleteString(start, end);
        PsiDocumentManager.getInstance(project).commitDocument(copyDocument);
        return copy;
      }
    }
    StringBuilder contentWithoutKey = new StringBuilder();
    contentWithoutKey.append(fileContent.subSequence(0, start));
    contentWithoutKey.append(fileContent.subSequence(end, fileContent.length()));
    if (file instanceof PsiCodeFragment) {
      PsiFile copy = (PsiFile)file.copy();
      Document copyDocument = copy.getFileDocument();
      copyDocument.setText(contentWithoutKey);
      PsiDocumentManager.getInstance(project).commitDocument(copyDocument);
      return copy;
    }
    return PostfixLiveTemplate.copyFile(file, contentWithoutKey);
  }

  @VisibleForTesting
  public static final class PostfixModCompletionItem implements ModCompletionItem, LookupElementCustomPreviewHolder {
    private final @NotNull PostfixTemplate myTemplate;
    private final @NotNull PostfixTemplateProvider myProvider;
    private final @NotNull String myKey;

    PostfixModCompletionItem(@NotNull PostfixTemplateProvider provider,
                                     @NotNull PostfixTemplate template,
                                     @NotNull String key) {
      myTemplate = template;
      myProvider = provider;
      myKey = key;
    }

    @Override
    public @NotNull String mainLookupString() {
      return StringUtil.trimStart(myTemplate.getKey(), ".");
    }

    @Override
    public @NotNull AutoCompletionPolicy autoCompletionPolicy() {
      return AutoCompletionPolicy.NEVER_AUTOCOMPLETE;
    }

    @Override
    public @NotNull Set<String> additionalLookupStrings() {
      return Set.of();
    }

    @Override
    public @NotNull Object contextObject() {
      return myTemplate;
    }

    @Override
    public @NotNull ModCompletionItemPresentation presentation() {
      return new ModCompletionItemPresentation(MarkupText.plainText(myTemplate.getPresentableName()))
        .withMainIcon(() -> AllIcons.Nodes.Template)
        .withDetailText(MarkupText.plainText(myTemplate.getExample()));
    }

    /**
     * The completion engine builds the context from the top-level file, so switch to the injected fragment
     * as a whole via {@link ActionContext#mapToInjected()}: the key range and the expansion must be computed
     * in the same coordinate space as {@link ActionContext#offset()} and {@link ActionContext#selection()}.
     */
    private @NotNull ModCommand expand(@NotNull ActionContext ctx, @NotNull String key) {
      PostfixModExpander expander = myTemplate.createModExpander();
      if (expander == null) return ModCommand.nop();
      ActionContext context = ctx.mapToInjected();
      TextRange keyRange = PostfixTemplatesUtils.computeKeyRange(context, key, myTemplate.getKey());
      return expander.expand(context, myProvider, keyRange);
    }

    @Override
    public @NotNull ModCommand perform(@NotNull ActionContext actionContext, @NotNull InsertionContext insertionContext) {
      return expand(actionContext, myKey);
    }

    @Override
    public @NotNull IntentionPreviewInfo preview(@NotNull ActionContext ctx) {
      if (!myTemplate.isApplicableForModCommand()) return IntentionPreviewInfo.EMPTY;
      PsiFile file = ctx.file();
      CharSequence sequence = file.getFileDocument().getCharsSequence();
      String key = PostfixLiveTemplate.computeTemplateKeyWithoutContextChecking(
        myProvider, file.getProject(), file.getLanguage(), sequence, ctx.offset());
      if (key == null) return IntentionPreviewInfo.EMPTY;
      return IntentionPreviewUtils.getModCommandPreview(expand(ctx, key), ctx);
    }
  }

  @Override
  public boolean isEnabled() {
    return Registry.is("postfix.template.mod.completion.enabled", false);
  }

  @Override
  public @NotNull CompletionSorter getSorter(@NotNull CompletionContext context) {
    CompletionSorter sorter = CompletionSorter.defaultSorter(context, context.matcher());
    return sorter.weigh(new LookupElementWeigher("postfix_length") {
      @Override
      public @NotNull Integer weigh(@NotNull LookupElement element) {
        return element.getLookupString().length();
      }
    });
  }
}
