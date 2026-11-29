// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.impl.modcommand;

import com.intellij.analysis.AnalysisBundle;
import com.intellij.codeInsight.template.Expression;
import com.intellij.codeInsight.template.RecalculatableResult;
import com.intellij.codeInsight.template.Result;
import com.intellij.codeInsight.template.impl.ModCommandAwareTemplateOptionalProcessor;
import com.intellij.codeInsight.template.impl.TemplateImpl;
import com.intellij.codeInsight.template.impl.TemplateOptionalProcessor;
import com.intellij.injected.editor.DocumentWindow;
import com.intellij.injected.editor.InjectionEditService;
import com.intellij.lang.Language;
import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.FutureVirtualFile;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandService;
import com.intellij.modcommand.ModCreateFile;
import com.intellij.modcommand.ModDeleteFile;
import com.intellij.modcommand.ModHighlight;
import com.intellij.modcommand.ModLaunchEditorAction;
import com.intellij.modcommand.ModNavigate;
import com.intellij.modcommand.ModNothing;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcommand.ModRegisterTabOut;
import com.intellij.modcommand.ModShowConflicts;
import com.intellij.modcommand.ModShowConflicts.Conflict;
import com.intellij.modcommand.ModStartRename;
import com.intellij.modcommand.ModStartTemplate;
import com.intellij.modcommand.ModTemplateBuilder;
import com.intellij.modcommand.ModUpdateFileText;
import com.intellij.modcommand.ModUpdateReferences;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.editor.colors.TextAttributesKey;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.Segment;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.PsiLanguageInjectionHost;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiNameIdentifierOwner;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.impl.file.PsiDirectoryFactory;
import com.intellij.psi.impl.file.PsiFileImplUtil;
import com.intellij.psi.impl.source.PostprocessReformattingAspect;
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.util.ObjectUtils;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.containers.JBTreeTraverser;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

import static com.intellij.modcommand.ModCommand.error;
import static com.intellij.modcommand.ModCommand.nop;
import static java.util.Objects.requireNonNull;

final class PsiUpdateImpl {
  private static final Key<PsiFile> ORIGINAL_FILE_FOR_INJECTION = Key.create("ORIGINAL_FILE_FOR_INJECTION");

  static @NotNull ModCommand psiUpdate(@NotNull ActionContext context,
                                       boolean deleteSelection,
                                       @NotNull Consumer<@NotNull ModPsiUpdater> updater) {
    var runnable = new Runnable() {
      private ModPsiUpdaterImpl myUpdater;

      @Override
      public void run() {
        myUpdater = new ModPsiUpdaterImpl(context, deleteSelection);
        updater.accept(myUpdater);
      }

      void dispose() {
        if (myUpdater != null) {
          Disposer.dispose(myUpdater);
        }
      }
    };
    try {
      PostprocessReformattingAspect.getInstance(context.project()).postponeFormattingInside(runnable);
      return runnable.myUpdater.getCommand();
    }
    finally {
      runnable.dispose();
    }
  }

  private static class FileTracker implements DocumentListener, Disposable {
    private final @Nullable PsiLanguageInjectionHost myInjectionHost;
    private final @NotNull PsiFile myTargetFile;
    private final @NotNull Document myPositionDocument;
    private final @NotNull List<ModUpdateFileText.Fragment> myFragments = new ArrayList<>();
    private final @NotNull Document myDocument;
    private final @NotNull String myOrigText;
    private final @NotNull PsiFile myOrigFile;
    private final @NotNull PsiFile myCopyFile;
    private final @NotNull PsiDocumentManager myManager;
    private boolean myDeleted;
    private boolean myGuardModification;

    FileTracker(@NotNull PsiFile origFile, @NotNull Map<PsiFile, FileTracker> changedFiles, @Nullable TextRange selectionToDelete) {
      Project project = origFile.getProject();
      FileCopy copy = isAddedFile(origFile) ? new FileCopy(origFile, false) : copyFile(project, origFile, selectionToDelete);
      if (copy.withoutSelection()) {
        selectionToDelete = null;
      }
      myCopyFile = copy.file();
      PsiFileImplUtil.setNonPhysicalFileDeleteHandler(myCopyFile, _ -> myDeleted = true);
      assert !myCopyFile.getViewProvider().supportsSendingPsiEvents() : "Event system for " + myCopyFile.getName();
      myManager = PsiDocumentManager.getInstance(project);
      myDocument = myCopyFile.getFileDocument();
      InjectedLanguageManager injectionManager = InjectedLanguageManager.getInstance(project);
      boolean injected = injectionManager.isInjectedFragment(origFile);
      if (injected) {
        PsiLanguageInjectionHost host = requireNonNull(injectionManager.getInjectionHost(origFile));
        myInjectionHost = host;
        PsiFile hostFile = host.getContainingFile();
        FileTracker hostTracker = changedFiles.get(hostFile);
        PsiFile hostFileCopy = hostTracker != null ? hostTracker.myTargetFile : createCopyOfPsiFile(hostFile);
        PsiFile injectedFileCopy = getInjectedFileCopy(hostCopy(host, hostFileCopy), origFile.getLanguage());
        Disposable disposable = ApplicationManager.getApplication().getService(InjectionEditService.class)
          .synchronizeWithFragment(injectedFileCopy, myDocument);
        myDocument.addDocumentListener(new DocumentListener() {
          @Override
          public void beforeDocumentChange(@NotNull DocumentEvent event) {
            RangeMarker guard = myDocument.getRangeGuard(event.getOffset(), event.getOffset() + event.getOldLength());
            if (guard != null) {
              myGuardModification = true;
            }
          }
        }, this);
        Disposer.register(this, disposable);
        if (selectionToDelete != null) {
          // The supplied selection is in host-document coordinates (ModPsiUpdaterImpl normalizes to them via
          // ActionContext#mapToHost); map it into the injected copy's coordinate space,
          // as myDocument is the copy of the injected file here.
          Document injectedDocument = origFile.getFileDocument();
          if (injectedDocument instanceof DocumentWindow window) {
            int start = injectionManager.mapInjectedOffsetToUnescaped(origFile, window.hostToInjected(selectionToDelete.getStartOffset()));
            int end = injectionManager.mapInjectedOffsetToUnescaped(origFile, window.hostToInjected(selectionToDelete.getEndOffset()));
            selectionToDelete = TextRange.create(start, end);
          }
        }
        myTargetFile = hostFileCopy;
        origFile = hostFile;
        myPositionDocument = hostFileCopy.getViewProvider().getDocument();
      }
      else {
        myInjectionHost = null;
        myTargetFile = myCopyFile;
        myPositionDocument = myDocument;
      }
      if (selectionToDelete != null) {
        myDocument.deleteString(selectionToDelete.getStartOffset(), selectionToDelete.getEndOffset());
        myManager.commitDocument(myDocument);
      }
      myPositionDocument.addDocumentListener(this, this);
      myOrigText = myTargetFile.getText();
      myOrigFile = origFile;
      PostprocessReformattingAspect.getInstance(project).forcePostprocessFormat(myCopyFile, this);
    }

