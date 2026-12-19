// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source.tree.injected;

import com.intellij.codeInsight.daemon.impl.DaemonProgressIndicator;
import com.intellij.injected.editor.DocumentWindow;
import com.intellij.injected.editor.VirtualFileWindow;
import com.intellij.lang.ASTNode;
import com.intellij.lang.FileASTNode;
import com.intellij.lang.Language;
import com.intellij.lang.LanguageExtension;
import com.intellij.lang.LanguageParserDefinitions;
import com.intellij.lang.ParserDefinition;
import com.intellij.lang.injection.InjectedFileCustomizer;
import com.intellij.lang.injection.MultiHostRegistrar;
import com.intellij.openapi.diagnostic.Attachment;
import com.intellij.openapi.diagnostic.RuntimeExceptionWithAttachments;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.ex.DocumentEx;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.impl.FileDocumentManagerBase;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Comparing;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.ProperTextRange;
import com.intellij.openapi.util.Segment;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.AbstractFileViewProvider;
import com.intellij.psi.FileViewProvider;
import com.intellij.psi.LanguageSubstitutors;
import com.intellij.psi.LiteralTextEscaper;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiLanguageInjectionHost;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.impl.BlockSupportImpl;
import com.intellij.psi.impl.BooleanRunnable;
import com.intellij.psi.impl.DebugUtil;
import com.intellij.psi.impl.DiffLog;
import com.intellij.psi.impl.PsiDocumentManagerBase;
import com.intellij.psi.impl.PsiDocumentManagerEx;
import com.intellij.psi.impl.PsiManagerEx;
import com.intellij.psi.impl.PsiToDocumentSynchronizer;
import com.intellij.psi.impl.smartPointers.Identikit;
import com.intellij.psi.impl.smartPointers.SelfElementInfo;
import com.intellij.psi.impl.smartPointers.SmartPointerManagerEx;
import com.intellij.psi.impl.source.DummyHolderFactory;
import com.intellij.psi.impl.source.PsiFileImpl;
import com.intellij.psi.impl.source.resolve.FileContextUtil;
import com.intellij.psi.impl.source.tree.FileElement;
import com.intellij.psi.impl.source.tree.TreeElement;
import com.intellij.psi.impl.source.tree.TreeUtil;
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning;
import com.intellij.psi.injection.ReferenceInjector;
import com.intellij.psi.templateLanguages.TemplateLanguageFileViewProvider;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.psi.util.PsiVersioningService;
import com.intellij.util.ObjectUtils;
import com.intellij.util.PathUtil;
import com.intellij.util.SmartList;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import java.lang.ref.Reference;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@ApiStatus.Internal
public final class InjectionRegistrarImpl implements MultiHostRegistrar {
  private static final LanguageExtension<InjectedFileCustomizer> INJECTED_FILE_CUSTOMIZERS =
    new LanguageExtension<>("com.intellij.injectedFileCustomizer");

  private final PsiDocumentManagerEx myDocumentManagerBase;
  private List<PsiFile> resultFiles;
  private List<Pair<ReferenceInjector, Place>> resultReferences;
  private Language myLanguage;
  private List<PlaceInfo> placeInfos;
  private boolean cleared = true;
  private String fileExtension;
  @SuppressWarnings("rawtypes")
  private Map<Key, Object> myUserData;
  private final Project myProject;
  private final DocumentEx myHostDocument;
  private final VirtualFile myHostVirtualFile;
  private final PsiElement myContextElement;
  private final PsiFile myHostPsiFile;
  private Thread currentThread;

  public InjectionRegistrarImpl(@NotNull Project project,
                                @NotNull PsiFile hostPsiFile,
                                @NotNull PsiElement contextElement,
                                @NotNull PsiDocumentManager docManager) {
    myProject = project;
    myContextElement = contextElement;
    myHostPsiFile = PsiUtilCore.getTemplateLanguageFile(hostPsiFile);
    FileViewProvider viewProvider = myHostPsiFile.getViewProvider();
    if (viewProvider instanceof InjectedFileViewProvider) throw new IllegalArgumentException(viewProvider + " must not be injected");
    myHostVirtualFile = viewProvider.getVirtualFile();
    myDocumentManagerBase = (PsiDocumentManagerEx)docManager;
    myHostDocument = (DocumentEx)viewProvider.getDocument();
  }

  @Nullable
  @ApiStatus.Internal
  public InjectionResult getInjectedResult() {
    return resultFiles == null && resultReferences == null
           ? null : new InjectionResult(myHostPsiFile, ContainerUtil.isEmpty(resultFiles) ? null : resultFiles, resultReferences);
  }

  @SuppressWarnings("deprecation")
  private boolean isRefreshingShreds(@NotNull TextRange range) {
    PsiToDocumentSynchronizer synchronizer = myDocumentManagerBase.getSynchronizer();
    return ContainerUtil.exists(InjectedLanguageUtilBase.getCachedInjectedDocuments(myHostPsiFile),
                                document -> synchronizer.isDocumentAffectedByTransactions(document) &&
                                            ContainerUtil.exists(document.getHostRanges(), range::intersects));
  }

  @Override
  public @NotNull MultiHostRegistrar startInjecting(@NotNull Language language) {
    return startInjecting(language, null);
  }

  @Override
  public @NotNull MultiHostRegistrar startInjecting(@NotNull Language language, @Nullable String extension) {
    fileExtension = extension;
    placeInfos = new SmartList<>();

    if (!cleared) {
      clear();
      throw new IllegalStateException("Seems you haven't called doneInjecting()");
    }
    currentThread = Thread.currentThread();

    if (LanguageParserDefinitions.INSTANCE.forLanguage(language) == null) {
      throw new UnsupportedOperationException("Cannot inject language '" + language + "' because it has no ParserDefinition");
    }
    myLanguage = language;
    return this;
  }

  private void clear() {
    fileExtension = null;
    myLanguage = null;

    cleared = true;
    placeInfos = null;
    currentThread = null;
    myUserData = null;
  }

  @Override
  public @NotNull MultiHostRegistrar addPlace(@NonNls @Nullable String prefix,
                                              @NonNls @Nullable String suffix,
                                              @NotNull PsiLanguageInjectionHost host,
                                              @NotNull TextRange rangeInsideHost) {
    checkThreading();
    if (myLanguage == null) {
      clear();
      throw new IllegalStateException("Seems you haven't called startInjecting()");
    }
    if (!host.isValidHost()) {
      throw new RuntimeExceptionWithAttachments(
        host + ".isValidHost() in " + host.getClass() + " returned false so you mustn't inject here.",
        new Attachment("host.txt", host.getText()));
    }
    PsiFile containingFile = PsiUtilCore.getTemplateLanguageFile(host);
    assert containingFile == myHostPsiFile : exceptionContext("Trying to inject into foreign file: " + containingFile, myLanguage,
                                                              myHostPsiFile, myHostVirtualFile, myHostDocument, placeInfos,
                                                              myDocumentManagerBase);
    TextRange hostTextRange = host.getTextRange();
    if (!hostTextRange.contains(rangeInsideHost.shiftRight(hostTextRange.getStartOffset()))) {
      clear();
      throw new IllegalArgumentException(
        "rangeInsideHost must lie within host text range. rangeInsideHost:" + rangeInsideHost + "; host textRange:" +
        hostTextRange);
    }

    cleared = false;
    String nnPrefix = StringUtil.isEmpty(prefix) ? "" : prefix; // intern empty strings too to reduce gc
    String nnSuffix = StringUtil.isEmpty(suffix) ? "" : suffix; // intern empty strings too to reduce gc
    PlaceInfo info = new PlaceInfo(nnPrefix, nnSuffix, host, rangeInsideHost, hostText(host, placeInfos));
    placeInfos.add(info);

    return this;
  }

