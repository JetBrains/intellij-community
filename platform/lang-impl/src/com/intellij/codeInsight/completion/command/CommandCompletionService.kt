// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.completion.command

import com.intellij.codeInsight.CodeInsightBundle
import com.intellij.codeInsight.completion.command.RemDevCommandCompletionHelpers.isCommand
import com.intellij.codeInsight.completion.command.RemDevCommandCompletionHelpers.isPostfix
import com.intellij.codeInsight.completion.command.configuration.ApplicationCommandCompletionService
import com.intellij.codeInsight.daemon.impl.HintRenderer
import com.intellij.codeInsight.editorLineStripeHint.EditorLineStripeTextRenderer
import com.intellij.codeInsight.highlighting.HighlightManager
import com.intellij.codeInsight.lookup.CharFilter
import com.intellij.codeInsight.lookup.CharFilter.CUSTOM_DEFAULT_CHAR_FILTERS
import com.intellij.codeInsight.lookup.Lookup
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupEvent
import com.intellij.codeInsight.lookup.LookupListener
import com.intellij.codeInsight.lookup.LookupManagerListener
import com.intellij.codeInsight.lookup.impl.LookupCustomizer
import com.intellij.codeInsight.lookup.impl.LookupImpl
import com.intellij.codeInsight.multiverse.EditorContextManager
import com.intellij.codeInsight.template.impl.TemplateColors
import com.intellij.codeInsight.template.postfix.settings.PostfixTemplatesSettings
import com.intellij.lang.Language
import com.intellij.lang.LanguageExtension
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.InlayModel
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.impl.EditorHighlightingPredicate
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Condition
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.removeUserData
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageEditorUtil
import com.intellij.testFramework.LightVirtualFile
import com.intellij.util.ConcurrencyUtil
import com.intellij.util.SlowOperations
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

private const val MAX_COUNT_TO_SHOW_HINT = 5

/**
 * Service class responsible for managing and providing functionality for command completion within a project.
 *
 * This class allows filtering and enhancing the behavior of code completion for commands, assisting in the
 * integration of additional matchers, hint rendering, and custom lookup arrangements. It relies on language-specific
 * completion factories to customize behavior according to individual requirements.
 */
@Service(Service.Level.PROJECT)
internal class CommandCompletionService : Disposable.Default {
  internal fun filterLookupAfterChar(typed: Char, editor: Editor, file: PsiFile, lookup: LookupImpl): Boolean {
    if (lookup.getUserData(INSTALLED_ADDITIONAL_MATCHER_KEY) == true) return false
    val suffixProvider = getSuffixProvider(file.language)?.takeIf { it.filterSuffix() == typed } ?: return false
    val offset = editor.caretModel.offset
    return offset > 0 && suffixProvider.suffix() == editor.document.immutableCharSequence[offset - 1]
  }

  fun getFactory(language: Language): CommandCompletionFactory? {
    return EP_NAME.forLanguage(language)
  }

  /**
   * The suffixes of command completion, available even when the full [CommandCompletionFactory] is not,
   * e.g. on the remote development frontend, where the lookup lives but the backend PSI does not.
   */
  fun getSuffixProvider(language: Language): CommandCompletionSuffixProvider? {
    return getFactory(language) ?: SUFFIX_EP_NAME.forLanguage(language)
  }