    @Nullable PsiLanguageInjectionHost getHostCopy() {
      // Assume that PSI structure of target host file is the same during manipulations inside the injections
      return PsiTreeUtil.findSameElementInCopy(myInjectionHost, myTargetFile);
    }

    void unblock() {
      myManager.doPostponedOperationsAndUnblockDocument(myDocument);
    }

    ModCommand getUpdateCommand() {
      VirtualFile origVirtualFile = myOrigFile.getOriginalFile().getVirtualFile();
      if (origVirtualFile == null) return new ModNothing();
      if (myDeleted) {
        return new ModDeleteFile(origVirtualFile);
      }
      myManager.commitDocument(myDocument);
      unblock();
      String newText = myTargetFile.getFileDocument().getText();
      return myOrigText.equals(newText) ? new ModNothing() :
             new ModUpdateFileText(origVirtualFile, myOrigText, newText, myFragments);
    }

    private static boolean isAddedFile(@NotNull PsiFile file) {
      return file.getViewProvider().getVirtualFile() instanceof ChangedVirtualDirectory.AddedVirtualFile;
    }

    @Override
    public void documentChanged(@NotNull DocumentEvent event) {
      recordFragment(new ModUpdateFileText.Fragment(event.getOffset(), event.getOldLength(), event.getNewLength()));
    }

    private void recordFragment(@NotNull ModUpdateFileText.Fragment newFragment) {
      int insertionPoint = 0;
      int intersect = 0;
      for (int i = myFragments.size() - 1; i >= 0; i--) {
        ModUpdateFileText.Fragment fragment = myFragments.get(i);
        if (fragment.offset() > newFragment.offset() + newFragment.oldLength()) {
          myFragments.set(i, fragment.shift(newFragment.newLength() - newFragment.oldLength()));
        }
        else if (fragment.intersects(newFragment)) {
          intersect++;
        }
        else {
          insertionPoint = i + 1;
          break;
        }
      }
      List<ModUpdateFileText.Fragment> intersected = myFragments.subList(insertionPoint, insertionPoint + intersect);
      if (!intersected.isEmpty()) {
        ModUpdateFileText.Fragment first = intersected.getFirst();
        ModUpdateFileText.Fragment last = intersected.getLast();
        int diff = intersected.stream().mapToInt(f -> f.newLength() - f.oldLength()).sum();
        ModUpdateFileText.Fragment
          mergedFragment = new ModUpdateFileText.Fragment(first.offset(), last.offset() + last.newLength() - diff - first.offset(),
                                                          last.offset() + last.newLength() - first.offset());
        newFragment = mergedFragment.mergeWithNext(newFragment);
      }
      intersected.clear();
      intersected.add(newFragment);
    }

    @Override
    public void dispose() {
    }

    <E extends PsiElement> @NotNull E getCopy(@NotNull E orig) {
      if (myDeleted) {
        throw new IllegalStateException("The file was deleted.");
      }
      if (orig == this.myOrigFile) {
        @SuppressWarnings("unchecked") E file = (E)this.myCopyFile;
        return file;
      }
      if (!myFragments.isEmpty()) {
        throw new IllegalStateException("File is already modified. Elements to update must be requested before any modifications");
      }
      return PsiTreeUtil.findSameElementInCopy(orig, this.myCopyFile);
    }
  }

  /**
   * @return the copy of the host inside {@code hostFileCopy}, linked to the original host
   */
  private static @NotNull PsiLanguageInjectionHost hostCopy(@NotNull PsiLanguageInjectionHost host,
                                                            @NotNull PsiFile hostFileCopy) {
    PsiLanguageInjectionHost hostCopy = PsiTreeUtil.findSameElementInCopy(host, hostFileCopy);
    if (hostCopy.getCopyableUserData(InjectedLanguageUtil.FORCE_INJECTED_COPY_ELEMENT_KEY) == null) {
      hostCopy.putCopyableUserData(InjectedLanguageUtil.FORCE_INJECTED_COPY_ELEMENT_KEY, host);
    }
    return hostCopy;
  }