  @Override
  public @NotNull <T> MultiHostRegistrar putInjectedFileUserData(@NotNull Key<T> key, @Nullable T data) {
    if (myUserData == null) {
      if (data == null) return this;
      myUserData = new HashMap<>();
    }
    if (data == null) {
      myUserData.remove(key);
    }
    else {
      myUserData.put(key, data);
    }
    return this;
  }

  private void checkThreading() {
    if (currentThread != Thread.currentThread()) {
      throw new IllegalStateException(
        "Wow, you must not start injecting in one thread (" + currentThread + ") and finish in the other (" + Thread.currentThread() + ")");
    }
  }

  /**
   * Returns the host text of the previous place when that place has the same host, so that the places of one host share one text.
   */
  @VisibleForTesting
  public static @NotNull String hostText(@NotNull PsiLanguageInjectionHost host, @NotNull List<PlaceInfo> placeInfos) {
    PlaceInfo previous = ContainerUtil.getLastItem(placeInfos);
    return previous != null && previous.getHost() == host ? previous.getHostText() : host.getText();
  }

  private static void decode(@NotNull PlaceInfo info, @NotNull StringBuilder outChars) {
    int startOffset = outChars.length();
    outChars.append(info.getPrefix());
    LiteralTextEscaper<? extends PsiLanguageInjectionHost> textEscaper = info.getEscaper();

    TextRange relevantRange = info.getRelevantRangeInsideHost();
    if (relevantRange == null) {
      relevantRange = TextRange.from(textEscaper.getRelevantTextRange().getStartOffset(), 0);
    }
    else {
      int before = outChars.length();
      boolean decodeSuccessful = textEscaper.decode(relevantRange, outChars);
      int after = outChars.length();
      assert after >= before : "Escaper " + textEscaper + "(" + textEscaper.getClass() + ") must not mangle char buffer";
      if (!decodeSuccessful) {
        // if there are invalid chars, adjust the range
        int charsDecodedSuccessfully = outChars.length() - before;
        int startOffsetInHost = textEscaper.getOffsetInHost(0, info.getRegisteredRangeInsideHost());
        assert relevantRange.containsOffset(startOffsetInHost) :
          textEscaper.getClass() + " is inconsistent: its.getOffsetInHost(0) = " + startOffsetInHost +
          " while its relevantRange=" + relevantRange;

        int endOffsetInHost = textEscaper.getOffsetInHost(charsDecodedSuccessfully, info.getRegisteredRangeInsideHost());
        assert relevantRange.containsOffset(endOffsetInHost) :
          textEscaper.getClass() + " is inconsistent: its.getOffsetInHost(" + charsDecodedSuccessfully + ") = " +
          endOffsetInHost + " while its relevantRange=" + relevantRange;
        ProperTextRange successfulHostRange = new ProperTextRange(startOffsetInHost, endOffsetInHost);
        relevantRange = relevantRange.intersection(successfulHostRange);
      }
    }
    outChars.append(info.getSuffix());
    int endOffset = outChars.length();
    info.setRangeInDecodedPSI(new ProperTextRange(startOffset, endOffset));
    info.setRangeInHostElement(relevantRange);
  }

  private static @NotNull ShredImpl createShred(@NotNull PlaceInfo info, @NotNull StringBuilder outChars, @NotNull PsiFile hostPsiFile) {
    decode(info, outChars);

    TextRange relevantRange = info.getRangeInHostElement();

    TextRange hostTextRange = info.getHost().getTextRange();
    TextRange relevantRangeInHostFile = relevantRange.shiftRight(hostTextRange.getStartOffset());
    SmartPointerManagerEx manager = SmartPointerManagerEx.getInstanceEx(hostPsiFile.getProject());
    return new ShredImpl(manager.createSmartPsiFileRangePointer(hostPsiFile, relevantRangeInHostFile, true),
                         manager.createSmartPsiElementPointer(info.getHost(), hostPsiFile, true),
                         info.getPrefix(), info.getSuffix(), info.getRangeInDecodedPSI(), false, info.getEscaper().isOneLine());
  }

  @Override
  public void doneInjecting() {
    checkThreading();
    try {
      if (myLanguage == null) {
        throw new IllegalStateException("Seems you haven't called startInjecting()");
      }
      if (placeInfos.isEmpty()) {
        throw new IllegalStateException("Seems you haven't called addPlace()");
      }
      Language forcedLanguage = myContextElement.getUserData(SingleRootInjectedFileViewProvider.LANGUAGE_FOR_INJECTED_COPY_KEY);
      checkForCorrectContextElement(placeInfos, myContextElement, myLanguage, myHostPsiFile, myHostVirtualFile, myHostDocument,
                                    myDocumentManagerBase);

      createAndRegisterInjected(forcedLanguage);
    }
    finally {
      clear();
    }
  }

  private static void checkForCorrectContextElement(@NotNull List<PlaceInfo> placeInfos,
                                                    @NotNull PsiElement contextElement,
                                                    @NotNull Language language,
                                                    @NotNull PsiFile hostPsiFile,
                                                    @NotNull VirtualFile hostVirtualFile,
                                                    @NotNull DocumentEx hostDocument,
                                                    @NotNull PsiDocumentManagerEx documentManager) {
    boolean isAncestor = false;
    for (PlaceInfo info : placeInfos) {
      isAncestor |= PsiTreeUtil.isAncestor(contextElement, info.getHost(), false);
    }
    assert isAncestor : exceptionContext(
      "Context element " + contextElement.getTextRange() + ": '" + contextElement + "' (" + contextElement.getClass() + "); " +
      " must be the parent of at least one of injection hosts", language,
      hostPsiFile, hostVirtualFile, hostDocument, placeInfos, documentManager);
  }