  fun addFilters(lookup: LookupImpl, nonWrittenFiles: Boolean, psiFile: PsiFile?, originalEditor: Editor) {
    val installed = lookup.getUserData(INSTALLED_ADDITIONAL_MATCHER_KEY)
    if (installed == true && nonWrittenFiles) return
    val language = psiFile?.language ?: return
    val suffixProvider = getSuffixProvider(language)
    val filterSuffix = suffixProvider?.filterSuffix() ?: return
    val fullSuffix = suffixProvider.suffix() + filterSuffix.toString()
    val topLevelEditor = InjectedLanguageEditorUtil.getTopLevelEditor(originalEditor)
    if (!nonWrittenFiles) {
      val document = topLevelEditor.document
      val index = findActualIndex(fullSuffix, document.immutableCharSequence, lookup.lookupOriginalStart)
      val offsetOfFullIndex = lookup.lookupOriginalStart - index
      val currentOffset = topLevelEditor.caretModel.offset
      if (index == 0 || offsetOfFullIndex < 0 ||
          offsetOfFullIndex >= document.textLength ||
          offsetOfFullIndex >= currentOffset ||
          !document.immutableCharSequence.substring(offsetOfFullIndex, currentOffset).startsWith(fullSuffix)) {
        if (installed != true) return
        lookup.removeUserData(INSTALLED_ADDITIONAL_MATCHER_KEY)
        lookup.arranger.additionalMatcher = null
        lookup.arranger.prefixChanged(lookup)
        lookup.requestResize()
        lookup.refreshUi(false, true)
        lookup.ensureSelectionVisible(true)
        return
      }
    }
    installFilters(lookup, suffixProvider.supportFiltersWithDoublePrefix())
  }

  internal fun addRemoteReadOnlyFilters(lookup: LookupImpl) {
    if (lookup.getUserData(INSTALLED_ADDITIONAL_MATCHER_KEY) == true) return
    lookup.putUserData(INSTALLED_ADDITIONAL_MATCHER_KEY, true)
    lookup.showIfMeaningless()
    // in read-only editors only the plain single-suffix mode is supported, so no double-prefix filters here
    lookup.arranger.additionalMatcher = CommandCompletionLookupItemMatcher(false)
    lookup.arranger.prefixChanged(lookup)
    lookup.requestResize()
    lookup.refreshUi(false, true)
    lookup.ensureSelectionVisible(true)
  }

  private fun installFilters(lookup: LookupImpl, filtersWithDoublePrefix: Boolean) {
    if (lookup.getUserData(INSTALLED_ADDITIONAL_MATCHER_KEY) == true) return
    lookup.putUserData(INSTALLED_ADDITIONAL_MATCHER_KEY, true)
    lookup.showIfMeaningless() // stop hiding
    val showPostfixAsSeparateGroup = PostfixTemplatesSettings.getInstance().isShowAsSeparateGroup
    if (filtersWithDoublePrefix) {
      lookup.arranger.additionalMatcher = CommandCompletionLookupItemMatcher(showPostfixAsSeparateGroup)
    }
    else if (!showPostfixAsSeparateGroup) {
      lookup.arranger.additionalMatcher = NotPostfixCompletionLookupItemMatcher
    }
    lookup.arranger.prefixChanged(lookup)
    lookup.requestResize()
    lookup.refreshUi(false, true)
    lookup.ensureSelectionVisible(true)
  }

  internal fun addFiltersAndRefreshAfterChar(lookup: LookupImpl, showIfMeaningless: Boolean = true) {
    val userData = lookup.getUserData(INSTALLED_ADDITIONAL_MATCHER_KEY)
    if (userData == true) return
    lookup.putUserData(INSTALLED_ADDITIONAL_MATCHER_KEY, true)
    if (showIfMeaningless) {
      lookup.showIfMeaningless() // stop hiding
    }
    lookup.arranger.additionalMatcher =
      CommandCompletionLookupItemMatcher(PostfixTemplatesSettings.getInstance().isShowAsSeparateGroup) // todo settings move frontend
    lookup.arranger.prefixChanged(lookup)
    lookup.requestResize()
    lookup.refreshUi(false, true)
    lookup.ensureSelectionVisible(true)
  }