  private static @NotNull PsiFile getInjectedFileCopy(@NotNull PsiLanguageInjectionHost hostCopy,
                                                      @NotNull Language injectedLanguage) {
    InjectedLanguageManager injectionManager = InjectedLanguageManager.getInstance(hostCopy.getProject());
    var visitor = new PsiLanguageInjectionHost.InjectedPsiVisitor() {
      private final Language origLanguage = injectedLanguage;
      PsiFile injectedFileCopy = null;

      @Override
      public void visit(@NotNull PsiFile injectedPsi, @NotNull List<? extends PsiLanguageInjectionHost.Shred> places) {
        if (injectedPsi.getLanguage() == origLanguage) {
          injectedFileCopy = injectedPsi;
        }
      }
    };
    injectionManager.enumerate(hostCopy, visitor);
    return requireNonNull(visitor.injectedFileCopy);
  }

  private static @NotNull PsiFile copyFile(Project project, PsiFile origFile) {
    PsiFile file;
    var manager = InjectedLanguageManager.getInstance(project);
    boolean injectedFragment = manager.isInjectedFragment(origFile);
    if (!injectedFragment) {
      PsiElement navigationElement = origFile.getNavigationElement();
      if (navigationElement != origFile && navigationElement instanceof PsiFile psiFile) {
        file = createCopyOfPsiFile(psiFile);
      }
      else {
        file = createCopyOfPsiFile(origFile);
      }
    }
    else {
      file = PsiFileFactory.getInstance(project).createFileFromText(
        origFile.getName(), origFile.getLanguage(), manager.getUnescapedText(origFile),
        false, true, true, origFile.getVirtualFile());
      file.putUserData(ORIGINAL_FILE_FOR_INJECTION, origFile);
    }
    file.putUserData(PsiFileFactory.ORIGINAL_FILE, origFile);
    return file;
  }

  /** A copy of a file. With {@code withoutSelection}, a handler left the text of the selection out, and the copy is committed. */
  private record FileCopy(@NotNull PsiFile file, boolean withoutSelection) {
  }

  /**
   * @return the copy of {@code origFile} for the changes. With a selection to delete, each handler gets the file in the order
   * of the extension point: first for a copy without the selection, then for a plain copy. So the handler of a file is the same
   * with a selection and without one. An injected fragment and a file with another navigation element get the copy of
   * {@link #copyFile(Project, PsiFile)}, which copies another file for them.
   */
  private static @NotNull FileCopy copyFile(@NotNull Project project, @NotNull PsiFile origFile, @Nullable TextRange selectionToDelete) {
    if (selectionToDelete == null ||
        InjectedLanguageManager.getInstance(project).isInjectedFragment(origFile) || origFile.getNavigationElement() != origFile) {
      return new FileCopy(copyFile(project, origFile), false);
    }
    PsiFile copy = null;
    boolean withoutSelection = false;
    for (ModCommandService.ModCommandPsiCopyHandler handler : EP.getExtensionList()) {
      copy = handler.createCopyWithoutRange(origFile, selectionToDelete);
      withoutSelection = copy != null;
      if (copy == null) {
        copy = handler.createCopy(origFile);
      }
      if (copy != null) break;
    }
    if (copy == null) {
      copy = (PsiFile)origFile.copy();
    }
    copy.putUserData(PsiFileFactory.ORIGINAL_FILE, origFile);
    return new FileCopy(copy, withoutSelection);
  }

  private static final ExtensionPointName<ModCommandService.ModCommandPsiCopyHandler> EP =
    new ExtensionPointName<>("com.intellij.modCommandCopyHandler");

  private static PsiFile createCopyOfPsiFile(@NotNull PsiFile psiFile) {
    for (ModCommandService.ModCommandPsiCopyHandler handler : EP.getExtensionList()) {
      PsiFile copy = handler.createCopy(psiFile);
      if (copy != null) {
        return copy;
      }
    }
    return (PsiFile)psiFile.copy();
  }

  private static class ModPsiUpdaterImpl implements ModPsiUpdater, DocumentListener, Disposable {
    private final @NotNull ActionContext myActionContext;
    private @Nullable FileTracker myTracker;
    private final @NotNull Map<PsiFile, FileTracker> myChangedFiles = new LinkedHashMap<>();
    private final @NotNull Map<VirtualFile, ModPsiUpdaterImpl.ChangedDirectoryInfo> myChangedDirectories = new LinkedHashMap<>();
    private @Nullable VirtualFile myNavigationFile;
    private int myCaretOffset;
    private int myCaretVirtualEnd;
    private @NotNull TextRange mySelection;
    private final @NotNull List<@NotNull ModRegisterTabOut> myTabOutCommands = new ArrayList<>();
    private final boolean myDeleteSelection;
    private final List<ModHighlight.HighlightInfo> myHighlightInfos = new ArrayList<>();
    private final List<ModStartTemplate.TemplateField> myTemplateFields = new ArrayList<>();
    private final Map<String, Result> myTemplateValues = new HashMap<>();
    private final List<ModLaunchEditorAction> myLaunchEditorActions = new ArrayList<>();
    private @NotNull Function<? super @NotNull PsiFile, ? extends @NotNull ModCommand> myTemplateFinishFunction = _ -> nop();
    private @Nullable ModStartRename myRenameSymbol;
    private final List<ModUpdateReferences> myTrackedDeclarations = new ArrayList<>();
    private boolean myPositionUpdated = false;
    private @NlsContexts.Tooltip String myErrorMessage;
    private @NlsContexts.Tooltip String myInfoMessage;
    private final @NotNull Map<@NotNull PsiElement, ModShowConflicts.@NotNull Conflict> myConflictMap = new LinkedHashMap<>();
    private boolean myTemplateOptional = true;

    private record ChangedDirectoryInfo(@NotNull ChangedVirtualDirectory directory, @NotNull PsiDirectory psiDirectory) {
      static @NotNull ModPsiUpdaterImpl.ChangedDirectoryInfo create(@NotNull PsiDirectory directory) {
        VirtualFile origDirectory = directory.getVirtualFile();
        ChangedVirtualDirectory changedDirectory = new ChangedVirtualDirectory(origDirectory);
        return new ModPsiUpdaterImpl.ChangedDirectoryInfo(changedDirectory, PsiDirectoryFactory.getInstance(directory.getProject())
          .createDirectory(changedDirectory));
      }