  @SuppressWarnings("removal")
  private void createAndRegisterInjected(Language forcedLanguage) {
    StringBuilder decodedChars = new StringBuilder();
    Place place = new Place(ContainerUtil.map(placeInfos, info -> {
      ShredImpl shred = createShred(info, decodedChars, myHostPsiFile);
      info.setNewInjectionHostRange(shred.getSmartPointer().getRange());
      return shred;
    }));
    DocumentWindowImpl documentWindow = new DocumentWindowImpl(myHostDocument, place);
    String fileName = PathUtil.makeFileName(myHostVirtualFile.getName(), fileExtension);

    if (refreshShreds(place, documentWindow, decodedChars, fileName, forcedLanguage)) return;

    ASTNode[] parsedNodes = parseFile(forcedLanguage, documentWindow, decodedChars, fileName);
    // The base root goes last: registerDocument publishes the window, and the window must have every root by then.
    Arrays.sort(parsedNodes, Comparator.comparing(InjectionRegistrarImpl::isBaseRoot));
    for (ASTNode node : parsedNodes) {
      PsiFile psiFile = (PsiFile)node.getPsi();
      InjectedFileViewProvider viewProvider = (InjectedFileViewProvider)psiFile.getViewProvider();
      synchronized (InjectedLanguageManagerImpl.ourInjectionPsiLock) {
        if (psiFile.getLanguage() == viewProvider.getBaseLanguage()) {
          psiFile = createOrMergeInjectedFile(myHostPsiFile, myDocumentManagerBase, place, documentWindow, psiFile, viewProvider);
          addFileToResults(psiFile);
        }
        else {
          cacheEverything(place, documentWindow, viewProvider, psiFile);
        }
        applyUserData(psiFile);

        DocumentWindowImpl retrieved = (DocumentWindowImpl)myDocumentManagerBase.getDocument(psiFile);
        assertEverythingIsAllright(myDocumentManagerBase, retrieved, psiFile);
      }
    }
  }

  private static boolean isBaseRoot(@NotNull ASTNode node) {
    PsiFile psiFile = (PsiFile)node.getPsi();
    return psiFile.getLanguage() == psiFile.getViewProvider().getBaseLanguage();
  }

  private ASTNode @NotNull [] parseFile(@Nullable Language forcedLanguage,
                                       @NotNull DocumentWindowImpl documentWindow,
                                       @NotNull StringBuilder decodedChars,
                                       @NotNull String fileName) {
    return PsiVersioningService.createVersionedPsiElements(myHostPsiFile, () ->
      parseFile(myLanguage, forcedLanguage, documentWindow, myHostVirtualFile, myHostDocument, myHostPsiFile, myProject,
                documentWindow.getText(), placeInfos, decodedChars, fileName, myDocumentManagerBase));
  }

  @SuppressWarnings("removal")
  private static boolean canReuseInjectedFile(@NotNull PsiFile injectedFile,
                                              @NotNull DocumentWindowImpl newWindow,
                                              @NotNull Language language,
                                              @NotNull String fileName) {
    InjectedFileViewProvider viewProvider = (InjectedFileViewProvider)injectedFile.getViewProvider();
    DocumentWindowImpl oldWindow = viewProvider.getDocument();
    VirtualFileWindowImpl virtualFile = (VirtualFileWindowImpl)viewProvider.getVirtualFile();
    return oldWindow.getDelegate() == newWindow.getDelegate() && virtualFile.getLanguage() == language &&
           virtualFile.getName().equals(fileName) && oldWindow.hasSameLineMetadata(newWindow) &&
           intersect(oldWindow, newWindow);
  }

  /**
   * Refreshes the shreds after an edit to injected PSI updates the hosts.
   * A host can restore syntax, such as indentation, which changes fragment boundaries.
   * Reuses the edited injected PSI and its document window when the new injection is compatible.
   * Reparses and merges other language roots when needed.
   *
   * @return {@code true} if an overlapping window has an active transaction, including when reuse fails;
   *         {@code false} otherwise. A {@code true} result tells the caller to skip normal injection creation.
   */
  @SuppressWarnings({"deprecation", "removal"})
  private boolean refreshShreds(@NotNull Place place,
                                @NotNull DocumentWindowImpl candidateWindow,
                                @NotNull StringBuilder decodedChars,
                                @NotNull String fileName,
                                @Nullable Language forcedLanguage) {
    boolean refreshing = false;
    boolean installed = false;
    try {
      PsiToDocumentSynchronizer synchronizer = myDocumentManagerBase.getSynchronizer();
      List<DocumentWindow> documents = List.copyOf(InjectedLanguageUtilBase.getCachedInjectedDocuments(myHostPsiFile));
      for (DocumentWindow document : documents) {
        DocumentWindowImpl window = (DocumentWindowImpl)document;
        if (!synchronizer.isDocumentAffectedByTransactions(window) || !intersect(window, candidateWindow)) continue;
        refreshing = true;
        if (resultFiles == null) resultFiles = new SmartList<>();
        VirtualFile virtualFile = FileDocumentManager.getInstance().getFile(window);
        if (!(virtualFile instanceof VirtualFileWindowImpl fileWindow) ||
            !(PsiManagerEx.getInstanceEx(myProject).getFileManager().findCachedViewProvider(virtualFile)
              instanceof InjectedFileViewProvider viewProvider) ||
            viewProvider.isDisposed() || fileWindow.getLanguage() != myLanguage || !fileWindow.getName().equals(fileName) ||
            window.getDelegate() != myHostDocument || !window.hasSameLineMetadata(candidateWindow)) {
          continue;
        }
        List<PsiFile> cachedFiles = ((AbstractFileViewProvider)viewProvider).getCachedPsiFiles();
        PsiFile injectedFile = ContainerUtil.find(cachedFiles, file -> file.textMatches(candidateWindow.getText()) &&
          StringUtil.equals(decodedChars, InjectedLanguageUtilBase.getUnescapedText(file, null, null)));
        if (injectedFile == null) continue;
        VirtualFileWindowImpl candidateFile =
          new VirtualFileWindowImpl(fileName, myHostVirtualFile, candidateWindow, myLanguage, decodedChars);
        InjectedFileViewProvider candidateProvider = createInjectedFileViewProvider(myLanguage, forcedLanguage, candidateFile, myProject);
        Language language = candidateProvider.getBaseLanguage();
        if (viewProvider.getBaseLanguage() != language || !viewProvider.getLanguages().equals(candidateProvider.getLanguages()) ||
            fileWindow.getFileType() != candidateFile.getFileType()) {
          continue;
        }
        ASTNode[] parsedNodes = ContainerUtil.exists(cachedFiles, file -> file != injectedFile && !file.textMatches(injectedFile))
                                ? parseFile(forcedLanguage, candidateWindow, decodedChars, fileName)
                                : ASTNode.EMPTY_ARRAY;
        synchronized (InjectedLanguageManagerImpl.ourInjectionPsiLock) {
          installed = cacheEverything(place, window, viewProvider, injectedFile);
          window.clearCachedText();
          for (ASTNode node : parsedNodes) {
            PsiFile parsedFile = (PsiFile)node.getPsi();
            PsiFile cachedFile = ContainerUtil.find(cachedFiles, file -> file.getLanguage() == parsedFile.getLanguage());
            if (cachedFile != null && cachedFile != injectedFile) {
              mergePsi(cachedFile, cachedFile.getNode(), parsedFile, node);
            }
          }
          for (PsiFile file : cachedFiles) {
            applyUserData(file);
          }
          addFileToResults(Objects.requireNonNull(((AbstractFileViewProvider)viewProvider).getCachedPsi(viewProvider.getBaseLanguage())));
        }
        return true;
      }
      return refreshing;
    }
    finally {
      if (refreshing && !installed) place.dispose();
    }
  }