  fun setHint(lookup: LookupImpl, editor: EditorImpl, nonWrittenFiles: Boolean) {
    if (lookup.getUserData(INSTALLED_HINT_KEY) == false) return
    lookup.putUserData(INSTALLED_HINT_KEY, false)
    val psiFile = lookup.psiFile ?: return
    val completionService = lookup.project.service<CommandCompletionService>()
    val suffixProvider = completionService.getSuffixProvider(psiFile.language) ?: return
    val fullSuffix = suffixProvider.suffix() + suffixProvider.filterSuffix().toString()
    val topLevelEditor = InjectedLanguageEditorUtil.getTopLevelEditor(editor)
    val index =
      if (nonWrittenFiles) 0 else findActualIndex(fullSuffix, topLevelEditor.document.immutableCharSequence, lookup.lookupOriginalStart)
    val startOffset = lookup.lookupOriginalStart - index
    val endOffset = topLevelEditor.caretModel.offset
    if (endOffset - startOffset != 1) return
    if (lookup.items.none { it.isCommand() }) return
    if (topLevelEditor.inlayModel.getInlineElementsInRange(startOffset, endOffset).isNotEmpty()) return
    val applicationCommandCompletionService = ApplicationCommandCompletionService.getInstance()
    val state = applicationCommandCompletionService.state
    if (state.showCounts > MAX_COUNT_TO_SHOW_HINT) return
    state.showCounts += 1
    val inlineElement = topLevelEditor.inlayModel.addInlineElement(
      endOffset,
      true,
      EditorLineStripeTextRenderer("      " + CodeInsightBundle.message("command.completion.filter.hint", suffixProvider.filterSuffix()))
    ) ?: return
    Disposer.register(lookup, inlineElement)
    Disposer.register(lookup) { lookup.removeUserData(INSTALLED_HINT) }

    topLevelEditor.inlayModel.addListener(object : InlayModel.Listener {
      override fun onAdded(inlay: Inlay<*>) {
        if (inlay.offset >= endOffset) {
          lookup.putUserData(INSTALLED_HINT_KEY, false)
          val installedHint = lookup.removeUserData(INSTALLED_HINT)
          if (state.showCounts > MAX_COUNT_TO_SHOW_HINT) {
            state.showCounts = MAX_COUNT_TO_SHOW_HINT
          }
          if (installedHint != null) {
            Disposer.dispose(installedHint)
          }
        }
      }
    }, lookup)

    lookup.putUserData(INSTALLED_HINT, inlineElement)
    lookup.putUserData(INSTALLED_HINT_KEY, true)
  }

  private class CommandCompletionLookupItemMatcher(private val showPostfixAsSeparateGroup: Boolean) : Condition<LookupElement> {
    override fun value(element: LookupElement): Boolean =
      element.isCommand() ||
      (showPostfixAsSeparateGroup && element.isPostfix())
  }

  private object NotPostfixCompletionLookupItemMatcher : Condition<LookupElement> {
    override fun value(element: LookupElement): Boolean =
      !element.isPostfix()
  }
}

private val EP_NAME = LanguageExtension<CommandCompletionFactory>("com.intellij.codeInsight.completion.command.factory")
private val SUFFIX_EP_NAME = LanguageExtension<CommandCompletionSuffixProvider>("com.intellij.codeInsight.completion.command.suffixProvider")

private val INSTALLED_HINT: Key<Inlay<out HintRenderer>> = Key.create("completion.command.installed.hint")
private val INSTALLED_HINT_KEY: Key<Boolean> = Key.create("completion.command.installed.hint")
private val INSTALLED_ADDITIONAL_MATCHER_KEY: Key<Boolean> = Key.create("completion.command.installed.additional.matcher")
private val INSTALLED_PROMPT_KEY: Key<AtomicBoolean> = Key.create("completion.command.installed.lookup.command.listener")

private val SUPPRESS_PREDICATE_KEY = Key.create<EditorHighlightingPredicate>("completion.command.suppress.completion.predicate")
private val PROMPT_HIGHLIGHTING = Key.create<RangeHighlighter>("completion.command.prompt.highlighting")