      @NotNull Stream<ModCommand> createFileCommands(@NotNull Project project) {
        PsiManager manager = PsiManager.getInstance(project);
        PsiDocumentManager documentManager = PsiDocumentManager.getInstance(project);
        ChangedVirtualDirectory root = directory();
        Map<LightVirtualFile, VirtualFile> mapping = new HashMap<>();
        mapping.put(root, root.getOriginalFile());
        return JBTreeTraverser.<LightVirtualFile>from(
            vf -> vf instanceof ChangedVirtualDirectory dir ? dir.getAddedChildren().values() : List.of())
          .withRoot(root)
          .preOrderDfsTraversal()
          .toStream()
          .skip(1) // existing root
          .map(vf -> {
            if (vf.isDirectory()) {
              FutureVirtualFile file = new FutureVirtualFile(mapping.get(vf.getParent()), vf.getName(), null);
              mapping.put(vf, file);
              return new ModCreateFile(file, new ModCreateFile.Directory());
            }
            PsiFile psiFile = manager.findFile(vf);
            if (psiFile == null) return nop();
            Document document = psiFile.getViewProvider().getDocument();
            documentManager.commitDocument(document);
            documentManager.doPostponedOperationsAndUnblockDocument(document);
            return new ModCreateFile(new FutureVirtualFile(mapping.get(vf.getParent()), vf.getName(), vf.getFileType()),
                                     new ModCreateFile.Text(psiFile.getText()));
          });
      }
    }

    private ModPsiUpdaterImpl(@NotNull ActionContext actionContext, boolean deleteSelection) {
      myActionContext = actionContext;
      ActionContext hostContext = actionContext.mapToHost();
      myCaretOffset = myCaretVirtualEnd = hostContext.offset();
      mySelection = hostContext.selection();
      myDeleteSelection = deleteSelection;
    }

    private @NotNull FileTracker tracker() {
      return myTracker == null ? tracker(myActionContext.file()) : myTracker;
    }

    private @NotNull VirtualFile navigationFile() {
      if (myNavigationFile == null) {
        myNavigationFile = tracker().myOrigFile.getViewProvider().getVirtualFile();
      }
      return myNavigationFile;
    }

    @Override
    public @NotNull Project getProject() {
      return myActionContext.project();
    }

    @Override
    public @NotNull Document getDocument() {
      return tracker().myDocument;
    }

    @Override
    public @NotNull PsiFile getPsiFile() {
      return tracker().myCopyFile;
    }

    private @NotNull FileTracker tracker(@NotNull PsiFile file) {
      FileTracker result = myChangedFiles.computeIfAbsent(file, origFile -> {
        FileTracker tracker;
        if (myDeleteSelection && myActionContext.file() == file && mySelection.getLength() > 0) {
          tracker = new FileTracker(origFile, myChangedFiles, mySelection);
          myCaretOffset = myCaretVirtualEnd = mySelection.getStartOffset();
          mySelection = TextRange.from(myCaretOffset, 0);
        }
        else {
          tracker = new FileTracker(origFile, myChangedFiles, null);
        }
        Disposer.register(this, tracker);
        return tracker;
      });
      if (myTracker == null && myActionContext.file() == file) {
        myTracker = result;
        myTracker.myPositionDocument.addDocumentListener(this, this);
      }
      return result;
    }

    @Override
    public @NotNull PsiFile getOriginalFile(@NotNull PsiFile copyFile) throws IllegalArgumentException {
      Map.Entry<PsiFile, FileTracker> entry = ContainerUtil.find(myChangedFiles.entrySet(), e -> e.getValue().myCopyFile == copyFile);
      if (entry == null) {
        throw new IllegalArgumentException("Supplied file is not a writable copy tracked by this tracker: " + copyFile);
      }
      return entry.getKey();
    }

    @Override
    public <E extends PsiElement> E getWritable(E element) {
      if (element == null) return null;
      if (element instanceof PsiDirectory dir) {
        VirtualFile file = dir.getVirtualFile();
        if (file instanceof ChangedVirtualDirectory) return element;
        ChangedDirectoryInfo directory = myChangedDirectories.computeIfAbsent(file, _ -> ChangedDirectoryInfo.create(dir));
        @SuppressWarnings("unchecked") E result = (E)directory.psiDirectory;
        return result;
      }
      PsiFile file = element.getContainingFile();
      if (file.getViewProvider().getVirtualFile() instanceof ChangedVirtualDirectory.AddedVirtualFile) {
        return element;
      }
      PsiFile originalFile = ObjectUtils.coalesce(file.getUserData(ORIGINAL_FILE_FOR_INJECTION), file.getOriginalFile());
      if (originalFile != file) {
        FileTracker tracker = tracker(originalFile);
        if (tracker.myCopyFile == file) {
          return element;
        }
      }
      return tracker(file).getCopy(element);
    }

    @Override
    public void dispose() {
    }

    @Override
    public void select(@NotNull PsiElement element) {
      TextRange range = getRange(element);
      if (range != null) {
        select(range);
      }
    }