  private void applyUserData(@NotNull PsiFile file) {
    for (var customizer : INJECTED_FILE_CUSTOMIZERS.allForLanguageOrAny(file.getLanguage())) {
      customizer.customize(file);
    }
    if (myUserData == null) return;
    //noinspection rawtypes
    for (Map.Entry<Key, Object> userData : myUserData.entrySet()) {
      //noinspection unchecked
      file.putUserData(userData.getKey(), userData.getValue());
    }
  }

  @SuppressWarnings({"deprecation", "removal"})
  private static @NotNull PsiFile createOrMergeInjectedFile(@NotNull PsiFile hostPsiFile,
                                                            @NotNull PsiDocumentManagerEx documentManager,
                                                            @NotNull Place place,
                                                            @NotNull DocumentWindowImpl documentWindow,
                                                            @NotNull PsiFile injectedPsiFile,
                                                            @NotNull InjectedFileViewProvider injectedViewProvider) {
    cacheEverything(place, documentWindow, injectedViewProvider, injectedPsiFile);

    VirtualFile virtualFile = FileDocumentManager.getInstance().getFile(documentWindow);
    PsiFile cachedPsiFile = ((PsiManagerEx)injectedPsiFile.getManager()).getFileManager().findCachedViewProvider(virtualFile)
      .getPsi(injectedPsiFile.getLanguage());
    assert cachedPsiFile == injectedPsiFile : "Cached psi :" + cachedPsiFile + " instead of " + injectedPsiFile;

    assert place.isValid();
    assert injectedViewProvider.isValid();

    PsiFile newFile = registerDocument(documentWindow, injectedPsiFile, place, hostPsiFile, documentManager);
    boolean mergeHappened = newFile != injectedPsiFile;
    Place mergedPlace = place;
    if (mergeHappened) {
      InjectedLanguageUtilBase.clearCaches(injectedPsiFile.getProject(), documentWindow);
      injectedPsiFile = newFile;
      injectedViewProvider = (InjectedFileViewProvider)injectedPsiFile.getViewProvider();
      documentWindow = injectedViewProvider.getDocument();
      boolean shredsReused = !cacheEverything(place, documentWindow, injectedViewProvider, injectedPsiFile);
      if (shredsReused) {
        place.dispose();
        mergedPlace = documentWindow.getShreds();
      }
    }

    assert injectedPsiFile.isValid();
    assert mergedPlace.isValid();
    assert injectedViewProvider.isValid();
    return injectedPsiFile;
  }

  private static class PatchException extends Exception {
    PatchException(String message) {
      super(message);
    }
  }

  private static void patchLeaves(@NotNull List<? extends PlaceInfo> placeInfos,
                                  @NotNull InjectedFileViewProvider viewProvider,
                                  @NotNull ASTNode parsedNode,
                                  @NotNull CharSequence documentText) throws PatchException {
    Runnable patch = () -> {
      LeafPatcher patcher = new LeafPatcher(parsedNode, placeInfos, parsedNode.getTextLength());
      patcher.patch(parsedNode, placeInfos);
    };
    if (viewProvider instanceof SingleRootInjectedFileViewProvider single) {
      single.doNotInterruptMeWhileImPatchingLeaves(patch);
    }
    else if (viewProvider instanceof MultipleRootsInjectedFileViewProvider multi) {
      multi.doNotInterruptMeWhileImPatchingLeaves(patch);
    }
    if (!((FileElement)parsedNode).textMatches(documentText)) {
      throw new PatchException("After patch: doc:\n'" + documentText + "'\n---PSI:\n'" + parsedNode.getText());
    }
  }

  void injectReference(@NotNull Language language,
                       @NotNull String prefix,
                       @NotNull String suffix,
                       @NotNull PsiLanguageInjectionHost host,
                       @NotNull TextRange rangeInsideHost) {
    ParserDefinition parser = LanguageParserDefinitions.INSTANCE.forLanguage(language);
    if (parser != null) {
      throw new IllegalArgumentException(
        "Language " + language + " being injected as reference must not have ParserDefinition and yet - " + parser);
    }
    ReferenceInjector injector = ReferenceInjector.findById(language.getID());
    if (injector == null) {
      throw new IllegalArgumentException("Language " + language + " being injected as reference must register reference injector");
    }
    placeInfos = new SmartList<>();

    if (!cleared) {
      clear();
      throw new IllegalStateException("Seems you haven't called doneInjecting()");
    }

    myLanguage = language;
    currentThread = Thread.currentThread();

    addPlace(prefix, suffix, host, rangeInsideHost);
    if (isRefreshingShreds(rangeInsideHost.shiftRight(host.getTextRange().getStartOffset()))) {
      if (resultFiles == null) resultFiles = new SmartList<>();
      clear();
      return;
    }
    StringBuilder decodedChars = new StringBuilder();
    ShredImpl shred = createShred(placeInfos.get(0), decodedChars, myHostPsiFile);
    Place place = new Place(List.of(shred));
    addReferenceToResults(Pair.create(injector, place));
    clear();
  }

  // returns true if shreds were set, false if old ones were reused
  @SuppressWarnings("removal")
  private static boolean cacheEverything(@NotNull Place place,
                                         @NotNull DocumentWindowImpl documentWindow,
                                         @NotNull InjectedFileViewProvider viewProvider,
                                         @NotNull PsiFile psiFile) {
    FileDocumentManagerBase.registerDocument(documentWindow, viewProvider.getVirtualFile());

    DebugUtil.performPsiModification("MultiHostRegistrar cacheEverything", () -> viewProvider.forceCachedPsi(psiFile));

    keepTreeFromChameleoningBack(psiFile);

    boolean installed = viewProvider.setShreds(place);
    SmartPsiElementPointer<PsiLanguageInjectionHost> pointer = viewProvider.getShreds().getHostPointer();
    for (PsiFile file : ((AbstractFileViewProvider)viewProvider).getCachedPsiFiles()) {
      file.putUserData(FileContextUtil.INJECTED_IN_ELEMENT, pointer);
    }
    return installed;
  }