private val LOOKUP_HIGHLIGHTING = Key.create<List<RangeHighlighter>>("completion.command.lookup.highlighting")
private const val PROMPT_LAYER = HighlighterLayer.ERROR + 10

private val errorAttributes = setOf(
  CodeInsightColors.ERRORS_ATTRIBUTES,
  CodeInsightColors.WRONG_REFERENCES_ATTRIBUTES,
  CodeInsightColors.GENERIC_SERVER_ERROR_OR_WARNING,
  CodeInsightColors.RUNTIME_ERROR
)

internal class CommandCompletionListener : LookupManagerListener {

  override fun activeLookupChanged(oldLookup: Lookup?, newLookup: Lookup?) {
    if (newLookup !is LookupImpl) return

    if (!ApplicationCommandCompletionService.getInstance().commandCompletionEnabled()) return

    val project = newLookup.project

    val originalEditor = NonWriteAccessCommandCompletionSupport.originalEditor(newLookup.editor)

    val nonWrittenFiles: Boolean
    val editor: Editor
    val psiFile: PsiFile
    if (originalEditor != null) {
      editor = originalEditor.first
      if (NonWriteAccessCommandCompletionSupport.Frontend.isRemoteFrontendEditor(newLookup.editor)) {
        project.service<CommandCompletionService>().addRemoteReadOnlyFilters(newLookup)
        return
      }
      psiFile = EditorContextManager.getPsiFileForEditor(editor, project) ?: return
      nonWrittenFiles = true
    }
    else {
      editor = newLookup.editor
      psiFile = newLookup.psiFile ?: return
      nonWrittenFiles = false
    }

    val topLevelFile = InjectedLanguageManager.getInstance(project).getTopLevelFile(psiFile) ?: return
    if (topLevelFile.virtualFile == null || topLevelFile.virtualFile is LightVirtualFile) {
      return
    }

    val topLevelEditor = InjectedLanguageEditorUtil.getTopLevelEditor(editor) as? EditorImpl ?: return

    val completionService = project.service<CommandCompletionService>()
    completionService.addFilters(newLookup, nonWrittenFiles, psiFile, editor)

    val highlightingListener = CommandCompletionHighlightingListener(project, topLevelEditor, newLookup, psiFile, nonWrittenFiles, completionService)
    newLookup.addLookupListener(highlightingListener)
    Disposer.register(newLookup, highlightingListener)
  }
}