    private @Nullable TextRange getRange(@NotNull PsiElement element) {
      if (!element.isValid()) throw new IllegalArgumentException("Element " + element + " is not valid");
      if (myTracker == null || !PsiTreeUtil.isAncestor(myTracker.myCopyFile, element, false)) {
        PsiFile file = element.getContainingFile();
        SmartPsiElementPointer<PsiElement> newFilePointer = null;
        // allow navigating to the beginning of files
        if (file.getViewProvider().getVirtualFile() instanceof LightVirtualFile lvf &&
            lvf.getParent() instanceof ChangedVirtualDirectory cvd) {
          myNavigationFile = new FutureVirtualFile(resolveParentForFutureVirtualFile(cvd), lvf.getName(), lvf.getFileType());
          Document document = file.getFileDocument();
          newFilePointer = SmartPointerManager.createPointer(element);
          PsiDocumentManager manager = PsiDocumentManager.getInstance(getProject());
          manager.commitDocument(document);
          manager.doPostponedOperationsAndUnblockDocument(document);
        }
        else {
          myNavigationFile = file.getOriginalFile().getVirtualFile();
        }
        if (myTracker != null) {
          myTracker.myPositionDocument.removeDocumentListener(this);
        }
        myTracker = tracker(file.getOriginalFile());
        myTracker.myPositionDocument.addDocumentListener(this, this);
        if (newFilePointer == null) return element.getTextRange();
        Segment newFileRange = newFilePointer.getRange();
        if (newFileRange == null) return null;
        return TextRange.create(newFileRange);
      }
      SmartPsiElementPointer<PsiElement> pointer = SmartPointerManager.createPointer(element);
      myTracker.unblock();
      Segment range = pointer.getRange();
      if (range == null) return null;
      return TextRange.create(range);
    }

    /**
     * Finds the original file for a {@link ChangedVirtualDirectory}.
     * If the original file doesn't exist, wraps it into a {@link FutureVirtualFile} that has its parent resolved the same way recursively
     * until the existing original file is found.
     *
     * @param directory directory to resolve
     * @return virtual file representing a directory that can be used as a parent for {@link FutureVirtualFile}
     */
    private static @NotNull VirtualFile resolveParentForFutureVirtualFile(@NotNull ChangedVirtualDirectory directory) {
      VirtualFile original = directory.getOriginalFile();
      if (original != null) return original;
      VirtualFile parent = directory.getParent();
      VirtualFile resolvedParent = parent instanceof ChangedVirtualDirectory parentCvd
                                   ? resolveParentForFutureVirtualFile(parentCvd)
                                   : parent;
      return new FutureVirtualFile(resolvedParent, directory.getName(), null);
    }

    private static @NotNull TextRange templateRange(@NotNull TextRange elementRange, @Nullable TextRange rangeInElement) {
      if (rangeInElement == null) return elementRange;
      int start = rangeInElement.getStartOffset();

      int templateStartOffset = elementRange.getStartOffset() + start;
      return TextRange.from(templateStartOffset, rangeInElement.getLength());
    }

    @Override
    public void select(@NotNull TextRange range) {
      myPositionUpdated = true;
      range = mapRange(range);
      mySelection = range;
      myCaretOffset = range.getStartOffset();
      myCaretVirtualEnd = range.getEndOffset();
    }

    @Override
    public void highlight(@NotNull PsiElement element, @NotNull TextAttributesKey attributesKey) {
      TextRange range = getRange(element);
      if (range != null) {
        highlight(range, attributesKey);
      }
    }

    @Override
    public void highlight(@NotNull TextRange range, @NotNull TextAttributesKey attributesKey) {
      range = mapRange(range);
      myHighlightInfos.add(new ModHighlight.HighlightInfo(range, attributesKey, true));
    }