  private static @NonNls String exceptionContext(@NonNls @NotNull String msg,
                                                 @NotNull Language language,
                                                 @NotNull PsiFile hostPsiFile,
                                                 @NotNull VirtualFile hostVirtualFile,
                                                 @NotNull DocumentEx hostDocument,
                                                 @NotNull List<PlaceInfo> placeInfos,
                                                 @NotNull PsiDocumentManager documentManager) {
    return msg + ".\n" +
           "OK let's see. Host file: " + hostPsiFile + " in '" + hostVirtualFile.getPresentableUrl() +
           "' (" + hostPsiFile.getLanguage()+") " + (documentManager.isUncommited(hostDocument) ? " (uncommitted)" : "") + "\n" +
           "Was injected " + language + " at ranges: " + placeInfos;
  }

  private static final Key<ASTNode> TREE_HARD_REF = Key.create("TREE_HARD_REF");

  private static @NotNull ASTNode keepTreeFromChameleoningBack(@NotNull PsiFile psiFile) {
    // need to keep tree reachable to avoid being garbage-collected (via WeakReference in PsiFileImpl)
    // and then being reparsed from wrong (escaped) document content
    ASTNode node = psiFile.getNode();
    // expand chameleons
    ASTNode child = node.getFirstChildNode();

    assert !TreeUtil.isCollapsedChameleon(node)
      : "Chameleon " + node + " is collapsed; file: " + psiFile + "; language: " + psiFile.getLanguage();
    psiFile.putUserData(TREE_HARD_REF, node);

    // just to use child variable
    Reference.reachabilityFence(child);
    return node;
  }

  private static void assertEverythingIsAllright(@NotNull PsiDocumentManagerEx documentManager,
                                                 @NotNull DocumentWindowImpl documentWindow,
                                                 @NotNull PsiFile psiFile) {
    InjectedFileViewProvider injectedFileViewProvider = (InjectedFileViewProvider)psiFile.getViewProvider();
    assert injectedFileViewProvider.isValid() : "Invalid view provider: " + injectedFileViewProvider;
    DocumentEx frozenWindow = documentManager.getLastCommittedDocument(documentWindow);
    assert psiFile.textMatches(frozenWindow.getText()) : "Document window text mismatch";
    assert injectedFileViewProvider.getDocument() == documentWindow : "Provider document mismatch";
    assert documentManager.getCachedDocument(psiFile) == documentWindow : "Cached document mismatch";
    assert Comparing.equal(psiFile.getVirtualFile(), injectedFileViewProvider.getVirtualFile()) :
      "Virtual file mismatch: " + psiFile.getVirtualFile() + "; " + injectedFileViewProvider.getVirtualFile();
    PsiDocumentManagerBase.checkConsistency(psiFile, frozenWindow);
  }

  @ApiStatus.Internal
  public void addToResults(@NotNull InjectionResult result) {
    if (result.files != null) {
      for (PsiFile file : result.files) {
        addFileToResults(file);
      }
    }
    if (result.references != null) {
      for (Pair<ReferenceInjector, Place> pair : result.references) {
        addReferenceToResults(pair);
      }
    }
  }

  private void addFileToResults(@NotNull PsiFile psiFile) {
    if (resultFiles == null) {
      resultFiles = new SmartList<>();
    }
    resultFiles.add(psiFile);
  }

  private void addReferenceToResults(@NotNull Pair<ReferenceInjector, Place> pair) {
    if (resultReferences == null) {
      resultReferences = new SmartList<>();
    }
    resultReferences.add(pair);
  }


  // under InjectedLanguageManagerImpl.ourInjectionPsiLock
  @SuppressWarnings({"deprecation", "removal"})
  private static @NotNull PsiFile registerDocument(@NotNull DocumentWindowImpl newDocumentWindow,
                                                   @NotNull PsiFile newInjectedPsi,
                                                   @NotNull Place shreds,
                                                   @NotNull PsiFile hostPsiFile,
                                                   @NotNull PsiDocumentManager documentManager) {
    List<DocumentWindow> injected = InjectedLanguageUtilBase.getCachedInjectedDocuments(hostPsiFile);
    Segment[] newHostRanges = newDocumentWindow.getHostRanges();

    for (int i = injected.size() - 1; i >= 0; i--) {
      DocumentWindowImpl oldDocument = (DocumentWindowImpl)injected.get(i);
      if (!mayOverlap(oldDocument, newHostRanges)) continue;
      PsiFileImpl oldFile = (PsiFileImpl)documentManager.getCachedPsiFile(oldDocument);
      if (oldFile == null ||
          !oldFile.isValid() ||
          !(oldFile.getViewProvider() instanceof InjectedFileViewProvider injectedProvider) ||
          injectedProvider.isDisposed()
      ) {
        injected.remove(i);
        Disposer.dispose(oldDocument);
        continue;
      }

      ASTNode newInjectedNode = newInjectedPsi.getNode();
      ASTNode oldFileNode = oldFile.getNode();
      assert newInjectedNode != null : "New node is null";
      VirtualFileWindowImpl virtualFile = (VirtualFileWindowImpl)newInjectedPsi.getVirtualFile();
      if (oldDocument.areRangesEqual(newDocumentWindow) ||
          canReuseInjectedFile(oldFile, newDocumentWindow, virtualFile.getLanguage(), virtualFile.getName()) &&
          oldFile.textMatches(newInjectedPsi)) {
        if (oldFile.getFileType() != newInjectedPsi.getFileType() || oldFile.getLanguage() != newInjectedPsi.getLanguage()) {
          injected.remove(i);
          InjectedLanguageUtilBase.addReplacedInjectedDocument(hostPsiFile, oldDocument, oldFile);
          continue;
        }
        oldFile.putUserData(FileContextUtil.INJECTED_IN_ELEMENT, newInjectedPsi.getUserData(FileContextUtil.INJECTED_IN_ELEMENT));

        assert shreds.isValid();
        mergePsi(oldFile, oldFileNode, newInjectedPsi, newInjectedNode);
        assert shreds.isValid();

        return oldFile;
      }
      else if (intersect(oldDocument, newDocumentWindow)) {
        injected.remove(i); // injected fragments should not overlap. In the End, there can be only one.
        InjectedLanguageUtilBase.addReplacedInjectedDocument(hostPsiFile, oldDocument, oldFile);
      }
    }
    injected.add(newDocumentWindow);

    return newInjectedPsi;
  }

  /**
   * Whether a shred of {@code oldDocument} has the same host range as, or intersects, one of {@code newHostRanges}, as
   * {@link DocumentWindowImpl#areRangesEqual} and {@link #intersect} need. True for a shred without a host range: the window is invalid.
   */
  private static boolean mayOverlap(@NotNull DocumentWindowImpl oldDocument, Segment @NotNull [] newHostRanges) {
    for (PsiLanguageInjectionHost.Shred shred : oldDocument.getShreds()) {
      Segment oldRange = shred.getHostRangeMarker();
      if (oldRange == null) return true;
      for (Segment newRange : newHostRanges) {
        if (TextRange.areSegmentsEqual(oldRange, newRange) || overlap(oldRange, newRange)) {
          return true;
        }
      }
    }
    return false;
  }