private class CommandCompletionHighlightingListener(
  private val project: Project,
  private val topLevelEditor: EditorImpl,
  private val lookup: LookupImpl,
  private val psiFile: PsiFile, //injected file
  private val nonWrittenFiles: Boolean,
  private val completionService: CommandCompletionService,
) : LookupListener, Disposable {

  private fun clearPromptHighlighting() {
    val installed = lookup.removeUserData(INSTALLED_PROMPT_KEY) ?: return
    if (!installed.get()) {
      return
    }

    val previousHighlighting = lookup.removeUserData(PROMPT_HIGHLIGHTING)
    if (previousHighlighting != null) {
      topLevelEditor.markupModel.removeHighlighter(previousHighlighting)
    }

    topLevelEditor.removeHighlightingPredicate(SUPPRESS_PREDICATE_KEY)
  }

  private fun clear() {
    clearPromptHighlighting()
    val highlightManager = HighlightManager.getInstance(project)
    val previousLookupHighlighting = lookup.removeUserData(LOOKUP_HIGHLIGHTING)
    previousLookupHighlighting?.forEach { t ->
      highlightManager.removeSegmentHighlighter(topLevelEditor, t)
    }
  }

  override fun uiRefreshed() {
    completionService.addFilters(lookup, nonWrittenFiles, psiFile, topLevelEditor)
    updateItem(lookup.currentItemOrEmpty)
  }

  private fun updateItem(item: LookupElement?) {
    // TODO new rd completion: support this
    //      CommandCompletionLookupElement is missing on FE, currently, see RemDevCommandCompletionHelpers.isCommand
    val element = item?.`as`(CommandCompletionLookupElement::class.java) ?: run {
      clear()
      return
    }

    if (element.useLookupString) {
      updatePromptHighlighting(element)
    }
    else {
      clearPromptHighlighting()
    }
    updateHighlighting(element)
  }

  override fun lookupCanceled(event: LookupEvent) {
    clear()
    super.lookupCanceled(event)
  }

  private fun updatePromptHighlighting(item: CommandCompletionLookupElement) {
    if (nonWrittenFiles) return
    val installed = ConcurrencyUtil.computeIfAbsent(lookup, INSTALLED_PROMPT_KEY) { AtomicBoolean(false) }
    val startOffset = lookup.lookupOriginalStart - findActualIndex(item.suffix, topLevelEditor.document.immutableCharSequence,
                                                                   lookup.lookupOriginalStart)
    val endOffset = topLevelEditor.caretModel.offset
    if (!installed.get()) {
      val range = TextRange(startOffset, endOffset)
      topLevelEditor.addHighlightingPredicate(SUPPRESS_PREDICATE_KEY, EditorHighlightingPredicate { highlighter ->
        ignoreErrorIfInRange(highlighter, range)
      })
      installed.set(true)
    }
    val previousHighlighting = lookup.getUserData(PROMPT_HIGHLIGHTING)
    previousHighlighting?.let { topLevelEditor.markupModel.removeHighlighter(it) }
    val highlighter = topLevelEditor.markupModel.addRangeHighlighter(
      TemplateColors.TEMPLATE_VARIABLE_ATTRIBUTES,
      startOffset,
      endOffset,
      PROMPT_LAYER,
      HighlighterTargetArea.EXACT_RANGE
    )
    lookup.putUserData(PROMPT_HIGHLIGHTING, highlighter)
  }

  private fun ignoreErrorIfInRange(
    highlighter: RangeHighlighter,
    range: TextRange,
  ): Boolean {
    val attributesKey = highlighter.textAttributesKey ?: return true
    return attributesKey !in errorAttributes || !range.intersects(highlighter.textRange)
  }

  override fun currentItemChanged(event: LookupEvent) {
    completionService.setHint(lookup, topLevelEditor, nonWrittenFiles)
    updateItem(event.item)
  }

  private fun updateHighlighting(element: CommandCompletionLookupElement) {
    val highlightManager = HighlightManager.getInstance(project)
    val previousHighlighting = lookup.removeUserData(LOOKUP_HIGHLIGHTING)
    previousHighlighting?.forEach { t ->
      highlightManager.removeSegmentHighlighter(topLevelEditor, t)
    }
    val diff = when (nonWrittenFiles) {
      true -> 0
      false -> findActualIndex(element.suffix, topLevelEditor.document.immutableCharSequence, lookup.lookupOriginalStart)
    }
    val startOffset = lookup.lookupOriginalStart - diff
    val highlightInfo = element.highlighting ?: return

    val rangeHighlighters = mutableListOf<RangeHighlighter>()
    val highlightedEndOffset = if (nonWrittenFiles) highlightInfo.range.endOffset else min(highlightInfo.range.endOffset, startOffset)
    if (highlightInfo.range.startOffset <= highlightedEndOffset) {
      highlightManager.addRangeHighlight(topLevelEditor,
                                         highlightInfo.range.startOffset,
                                         highlightedEndOffset,
                                         EditorColors.SEARCH_RESULT_ATTRIBUTES,
                                         false,
                                         rangeHighlighters)
      highlightManager.addRangeHighlight(topLevelEditor,
                                         highlightInfo.range.startOffset,
                                         highlightedEndOffset,
                                         highlightInfo.attributesKey,
                                         false,
                                         rangeHighlighters)
    }
    if (rangeHighlighters.isNotEmpty()) {
      lookup.putUserData(LOOKUP_HIGHLIGHTING, rangeHighlighters)
    }
  }

  override fun dispose() {
    clear()
  }
}