    @Override
    public @NotNull ModTemplateBuilder templateBuilder() {
      return new ModTemplateBuilder() {
        @Override
        public @NotNull ModTemplateBuilder field(@NotNull PsiElement element, @NotNull Expression expression) {
          return createField(element, null, expression, null);
        }

        @Override
        public @NotNull ModTemplateBuilder field(@NotNull PsiElement element, @NotNull String varName, @NotNull Expression expression) {
          return createField(element, varName, expression, null);
        }

        @Override
        public @NotNull ModTemplateBuilder field(@NotNull PsiElement element,
                                                 @NotNull TextRange rangeInElement,
                                                 @NotNull String varName,
                                                 @NotNull Expression expression) {
          return createField(element, varName, expression, rangeInElement);
        }

        private @NotNull ModTemplateBuilder createField(@NotNull PsiElement element, @Nullable String varName, @NotNull Expression expression,
                                                        @Nullable TextRange rangeInElement) {
          TextRange elementRange = getRange(element);
          if (elementRange == null) {
            throw new IllegalStateException("Unable to restore element for template");
          }
          TextRange rangeForTemplate = templateRange(elementRange, rangeInElement);
          TextRange range = mapRange(rangeForTemplate);
          TemplateImpl.DummyContext context = new TemplateImpl.DummyContext(rangeForTemplate, element, getPsiFile());
          Result result = varName == null
                          ? expression.calculateResult(context)
                          : myTemplateValues.computeIfAbsent(varName, _ -> expression.calculateResult(context));

          if (result != null) {
            FileTracker tracker = requireNonNull(myTracker); // guarded by getRange call
            String fieldValue = result.toString();
            int start = rangeForTemplate.getStartOffset();
            tracker.myDocument.replaceString(start, rangeForTemplate.getEndOffset(), fieldValue);
            if (result instanceof RecalculatableResult recalc) {
              // Mirror the interactive TemplateState path: shorten class references (and add imports) in the
              // just-inserted field, then recalculate type bindings. Otherwise, types end up fully qualified.
              RangeMarker marker = tracker.myDocument.createRangeMarker(start, start + fieldValue.length());
              try {
                range = mapRange(shortenAndRecalc(tracker, recalc, marker));
              }
              finally {
                marker.dispose();
              }
            }
            else {
              range = TextRange.from(range.getStartOffset(), fieldValue.length());
            }
          }
          else if (tracker().getHostCopy() != null && !rangeForTemplate.isEmpty()) {
            // Injection only. The variable has no value (result == null), yet its range is non-empty.
            // Root cause: in an injected fragment the reformat step (TemplateImpl.reformatTemplate) deletes
            // an empty segment's placeholder together with a formatter-added trailing space. An empty field has no
            // text, so collapse it to a zero-length caret stop at its start. Scoped to injections for now.
            range = TextRange.from(range.getStartOffset(), 0);
          }
          myTemplateFields.add(new ModStartTemplate.ExpressionField(range, varName, expression));
          return this;
        }

        @Override
        public @NotNull ModTemplateBuilder field(@NotNull PsiElement element,
                                                 @NotNull String varName,
                                                 @NotNull String dependantVariableName,
                                                 boolean alwaysStopAt) {
          TextRange elementRange = getRange(element);
          if (elementRange == null) {
            throw new IllegalStateException("Unable to restore element for template");
          }
          TextRange range = mapRange(elementRange);
          myTemplateFields.add(new ModStartTemplate.DependantVariableField(range, varName, dependantVariableName, alwaysStopAt));
          return this;
        }

        @Override
        public @NotNull ModTemplateBuilder field(@NotNull PsiElement element,
                                                 @NotNull TextRange rangeInElement,
                                                 @NotNull String varName,
                                                 @NotNull String dependantVariableName,
                                                 boolean alwaysStopAt) {
          TextRange elementRange = getRange(element);
          if (elementRange == null) {
            throw new IllegalStateException("Unable to restore element for template");
          }
          TextRange rangeForTemplate = templateRange(elementRange, rangeInElement);
          TextRange range = mapRange(rangeForTemplate);
          myTemplateFields.add(new ModStartTemplate.DependantVariableField(range, varName, dependantVariableName, alwaysStopAt));
          return this;
        }

        @Override
        public @NotNull ModTemplateBuilder field(@NotNull PsiElement element,
                                                 @NotNull TextRange rangeInElement,
                                                 @NotNull String varName,
                                                 @NotNull String dependantVariableName,
                                                 @Nullable String defaultValue) {
          TextRange elementRange = getRange(element);
          if (elementRange == null) {
            throw new IllegalStateException("Unable to restore element for template");
          }
          TextRange rangeForTemplate = templateRange(elementRange, rangeInElement);
          TextRange range = mapRange(rangeForTemplate);
          myTemplateFields.add(new ModStartTemplate.DependantVariableField(range, varName, dependantVariableName, false, defaultValue));
          return this;
        }

        @Override
        public @NotNull ModTemplateBuilder finishAt(int offset) {
          TextRange range = mapRange(TextRange.create(offset, offset));
          myTemplateFields.add(new ModStartTemplate.EndField(range));
          return this;
        }

        @Override
        public @NotNull ModTemplateBuilder required() {
          myTemplateOptional = false;
          return this;
        }

        @Override
        public @NotNull ModTemplateBuilder onTemplateFinished(@NotNull Function<? super @NotNull PsiFile, ? extends @NotNull ModCommand> templateFinishFunction) {
          if (myTemplateFields.isEmpty()) {
            throw new IllegalStateException("Template was not created");
          }
          myTemplateFinishFunction = templateFinishFunction;
          return this;
        }
      };
    }

    @Override
    public void moveCaretTo(int offset) {
      myPositionUpdated = true;
      offset = mapOffset(offset);
      myCaretOffset = myCaretVirtualEnd = offset;
      if (!mySelection.containsOffset(offset)) {
        mySelection = TextRange.create(offset, offset);
      }
    }

    @Override
    public void moveCaretTo(@NotNull PsiElement element) {
      TextRange range = getRange(element);
      if (range != null) {
        range = mapRange(range);
        myPositionUpdated = true;
        myCaretOffset = range.getStartOffset();
        myCaretVirtualEnd = range.getEndOffset();
        if (!mySelection.containsOffset(myCaretOffset)) {
          mySelection = TextRange.create(myCaretOffset, myCaretOffset);
        }
      }
    }

    @Override
    public void rename(@NotNull PsiNameIdentifierOwner element, @NotNull List<@NotNull String> suggestedNames) {
      rename(element, element.getNameIdentifier(), suggestedNames);
    }

    @Override
    public void editorAction(@NotNull String actionId, boolean optional) {
      myLaunchEditorActions.add(new ModLaunchEditorAction(actionId, optional));
    }

    @Override
    public void rename(@NotNull PsiNamedElement element, @Nullable PsiElement nameIdentifier, @NotNull List<@NotNull String> suggestedNames) {
      if (myRenameSymbol != null) {
        throw new IllegalStateException("One element is already registered for rename");
      }
      SmartPsiElementPointer<PsiElement> identifierPointer = null;
      if (nameIdentifier != null) {
        identifierPointer = SmartPointerManager.createPointer(nameIdentifier);
      }
      TextRange range = getRange(element);
      if (range == null) {
        throw new IllegalArgumentException("Element disappeared after postponed operations: " + element);
      }
      range = mapRange(range);
      if (nameIdentifier != null) {
        nameIdentifier = identifierPointer.dereference();
      }
      TextRange identifierRange = nameIdentifier != null ? getRange(nameIdentifier) : null;
      identifierRange = identifierRange == null ? null : mapRange(identifierRange);
      myRenameSymbol = new ModStartRename(navigationFile(), new ModStartRename.RenameSymbolRange(range, identifierRange), suggestedNames);
    }

    @Override
    public void registerTabOut(@NotNull TextRange range, int tabOutOffset) {
      if (tabOutOffset <= range.getEndOffset()) {
        throw new IllegalArgumentException("Tab out offset must be greater than range end offset: " + tabOutOffset + "; range = " + range);
      }
      range = mapRange(range);
      myTabOutCommands.add(new ModRegisterTabOut(navigationFile(), range.getStartOffset(), range.getEndOffset(), mapOffset(tabOutOffset)));
    }