  private static void mergePsi(@NotNull PsiFile oldFile,
                               @NotNull ASTNode oldFileNode,
                               @NotNull PsiFile injectedPsi,
                               @NotNull ASTNode injectedNode) {
    if (!oldFile.textMatches(injectedPsi)) {
      InjectedFileViewProvider oldViewProvider = (InjectedFileViewProvider)oldFile.getViewProvider();
      oldViewProvider.performNonPhysically(() -> DebugUtil.performPsiModification("injected tree diff", () -> {
        InternalPsiVersioning.runModificationOfVersionedPsi(() -> {
          DiffLog diffLog = BlockSupportImpl.mergeTrees((PsiFileImpl)oldFile, oldFileNode, injectedNode, new DaemonProgressIndicator(),
                                                        oldFileNode.getText());
          diffLog.doActualPsiChange(oldFile);
          return null;
        });
      }));
    }
  }

  /**
   * {@code language} was injected in {@code hostPsiFile} (located in {@code hostVirtualFile})
   * and corresponding injected {@code oldInjectedPsi} (along with {@code oldDocumentWindow} and {@code oldInjectedVirtualFile}) were created.
   * Then the user came along and changed the host document in {@code hostVirtualFile}.
   * Document commit started and produced PSI diff {@code oldRoot} -> {@code newRoot} in the host PSI.
   * <p>
   * Now we try to produce similar diff for the injected fragment PSI.
   * To do that, we:
   * <pre>
   * - calculate where injected shreds from oldRoot will be located in the newRoot
   *   -- get old range markers for shreds
   *   -- calculate new ranges by applying doc changes in {@link SelfElementInfo#calcActualRangeAfterDocumentEvents(PsiFile, Document, Segment, boolean)}
   *      (have to do all that manually because smart pointers are not yet updated)
   * - find similar PsiLanguageInjectionHost in the {@code newRoot} at these ranges
   *   (since newRoot is a non-physical copy of hostPsiFile with PSI diff applied, we have to do that semi-manually too)
   *   (if the host contains oldRoot, for example a leaf of a string literal, take a copy of the host with newRoot in place of oldRoot)
   * - create fake injection using this new injection host (along with characters decoding/leaf patching)
   *   (see call to {@link #parseFile(Language, Language, DocumentWindowImpl, VirtualFile, DocumentEx, PsiFile, Project, CharSequence, List, StringBuilder, String, PsiDocumentManagerBase)} )
   * - feed two injections, the old and the new created fake to the standard tree diff
   *   (see call to {@link BlockSupportImpl#mergeTrees(PsiFileImpl, ASTNode, ASTNode, ProgressIndicator, CharSequence)} )
   * - return continuation which performs actual PSI replace, just like {@link com.intellij.psi.impl.DocumentCommitThreadKt#doCommit}
   * does
   *   {@code null} means we failed to reparse and will have to kill the injection.
   * </pre>
   */
  static BooleanRunnable reparse(@NotNull Language language,
                                 @NotNull DocumentWindowImpl oldDocumentWindow,
                                 @NotNull PsiFile oldInjectedPsi,
                                 @NotNull VirtualFileWindow oldInjectedVirtualFile,
                                 @NotNull VirtualFile hostVirtualFile,
                                 @NotNull PsiFile hostPsiFile,
                                 @NotNull DocumentEx hostDocument,
                                 @NotNull ProgressIndicator indicator,
                                 @NotNull ASTNode oldRoot,
                                 @NotNull ASTNode newRoot,
                                 @NotNull PsiDocumentManager documentManager) {
    Project project = hostPsiFile.getProject();
    String newText = oldDocumentWindow.getText();
    FileASTNode oldNode = oldInjectedPsi.getNode();
    InjectedFileViewProvider oldInjectedPsiViewProvider = (InjectedFileViewProvider)oldInjectedPsi.getViewProvider();
    String oldPsiText = oldNode.getText();
    if (newText.equals(oldPsiText)) return () -> true;
    if (oldDocumentWindow.isOneLine() && newText.contains("\n") != oldPsiText.contains("\n")) {
      // one-lineness changed, e.g. when enter pressed in the middle of a string literal
      return null;
    }
    Place oldPlace = oldDocumentWindow.getShreds();
    // can be different from newText if decode fails in the middle and we'll have to shrink the document
    StringBuilder newDocumentText = new StringBuilder(newText.length());
    // we need escaper, but it only works with committed PSI,
    // so we get the committed (but not yet applied) PSI from the commit-document-in-the-background process
    // and find the corresponding injection host there
    // and create literal escaper from that new (dummy) psi
    List<PlaceInfo> placeInfos = new SmartList<>();
    StringBuilder chars = new StringBuilder();
    PsiElement oldRootPsi = oldRoot.getPsi();
    // consecutive shreds of one host share one copy of the host
    PsiLanguageInjectionHost previousOldHost = null;
    PsiLanguageInjectionHost previousHostCopy = null;
    for (PsiLanguageInjectionHost.Shred shred : oldPlace) {
      PsiLanguageInjectionHost oldHost = shred.getHost();
      if (oldHost == null) {
        return null;
      }
      PsiLanguageInjectionHost newDummyInjectionHost;
      TextRange newInjectionHostRange;
      if (oldRootPsi != null && PsiTreeUtil.isAncestor(oldHost, oldRootPsi, true)) {
        // The copy replaces the whole oldRoot, but the new root of a range reparse holds only the new children of its range.
        if (!BlockSupportImpl.getReplacedOldRange(oldRoot, newRoot).equals(oldRoot.getTextRange())) {
          return null;
        }
        newDummyInjectionHost =
          oldHost == previousOldHost ? previousHostCopy : copyHostWithNewRoot(oldHost, oldRootPsi, newRoot);
        if (newDummyInjectionHost == null) {
          return null;
        }
        previousOldHost = oldHost;
        previousHostCopy = newDummyInjectionHost;
        newInjectionHostRange = TextRange.from(oldHost.getTextRange().getStartOffset(), newDummyInjectionHost.getTextLength());
      }
      else {
        SmartPsiElementPointer<PsiLanguageInjectionHost> hostPointer = ((ShredImpl)shred).getSmartPointer();
        Segment hostPsiRange = hostPointer.getPsiRange();
        Segment hostRangeAfterEvents =
          SelfElementInfo.calcActualRangeAfterDocumentEvents(hostPsiFile, hostDocument, hostPsiRange, true);
        if (hostRangeAfterEvents == null) {
          return null;
        }
        Pair<PsiLanguageInjectionHost, TextRange> newHost =
          findNewInjectionHost(hostPsiFile, oldRoot, newRoot, oldHost, hostRangeAfterEvents);
        if (newHost == null) {
          return null;
        }
        newDummyInjectionHost = newHost.first;
        newInjectionHostRange = newHost.second;
      }
      Segment hostInjectionRange = shred.getHostRangeMarker(); // in the new document
      if (hostInjectionRange == null) {
        return null;
      }
      if (hostInjectionRange.getStartOffset() < newInjectionHostRange.getStartOffset()) {
        // Injection range is before host element start — inconsistent state after document change.
        // Return null to recreate the injection from scratch.
        return null;
      }
      TextRange rangeInsideHost = TextRange.create(hostInjectionRange).shiftLeft(newInjectionHostRange.getStartOffset());

      PlaceInfo info = new PlaceInfo(shred.getPrefix(), shred.getSuffix(), newDummyInjectionHost, rangeInsideHost,
                                     hostText(newDummyInjectionHost, placeInfos));
      placeInfos.add(info);
      info.setNewInjectionHostRange(newInjectionHostRange);

      decode(info, chars);

      // pass the old pointers because their offsets will be adjusted automatically (SmartPsiElementPointer does that)
      TextRange rangeInHostElementPSI = info.getRangeInHostElement();

      newDocumentText.append(shred.getPrefix());
      newDocumentText.append(info.getHostText(), rangeInHostElementPSI.getStartOffset(), rangeInHostElementPSI.getEndOffset());
      newDocumentText.append(shred.getSuffix());
    }
    // newDocumentText can be shorter if decode failed
    //assert newText.equals(newDocumentText.toString()) : "-\n"+newText+"\n--\n"+newDocumentText+"\n---\n";

    assert documentManager.isUncommited(hostDocument);
    String fileName = ((VirtualFileWindowImpl)oldInjectedVirtualFile).getName();
    ASTNode[] parsedNodes = PsiVersioningService.createVersionedPsiElements(oldNode, () -> parseFile(language, language, oldDocumentWindow,
                                                                                                     hostVirtualFile, hostDocument, hostPsiFile, project, newDocumentText, placeInfos, chars,
                                                                                                     fileName, documentManager));
    AbstractFileViewProvider oldProvider = (AbstractFileViewProvider)oldInjectedPsiViewProvider;
    if (oldProvider.getCachedPsiFiles().size() != parsedNodes.length) return null;
    PsiFile[] oldFiles = new PsiFile[parsedNodes.length];
    for (int i = 0; i < parsedNodes.length; i++) {
      // The order of the parsed roots and the order of the cached roots can differ, so pair the roots by language.
      oldFiles[i] = oldProvider.getCachedPsi(parsedNodes[i].getPsi().getLanguage());
      if (oldFiles[i] == null) return null;
    }
    synchronized (InjectedLanguageManagerImpl.ourInjectionPsiLock) {
      DiffLog[] diffLogs = new DiffLog[parsedNodes.length];
      for (int i = 0; i < parsedNodes.length; i++) {
        ASTNode parsedNode = parsedNodes[i];
        PsiFile oldFile = oldFiles[i];
        diffLogs[i] = BlockSupportImpl.mergeTrees((PsiFileImpl)oldFile, oldFile.getNode(), parsedNode, indicator, oldPsiText);
      }

      return () -> {
        oldInjectedPsiViewProvider.performNonPhysically(
          () ->
            DebugUtil.performPsiModification("injected tree diff", () -> {
              for (int i = 0; i < diffLogs.length; i++) {
                DiffLog diffLog = diffLogs[i];
                diffLog.doActualPsiChange(oldFiles[i]);

                // create new shreds after commit is complete because otherwise the range markers will be changed in MarkerCache.updateMarkers
                List<ShredImpl> newShreds =
                  ContainerUtil.map(ContainerUtil.zip(oldPlace, placeInfos), pair -> {
                    PsiLanguageInjectionHost.Shred shred = pair.getFirst();
                    PlaceInfo info = pair.getSecond();
                    TextRange rangeInDecodedPSI = info.getRangeInDecodedPSI();
                    TextRange rangeInHostElementPSI = info.getRangeInHostElement();
                    // now find the injection host in the newly committed file
                    FileASTNode root = hostPsiFile.getNode();
                    Pair<PsiLanguageInjectionHost, TextRange> found =
                      findNewInjectionHost(hostPsiFile, root, root, info.getHost(), info.getNewInjectionHostRange());
                    PsiLanguageInjectionHost newHost = Pair.getFirst(found);
                    ShredImpl newShred =
                      ((ShredImpl)shred).withRange(rangeInDecodedPSI, rangeInHostElementPSI, newHost);
                    return newShred;
                  });
                Place newPlace = new Place(newShreds);
                cacheEverything(newPlace, oldDocumentWindow, oldInjectedPsiViewProvider,
                                oldFiles[i]);
                String docText = oldDocumentWindow.getText();
                assert docText.equals(newText) : "=\n" + docText + "\n==\n" + newDocumentText + "\n===\n";
              }
            })
        );
        return true;
      };
    }
  }