internal class CommandCompletionCharFilter : CharFilter() {
  override fun acceptChar(c: Char, prefixLength: Int, lookup: Lookup): Result? {
    if (!ApplicationCommandCompletionService.getInstance().commandCompletionEnabled()) return null
    if (lookup !is LookupImpl) return null

    val installedHint = lookup.removeUserData(INSTALLED_HINT)
    if (installedHint != null) {
      Disposer.dispose(installedHint)
    }

    val originalEditor = NonWriteAccessCommandCompletionSupport.originalEditor(lookup.editor)
    if (originalEditor != null) {
      // we are in command inlay, accept all chars
      return Result.ADD_TO_PREFIX
    }

    val psiFile = lookup.psiFile ?: return null
    val completionService = lookup.project.service<CommandCompletionService>()
    // the frontend has no CommandCompletionFactory, so only the suffixes are consulted here
    val suffixProvider = completionService.getSuffixProvider(psiFile.language) ?: return null

    val editor = InjectedLanguageEditorUtil.getTopLevelEditor(lookup.editor)
    val offset = editor.caretModel.offset
    if (completionService.filterLookupAfterChar(c, editor, psiFile, lookup)) {
      // filter suffix is typed (see CommandCompletionSuffixProvider.filterSuffix), accepting
      completionService.addFiltersAndRefreshAfterChar(lookup)
      return Result.ADD_TO_PREFIX
    }

    if (offset > 0 && suffixProvider.filterSuffix() == c &&
        editor.document.immutableCharSequence[offset - 1] == suffixProvider.suffix() &&
        lookup.getUserData(INSTALLED_ADDITIONAL_MATCHER_KEY) != true && !lookup.isFocused
    ) {
      return Result.ADD_TO_PREFIX
    }

    val element = lookup.currentItem ?: return null
    if (c == ' ' &&
        findCommandCompletionType(suffixProvider, false, offset, editor) is InvocationCommandType.FullLine &&
        !lookup.isFocused &&
        lookup.items.any { it.isCommand() }
    ) {
      return Result.ADD_TO_PREFIX
    }

    if (element.isCommand()) {
      if (element.lookupString == c.toString()) {
        return Result.SELECT_ITEM_AND_FINISH_LOOKUP
      }
      return Result.ADD_TO_PREFIX
    }

    return null
  }
}

/**
 * A private implementation of the `LookupCustomizer` interface that modifies a lookup instance
 * to insert additional flags.
 */
internal class CommandCompletionLookupCustomizer : LookupCustomizer {
  init {
    // The editor warm-up creates the customizers off the EDT, so the settings are read there
    ApplicationCommandCompletionService.getInstance()
  }

  override fun customizeLookup(lookupImpl: LookupImpl) {
    if (!ApplicationCommandCompletionService.getInstance().commandCompletionEnabled()) return
    val project = lookupImpl.project
    val service = project.service<CommandCompletionService>()
    val editor = lookupImpl.editor
    val topLevelEditor = InjectedLanguageEditorUtil.getTopLevelEditor(editor)
    val psiFile = EditorContextManager.getPsiFileForEditor(topLevelEditor, project) ?: return
    val element: PsiElement? =
      //it is used only in backend in split mode, so it is allowed to be on EDT
      SlowOperations.knownIssue("IJPL-181979").use {
        InjectedLanguageManager.getInstance(project).findInjectedElementAt(psiFile, topLevelEditor.caretModel.offset)
      }
    val language = element?.language ?: psiFile.language
    if (service.getSuffixProvider(language) != null) {
      lookupImpl.putUserDataIfAbsent(CUSTOM_DEFAULT_CHAR_FILTERS, true)
    }
  }
}