    @Override
    public void trackDeclaration(@NotNull PsiElement declaration) {
      TextRange range = getRange(declaration);
      if (range == null) {
        throw new IllegalArgumentException("Element disappeared after postponed operations: " + declaration);
      }
      range = mapRange(range);
      String oldText = requireNonNull(myTracker).myCopyFile.getText();
      myTrackedDeclarations.add(new ModUpdateReferences(navigationFile(), oldText, range, range));
    }

    @Override
    public void cancel(@NotNull @NlsContexts.Tooltip String errorMessage) {
      if (myErrorMessage != null) {
        throw new IllegalStateException("Update is already cancelled");
      }
      myErrorMessage = errorMessage;
    }

    @Override
    public void message(@NotNull String message) {
      if (myInfoMessage != null) {
        throw new IllegalStateException("Message display was already requested; cannot show two messages");
      }
      myInfoMessage = message;
    }

    @Override
    public int getCaretOffset() {
      // The first call of `tracker()` can delete the selection and move the caret.
      PsiLanguageInjectionHost host = tracker().getHostCopy();
      int offset = myCaretOffset;
      if (host != null) {
        InjectedLanguageManager instance = InjectedLanguageManager.getInstance(myActionContext.project());
        PsiFile file = findInjectedFile(instance, host);
        Document document = file.getFileDocument();
        if (document instanceof DocumentWindow window) {
          offset = window.hostToInjected(offset);
          offset = instance.mapInjectedOffsetToUnescaped(file, offset);
        }
      }
      return offset;
    }

    @Override
    public void showConflicts(@NotNull Map<@NotNull PsiElement, @NotNull Conflict> conflicts) {
      conflicts.forEach((e, c) -> {
        if (!e.isPhysical()) {
          PsiFile file = e.getContainingFile().getOriginalFile();
          FileTracker tracker = myChangedFiles.get(file);
          if (tracker != null) {
            if (!tracker.myFragments.isEmpty()) {
              throw new IllegalArgumentException("Supplied element belongs to a changed file");
            }
            e = PsiTreeUtil.findSameElementInCopy(e, file);
          }
        }
        myConflictMap.merge(e, c, Conflict::merge);
      });
    }

    private TextRange mapRange(@NotNull TextRange range) {
      PsiLanguageInjectionHost host = tracker().getHostCopy();
      if (host != null) {
        InjectedLanguageManager instance = InjectedLanguageManager.getInstance(myActionContext.project());
        PsiFile file = findInjectedFile(instance, host);
        int start = instance.mapUnescapedOffsetToInjected(file, range.getStartOffset());
        int end = instance.mapUnescapedOffsetToInjected(file, range.getEndOffset());
        range = instance.injectedToHost(file, TextRange.create(start, end));
      }
      return range;
    }

    private int mapOffset(int offset) {
      PsiLanguageInjectionHost host = tracker().getHostCopy();
      if (host != null) {
        InjectedLanguageManager instance = InjectedLanguageManager.getInstance(myActionContext.project());
        PsiFile file = findInjectedFile(instance, host);
        offset = instance.mapUnescapedOffsetToInjected(file, offset);
        offset = instance.injectedToHost(file, offset);
      }
      return offset;
    }

    private @NotNull PsiFile findInjectedFile(InjectedLanguageManager instance, PsiLanguageInjectionHost host) {
      Language language = tracker().myCopyFile.getLanguage();
      var visitor = new PsiLanguageInjectionHost.InjectedPsiVisitor() {
        PsiFile myFile = null;

        @Override
        public void visit(@NotNull PsiFile injectedPsi, @NotNull List<? extends PsiLanguageInjectionHost.Shred> places) {
          if (injectedPsi.getLanguage() == language) {
            myFile = injectedPsi;
          }
        }
      };
      instance.enumerate(host, visitor);
      return requireNonNull(visitor.myFile);
    }

    @Override
    public void documentChanged(@NotNull DocumentEvent event) {
      if (myCaretVirtualEnd > myCaretOffset) {
        myCaretOffset = updateOffset(event, myCaretOffset, true);
        myCaretVirtualEnd = updateOffset(event, myCaretVirtualEnd, false);
      } else {
        myCaretOffset = myCaretVirtualEnd = updateOffset(event, myCaretOffset, false);
      }
      mySelection = updateRange(event, mySelection);
      myHighlightInfos.replaceAll(info -> info.withRange(updateRange(event, info.range())));
      myTemplateFields.replaceAll(info -> info.withRange(updateRange(event, info.range())));
      myTrackedDeclarations.replaceAll(range -> range.withNewRange(updateRange(event, range.newRange())));
      if (myRenameSymbol != null) {
        ModStartRename.RenameSymbolRange renameSymbolRange = myRenameSymbol.symbolRange();
        myRenameSymbol = myRenameSymbol.withRange(updateRange(event, renameSymbolRange));
      }
      myTabOutCommands.replaceAll(command -> {
        int left = updateOffset(event, command.rangeStart(), false);
        int right = updateOffset(event, command.rangeEnd(), true);
        int target = updateOffset(event, command.target(), false);
        return new ModRegisterTabOut(command.file(), left, right, target);
      });
    }

    private static @NotNull ModStartRename.RenameSymbolRange updateRange(@NotNull DocumentEvent event,
                                                                         @NotNull ModStartRename.RenameSymbolRange range) {
      TextRange idRange = range.nameIdentifierRange();
      return new ModStartRename.RenameSymbolRange(
        updateRange(event, range.range()), idRange != null ? updateRange(event, idRange) : null);
    }