  @SuppressWarnings("removal")
  private static @NotNull InjectedFileViewProvider createInjectedFileViewProvider(@NotNull Language language,
                                                                                @Nullable Language forcedLanguage,
                                                                                @NotNull VirtualFileWindowImpl virtualFile,
                                                                                @NotNull Project project) {
    Language finalLanguage =
      forcedLanguage == null ? LanguageSubstitutors.getInstance().substituteLanguage(language, virtualFile, project) : forcedLanguage;
    return InjectedFileViewProvider.create(PsiManagerEx.getInstanceEx(project), virtualFile, virtualFile.getDocumentWindow(), finalLanguage);
  }

  private static ASTNode @NotNull [] parseFile(@NotNull Language language, @Nullable Language forcedLanguage,
                                               @NotNull DocumentWindowImpl documentWindow,
                                               @NotNull VirtualFile hostVirtualFile,
                                               @NotNull DocumentEx hostDocument, @NotNull PsiFile hostPsiFile,
                                               @NotNull Project project,
                                               @NotNull CharSequence documentText,
                                               @NotNull List<PlaceInfo> placeInfos,
                                               @NotNull StringBuilder decodedChars,
                                               @NotNull String fileName, @NotNull PsiDocumentManager documentManager) {
    VirtualFileWindowImpl virtualFile = new VirtualFileWindowImpl(fileName, hostVirtualFile, documentWindow, language, decodedChars);
    InjectedFileViewProvider viewProvider = createInjectedFileViewProvider(language, forcedLanguage, virtualFile, project);
    Language finalLanguage = viewProvider.getBaseLanguage();
    Set<Language> languages = viewProvider.getLanguages();
    ASTNode[] parsedNodes = new ASTNode[languages.size()];

    int i = 0;
    for (Language lang : languages) {
      ParserDefinition parserDefinition = LanguageParserDefinitions.INSTANCE.forLanguage(lang);
      assert parserDefinition != null : "Parser definition for language " + finalLanguage + " is null";
      PsiFileImpl psiFile = (PsiFileImpl)parserDefinition.createFile(viewProvider);
      if (viewProvider instanceof TemplateLanguageFileViewProvider template) {
        IElementType elementType = template.getContentElementType(lang);
        if (elementType != null) {
          psiFile.setContentElementType(elementType);
        }
      }
      ASTNode parsedNode = InternalPsiVersioning.runModificationOfVersionedPsi(() -> keepTreeFromChameleoningBack(psiFile));

      assert parsedNode instanceof FileElement : "Parsed to " + parsedNode + " instead of FileElement";

      assert ((FileElement)parsedNode).textMatches(decodedChars) : exceptionContext(
        "Before patch: doc:\n'" + documentText + "'\n---PSI:\n'" + parsedNode.getText() + "'\n---chars:\n'" +
        decodedChars + "'",
        finalLanguage, hostPsiFile, hostVirtualFile,
        hostDocument, placeInfos, documentManager);
      try {
        try {
          // todo: tricky to remove write modification
          InternalPsiVersioning.runModificationOfVersionedPsi(() -> {
            try {
              patchLeaves(placeInfos, viewProvider, parsedNode, documentText);
              return null;
            }
            catch (PatchException e) {
              throw new RuntimeException(e);
            }
          });
        } catch (RuntimeException e) {
          if (e.getCause() instanceof PatchException) {
            throw (PatchException)e.getCause();
          } else {
            throw e;
          }
        }
      }
      catch (PatchException e) {
        throw new RuntimeException(
          exceptionContext(e.getMessage() + "'\n---chars:\n'" + decodedChars + "'", finalLanguage, hostPsiFile, hostVirtualFile,
                           hostDocument, placeInfos,
                           documentManager), e);
      }
      parsedNodes[i++] = parsedNode;
    }

    return parsedNodes;
  }

  /**
   * Returns a copy of {@code oldHost} in which a copy of {@code newRoot} replaces {@code oldRoot}.
   * The copy has the new text of the host. The result is null if the copy has another structure.
   * The copy is a clone of the AST, so no copy handler runs and the physical host stays unchanged.
   */
  private static @Nullable PsiLanguageInjectionHost copyHostWithNewRoot(@NotNull PsiLanguageInjectionHost oldHost,
                                                                        @NotNull PsiElement oldRoot,
                                                                        @NotNull ASTNode newRoot) {
    return InternalPsiVersioning.runModificationOfVersionedPsi(() -> {
      TreeElement hostClone = (TreeElement)oldHost.getNode().clone();
      DummyHolderFactory.createHolder(oldHost.getManager(), hostClone, oldHost.getParent(), null);
      if (!(hostClone.getPsi() instanceof PsiLanguageInjectionHost copyHost)) return null;
      PsiElement rootInCopy = PsiTreeUtil.findSameElementInCopy(oldRoot, oldHost, copyHost);
      if (rootInCopy == null || !(rootInCopy.getNode() instanceof TreeElement oldCopy)) return null;
      TreeElement newCopy = (TreeElement)newRoot.clone();
      DebugUtil.performPsiModification("injection host copy", () -> oldCopy.rawReplaceWithList(newCopy));
      return copyHost;
    });
  }

  /**
   * Finds the host at {@code newInjectionHostRange} in {@code hostPsiFile} with {@code newRoot} in place of {@code oldRoot}.
   * {@code newInjectionHostRange} is in the new document.
   * Returns the host and its range in the new document, or null if no such host exists.
   * A host left or right of {@code oldRoot} is in {@code hostPsiFile}, and a host inside the change is in {@code newRoot}.
   */
  private static @Nullable Pair<PsiLanguageInjectionHost, TextRange> findNewInjectionHost(@NotNull PsiFile hostPsiFile,
                                                                                         @NotNull ASTNode oldRoot,
                                                                                         @NotNull ASTNode newRoot,
                                                                                         @NotNull PsiLanguageInjectionHost oldInjectionHost,
                                                                                         @NotNull Segment newInjectionHostRange) {
    // A range reparse replaces only a part of oldRoot.
    TextRange oldRootRange = BlockSupportImpl.getReplacedOldRange(oldRoot, newRoot);
    int lengthDelta = newRoot.getTextLength() - oldRootRange.getLength();
    PsiElement toLookIn;
    // the shift from the offsets in toLookIn to the offsets in the new document
    int shift;
    if (newInjectionHostRange.getEndOffset() <= oldRootRange.getStartOffset()) {
      // left of the change
      toLookIn = hostPsiFile;
      shift = 0;
    }
    else if (newInjectionHostRange.getStartOffset() >= oldRootRange.getStartOffset() + newRoot.getTextLength()) {
      // right of the change
      toLookIn = hostPsiFile;
      shift = lengthDelta;
    }
    else {
      // inside
      toLookIn = newRoot.getPsi();
      if (toLookIn instanceof PsiFile psiFile) {
        FileViewProvider viewProvider = psiFile.getViewProvider();
        toLookIn = ObjectUtils.notNull(viewProvider.getPsi(hostPsiFile.getLanguage()), viewProvider.getPsi(viewProvider.getBaseLanguage()));
      }
      shift = oldRootRange.getStartOffset();
    }
    try {
      Identikit.ByType kit = Identikit.fromPsi(oldInjectionHost, hostPsiFile.getLanguage());
      PsiElement host =
        kit.findInside(toLookIn, newInjectionHostRange.getStartOffset() - shift, newInjectionHostRange.getEndOffset() - shift);
      if (!(host instanceof PsiLanguageInjectionHost injectionHost)) return null;
      return Pair.create(injectionHost, host.getTextRange().shiftRight(shift));
    }
    // JavaParserDefinition.create() throws this.
    // DO not over-generalize this exception type to avoid swallowing meaningful exceptions
    catch (IllegalArgumentException e) {
      return null;
    }
  }

  @ApiStatus.Internal
  public static boolean intersect(DocumentWindowImpl doc1, DocumentWindowImpl doc2) {
    Segment[] hostRanges1 = doc1.getHostRanges();
    Segment[] hostRanges2 = doc2.getHostRanges();
    // DocumentWindowImpl.getHostRanges() may theoretically return non-sorted ranges
    for (Segment segment1 : hostRanges1) {
      for (Segment segment2 : hostRanges2) {
        if (overlap(segment1, segment2)) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * Whether two host ranges share a character, or an empty range lies at the same offset as, or strictly inside, the other range.
   * An insert at the offset of an empty range grows both range markers, so such ranges overlap too.
   */
  private static boolean overlap(@NotNull Segment range1, @NotNull Segment range2) {
    int start1 = range1.getStartOffset();
    int end1 = range1.getEndOffset();
    int start2 = range2.getStartOffset();
    int end2 = range2.getEndOffset();
    if (Math.max(start1, start2) < Math.min(end1, end2)) return true;
    if (start1 == end1 && start2 == end2) return start1 == start2;
    if (start1 == end1) return start2 < start1 && start1 < end2;
    if (start2 == end2) return start1 < start2 && start2 < end1;
    return false;
  }

  @Override
  public String toString() {
    return String.valueOf(resultFiles);
  }

  // performance: avoid context.getContainingFile()
  @NotNull
  @ApiStatus.Internal
  public PsiFile getHostPsiFile() {
    return myHostPsiFile;
  }
}