    private static @NotNull TextRange updateRange(@NotNull DocumentEvent event, @NotNull TextRange range) {
      if (range.isEmpty()) {
        int newPos = updateOffset(event, range.getEndOffset(), false);
        return newPos == range.getEndOffset() ? range : TextRange.from(newPos, 0);
      }
      int newStart = updateOffset(event, range.getStartOffset(), true);
      int newEnd = updateOffset(event, range.getEndOffset(), false);
      if (range.getStartOffset() == newStart && range.getEndOffset() == newEnd) return range;
      return TextRange.create(newStart, newEnd);
    }

    private static int updateOffset(DocumentEvent event, int pos, boolean leanRight) {
      int offset = event.getOffset();
      int oldLength = event.getOldLength();
      int newLength = event.getNewLength();
      if (pos < offset || (pos == offset && (!leanRight || oldLength > 0))) return pos;
      if (pos >= offset + oldLength) return pos + newLength - oldLength;
      if (newLength > oldLength) {
        String newContent = event.getNewFragment().toString();
        String oldContent = event.getOldFragment().toString();
        int index = newContent.indexOf(oldContent);
        if (index >= 0) {
          return pos + index;
        }
      }
      return offset + newLength;
    }

    private @NotNull ModCommand getCommand() {
      if (myRenameSymbol != null && !myTemplateFields.isEmpty()) {
        throw new IllegalStateException("Cannot have both rename and template commands");
      }
      if (myErrorMessage != null) {
        return error(myErrorMessage);
      }
      if (ContainerUtil.exists(myChangedFiles.values(), ft -> ft.myGuardModification)) {
        return error(AnalysisBundle.message("modcommand.executor.modification.of.guarded.region"));
      }
      return ModCommand.showConflicts(myConflictMap)
        .andThen(myChangedFiles.values().stream().filter(fileTracker -> !FileTracker.isAddedFile(fileTracker.myOrigFile))
          .map(fileTracker -> fileTracker.getUpdateCommand()).reduce(nop(), ModCommand::andThen))
        .andThen(myChangedDirectories.values().stream()
                   .flatMap(info -> info.createFileCommands(myActionContext.project()))
                   .reduce(nop(), ModCommand::andThen))
        .andThen(getNavigateCommand()).andThen(getHighlightCommand()).andThen(getTemplateCommand())
        .andThen(myTrackedDeclarations.stream().<ModCommand>map(c -> c).reduce(nop(), ModCommand::andThen))
        .andThen(myRenameSymbol == null ? nop() : myRenameSymbol)
        .andThen(myTabOutCommands.stream().<ModCommand>map(c -> c).reduce(nop(), ModCommand::andThen))
        .andThen(myLaunchEditorActions.stream().<ModCommand>map(c -> c).reduce(nop(), ModCommand::andThen))
        .andThen(myInfoMessage == null ? nop() : ModCommand.info(myInfoMessage));
    }

    private @NotNull ModCommand getNavigateCommand() {
      if (!myPositionUpdated || myRenameSymbol != null || myTracker == null) return nop();
      int length = myTracker.myTargetFile.getFileDocument().getTextLength();
      int start = -1, end = -1, caret = -1;
      if (mySelection.getEndOffset() <= length) {
        start = mySelection.getStartOffset();
        end = mySelection.getEndOffset();
      }
      if (this.myCaretOffset <= length) {
        caret = this.myCaretOffset;
      }
      if (start == -1 && end == -1 && caret == -1) return nop();
      return new ModNavigate(navigationFile(), start, end, caret);
    }

    private @NotNull ModCommand getHighlightCommand() {
      if (myHighlightInfos.isEmpty()) return nop();
      return new ModHighlight(navigationFile(), myHighlightInfos);
    }

    private @NotNull ModCommand getTemplateCommand() {
      if (myTemplateFields.isEmpty()) return nop();
      return new ModStartTemplate(navigationFile(), myTemplateFields, myTemplateOptional, myTemplateFinishFunction);
    }

    /**
     * Mirrors {@code TemplateState.shortenReferences()} followed by {@link RecalculatableResult#handleRecalc} for a freshly
     * inserted template field: runs the ModCommand-aware optional processors (e.g. FQN shortening and import insertion) over
     * the field range, then recalculates type bindings. Without this step results such as {@code PsiTypeResult} keep their
     * fully qualified canonical text in the resulting command (and in the IDEA preview).
     *
     * @return the range of the field after the processors ran. A processor can move text into the field from the
     * left, and the document then keeps that text outside of {@code marker}.
     */
    private @NotNull TextRange shortenAndRecalc(@NotNull FileTracker tracker,
                                                @NotNull RecalculatableResult recalc,
                                                @NotNull RangeMarker marker) {
      Document document = tracker.myDocument;
      PsiFile psiFile = tracker.myCopyFile;
      Project project = getProject();
      TemplateImpl stubTemplate = new TemplateImpl("", "", "");
      stubTemplate.setToShortenLongNames(true);
      RangeMarker fieldMarker = null;
      try {
        for (TemplateOptionalProcessor processor : TemplateOptionalProcessor.EP_NAME.getExtensionList()) {
          if (processor instanceof ModCommandAwareTemplateOptionalProcessor modProcessor) {
            TextRange processed = modProcessor.processText(stubTemplate, this, marker);
            if (!processed.equals(marker.getTextRange())) {
              if (fieldMarker != null) {
                fieldMarker.dispose();
              }
              fieldMarker = document.createRangeMarker(processed);
            }
          }
        }
        PsiDocumentManager.getInstance(project).commitDocument(document);
        recalc.handleRecalc(psiFile, document, marker.getStartOffset(), marker.getEndOffset());
        return fieldMarker != null && fieldMarker.isValid() ? fieldMarker.getTextRange() : marker.getTextRange();
      }
      finally {
        if (fieldMarker != null) {
          fieldMarker.dispose();
        }
      }
    }
  }
}
