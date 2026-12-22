// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source.tree.injected;

import com.intellij.concurrency.ConcurrentCollectionFactory;
import com.intellij.injected.editor.DocumentWindow;
import com.intellij.injected.editor.VirtualFileWindow;
import com.intellij.lang.Language;
import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.openapi.editor.Caret;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.Trinity;
import com.intellij.openapi.util.UserDataHolderEx;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.AbstractFileViewProvider;
import com.intellij.psi.FileViewProvider;
import com.intellij.psi.PsiCompiledElement;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileSystemItem;
import com.intellij.psi.PsiLanguageInjectionHost;
import com.intellij.psi.PsiRecursiveElementWalkingVisitor;
import com.intellij.psi.impl.DebugUtil;
import com.intellij.psi.impl.PsiManagerEx;
import com.intellij.psi.impl.source.DummyHolder;
import com.intellij.psi.injection.ReferenceInjector;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.util.CachedValue;
import com.intellij.psi.util.CachedValueProvider.Result;
import com.intellij.psi.util.CachedValuesManager;
import com.intellij.psi.util.PsiModificationTracker;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.psi.util.PsiVersioningService;
import com.intellij.psi.util.ReadActionCache;
import com.intellij.reference.SoftReference;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.util.InjectionUtils;
import com.intellij.util.ObjectUtils;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.intellij.util.concurrency.annotations.RequiresReadLock;
import com.intellij.util.containers.ConcurrentList;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * @deprecated Use {@link InjectedLanguageManager} instead
 */
@Deprecated
@ApiStatus.Internal
public class InjectedLanguageUtilBase {
  public static final Key<IElementType> INJECTED_FRAGMENT_TYPE = Key.create("INJECTED_FRAGMENT_TYPE");

  private static final Key<CachedValue<InjectionResult>> INJECTION_RESULT_KEY = Key.create("INJECTION_RESULT");

  static @NotNull PsiElement loadTree(@NotNull PsiElement host, @NotNull PsiFile containingFile) {
    if (containingFile instanceof DummyHolder) {
      PsiElement context = containingFile.getContext();
      if (context != null) {
        PsiFile topFile = context.getContainingFile();
        //noinspection ResultOfMethodCallIgnored
        topFile.getNode();  //load tree
        TextRange textRange = host.getTextRange().shiftRight(context.getTextRange().getStartOffset());

        PsiElement inLoadedTree =
          PsiTreeUtil.findElementOfClassAtRange(topFile, textRange.getStartOffset(), textRange.getEndOffset(), host.getClass());
        if (inLoadedTree != null) {
          host = inLoadedTree;
        }
      }
    }
    return host;
  }

  public static String getUnescapedText(@NotNull PsiFile file, @Nullable PsiElement startElement, @Nullable PsiElement endElement) {
    InjectedLanguageManager manager = InjectedLanguageManager.getInstance(file.getProject());
    if (manager.getInjectionHost(file) == null) {
      return file.getText().substring(startElement == null ? 0 : startElement.getTextRange().getStartOffset(),
                                      endElement == null ? file.getTextLength() : endElement.getTextRange().getStartOffset());
    }
    StringBuilder sb = new StringBuilder();
    file.accept(new PsiRecursiveElementWalkingVisitor() {

      Boolean myState = startElement == null ? Boolean.TRUE : null;

      @Override
      public void visitElement(@NotNull PsiElement element) {
        if (element == startElement) myState = Boolean.TRUE;
        if (element == endElement) myState = Boolean.FALSE;
        if (Boolean.FALSE == myState) return;
        if (Boolean.TRUE == myState && element.getFirstChild() == null) {
          sb.append(getUnescapedLeafText(element, false));
        }
        else {
          super.visitElement(element);
        }
      }
    });
    return sb.toString();
  }

  public static Place getShreds(@NotNull PsiFile injectedFile) {
    FileViewProvider viewProvider = injectedFile.getViewProvider();
    return getShreds(viewProvider);
  }

  public static Place getShreds(@NotNull FileViewProvider viewProvider) {
    if (!(viewProvider instanceof InjectedFileViewProvider myFileViewProvider)) return null;
    return getShreds(myFileViewProvider.getDocument());
  }

  private static @NotNull Place getShreds(@NotNull DocumentWindow document) {
    return ((DocumentWindowImpl)document).getShreds();
  }

  /**
   * @deprecated use {@link InjectedLanguageManager#enumerate(PsiElement, PsiLanguageInjectionHost.InjectedPsiVisitor)} instead
   */
  @Deprecated
  public static boolean enumerate(@NotNull PsiElement host, @NotNull PsiLanguageInjectionHost.InjectedPsiVisitor visitor) {
    PsiFile containingFile = host.getContainingFile();
    PsiUtilCore.ensureValid(containingFile);
    return enumerate(host, containingFile, true, visitor);
  }

  /**
   * @deprecated use {@link InjectedLanguageManager#enumerateEx(PsiElement, PsiFile, boolean, PsiLanguageInjectionHost.InjectedPsiVisitor)} instead
   */
  @Deprecated
  public static boolean enumerate(@NotNull PsiElement host,
                                  @NotNull PsiFile containingFile,
                                  boolean probeUp,
                                  @NotNull PsiLanguageInjectionHost.InjectedPsiVisitor visitor) {
    if (!InjectionUtils.shouldInjectIntoFile(containingFile)) return false;
    //do not inject into nonphysical files except during completion
    if (!containingFile.isPhysical() && containingFile.getOriginalFile() == containingFile) {
      PsiElement context = InjectedLanguageManager.getInstance(containingFile.getProject()).getInjectionHost(containingFile);
      if (context == null) return false;

      PsiFile file = context.getContainingFile();
      if (file == null || !file.isPhysical() && file.getOriginalFile() == file) return false;
    }

    if (containingFile.getViewProvider() instanceof InjectedFileViewProvider) return false; // no injection inside injection

    PsiElement inTree = loadTree(host, containingFile);
    if (inTree != host) {
      host = inTree;
      containingFile = host.getContainingFile();
    }
    PsiDocumentManager documentManager = PsiDocumentManager.getInstance(containingFile.getProject());
    Document document = documentManager.getDocument(containingFile);
    if (document == null || documentManager.isCommitted(document)) {
      probeElementsUp(host, containingFile, probeUp, visitor);
    }
    return true;
  }

  /**
   * This is a quick check, that can be performed before committing document and invoking
   * {@link com.intellij.psi.impl.source.tree.injected.InjectedLanguageUtil#getEditorForInjectedLanguageNoCommit(Editor, Caret, PsiFile)} or other methods here, which don't work
   * for uncommitted documents.
   */
  static boolean mightHaveInjectedFragmentAtCaret(@NotNull Project project, @NotNull Document hostDocument, int hostOffset) {
    PsiFile hostPsiFile = PsiDocumentManager.getInstance(project).getCachedPsiFile(hostDocument);
    if (hostPsiFile == null || !hostPsiFile.isValid()) return false;
    List<DocumentWindow> documents = InjectedLanguageManager.getInstance(project).getCachedInjectedDocumentsInRange(hostPsiFile, TextRange.create(hostOffset, hostOffset));
    for (DocumentWindow document : documents) {
      if (document.isValid() && document.getHostRange(hostOffset) != null) return true;
    }
    return false;
  }

  /**
   * Invocation of this method on uncommitted {@code host} can lead to unexpected results, including throwing an exception!
   */
  public static @Nullable PsiFile findInjectedPsiNoCommit(@NotNull PsiFile host, int offset) {
    PsiElement injected = InjectedLanguageManager.getInstance(host.getProject()).findInjectedElementAt(host, offset);
    return injected == null ? null : PsiUtilCore.getTemplateLanguageFile(injected.getContainingFile());
  }

  /**
   * Invocation of this method on uncommitted {@code file} can lead to unexpected results, including throwing an exception!
   */
  // consider injected elements
  public static PsiElement findElementAtNoCommit(@NotNull PsiFile file, int offset) {
    FileViewProvider viewProvider = file.getViewProvider();
    Trinity<PsiElement, PsiElement, Language> result = null;
    if (!(viewProvider instanceof InjectedFileViewProvider)) {
      PsiDocumentManager documentManager = PsiDocumentManager.getInstance(file.getProject());
      result = tryOffset(file, offset, documentManager);
      PsiElement injected = result.first;
      if (injected != null) {
        return injected;
      }
    }
    Language baseLanguage = viewProvider.getBaseLanguage();
    if (result != null && baseLanguage == result.third) {
      return result.second; // already queried
    }
    return viewProvider.findElementAt(offset, baseLanguage);
  }

  // list of injected fragments injected into this psi element (can be several if some crazy injector calls startInjecting()/doneInjecting()/startInjecting()/doneInjecting())
  private static final Key<Supplier<InjectionResult>> INJECTED_PSI = Key.create("INJECTED_PSI");

  private static void probeElementsUp(@NotNull PsiElement element,
                                      @NotNull PsiFile hostPsiFile,
                                      boolean probeUp,
                                      @NotNull PsiLanguageInjectionHost.InjectedPsiVisitor visitor) {
    ReadActionCache.getInstance().allowInWriteAction(
      () -> probeElementsUpInner(element, hostPsiFile, probeUp, visitor)
    );
  }

  private static void probeElementsUpInner(@NotNull PsiElement element,
                                           @NotNull PsiFile hostPsiFile,
                                           boolean probeUp,
                                           @NotNull PsiLanguageInjectionHost.InjectedPsiVisitor visitor) {
    element = skipNonInjectablePsi(element, probeUp);
    if (element == null) return;

    InjectedLanguageManagerImpl injectedManager = ObjectUtils.tryCast(InjectedLanguageManager.getInstance(hostPsiFile.getProject()), InjectedLanguageManagerImpl.class) ;
    if (injectedManager == null) return;
    InjectionResult result = null;
    PsiElement current;
    boolean hasRejections = false;

    for (current = element; current != null && current != hostPsiFile && !(current instanceof PsiDirectory); ) {
      ProgressManager.checkCanceled();
      if ("EL".equals(current.getLanguage().getID())) break;
      result = SoftReference.deref(current.getUserData(INJECTED_PSI));
      if (result == null || !result.isModCountUpToDate() || !result.isValid()) {
        PsiElement host = current;
        PsiVersioningService.Caches.CountedRejections<InjectionResult> counted =
          PsiVersioningService.Caches.countRejections(() -> injectedManager.processInPlaceInjectorsFor(hostPsiFile, host));
        result = counted.getValue();
        hasRejections |= counted.getHasRejections();
        preventResultFromGCWhileInjectedPsiIsReachable(result);
      }

      current = current.getParent();

      if (result != null) {
        if (result.files != null) {
          for (PsiFile injectedPsiFile : result.files) {
            Place place = getShreds(injectedPsiFile);
            if (place.isValid()) {
              // check that injections found intersect with queried element
              boolean intersects = intersects(element, place);
              if (intersects) {
                visitor.visit(injectedPsiFile, place);
              }
            }
          }
        }
        if (result.references != null && visitor instanceof InjectedReferenceVisitor refVisitor) {
          for (Pair<ReferenceInjector, Place> pair : result.references) {
            Place place = pair.getSecond();
            if (place.isValid()) {
              // check that injections found intersect with queried element
              boolean intersects = intersects(element, place);
              if (intersects) {
                ReferenceInjector injector = pair.getFirst();
                refVisitor.visitInjectedReference(injector, place);
              }
            }
          }
        }
        break; // found injection, stop
      }
      if (!probeUp) {
        break;
      }
    }

    if (element != current && (probeUp || result != null) && !hasRejections) {
      cacheResults(element, current, hostPsiFile, result);
    }
  }

  /**
   * Asks the injectors at each host of {@code window} and at the parents of the host.
   * Replaces the window when no injector makes it. Does nothing for a window that is invalid or not in the cached injected documents.
   */
  @RequiresReadLock
  @RequiresBackgroundThread
  static void replaceIfInjectionEnded(@NotNull Project project, @NotNull DocumentWindow window) {
    PsiFile injectedFile = window.isValid() ? PsiDocumentManager.getInstance(project).getCachedPsiFile(window) : null;
    if (injectedFile == null || !injectedFile.isValid() ||
        !(InjectedLanguageManager.getInstance(project) instanceof InjectedLanguageManagerImpl injectedManager)) {
      return;
    }
    PsiFile registrationFile = null;
    for (PsiLanguageInjectionHost.Shred shred : getShreds(window)) {
      PsiLanguageInjectionHost host = shred.getHost();
      if (host == null || canBeInjected(host, injectedFile.getViewProvider(), injectedManager)) return;
      registrationFile = PsiUtilCore.getTemplateLanguageFile(host.getContainingFile());
    }
    // an injector can return nothing instead of a cancellation when a write action waits
    ProgressManager.checkCanceled();
    if (registrationFile != null && ContainerUtil.containsIdentity(getCachedInjectedDocuments(registrationFile), window)) {
      replaceCachedInjectedDocument(registrationFile, window, injectedFile);
    }
  }

  /**
   * Returns {@code false} when no injector makes the injected file of {@code injectedProvider} at {@code host} and its parents.
   * An injector that makes a live window again returns its old file.
   * A cached result without the file is computed again, because it can come from a lookup on the EDT,
   * where some injectors return nothing for a live injection.
   */
  private static boolean canBeInjected(@NotNull PsiLanguageInjectionHost host,
                                       @NotNull FileViewProvider injectedProvider,
                                       @NotNull InjectedLanguageManagerImpl injectedManager) {
    PsiFile hostFile = host.getContainingFile();
    boolean injectionFound = false;
    for (PsiElement current = host; current != null && current != hostFile; current = current.getParent()) {
      ProgressManager.checkCanceled();
      // a lookup stops at an EL element, so it tells nothing about the parents
      if ("EL".equals(current.getLanguage().getID())) return true;
      InjectionResult cached = SoftReference.deref(current.getUserData(INJECTED_PSI));
      if (cached != null && cached.isModCountUpToDate() && cached.isValid() && containsFile(cached, injectedProvider)) return true;
      InjectionResult result = injectedManager.processInPlaceInjectorsFor(hostFile, current);
      if (result == null) continue;
      // the registrar returns an empty result when it cannot make an injection now
      if (result.isEmpty()) return true;
      preventResultFromGCWhileInjectedPsiIsReachable(result);
      // the first injection is the result of a lookup from the host
      if (!injectionFound) {
        cacheResults(host, current.getParent(), hostFile, result);
        injectionFound = true;
      }
      if (containsFile(result, injectedProvider)) return true;
    }
    return false;
  }

  private static boolean containsFile(@NotNull InjectionResult result, @NotNull FileViewProvider injectedProvider) {
    return result.files != null && ContainerUtil.exists(result.files, file -> file.getViewProvider() == injectedProvider);
  }

  private static void cacheResults(@NotNull PsiElement from, @Nullable PsiElement upUntil, @NotNull PsiFile hostFile, @Nullable InjectionResult result) {
    Supplier<InjectionResult> cachedRef = result == null || result.isEmpty() ? getEmptyInjectionResult(hostFile) : new SoftReference<>(result);
    for (PsiElement e = from; e != upUntil && e != null; e = e.getParent()) {
      ProgressManager.checkCanceled();
      e.putUserData(INJECTED_PSI, cachedRef);
    }
  }

  private static final Key<InjectionResult> INJECTION_HOLDER_BACK_REFERENCE = Key.create("INJECTION_HOLDER_BACK_REFERENCE");

  /**
   * Prevents InjectionResult from being GC-ed while there are references to the PSI inside,
   * to avoid new injected PSI being created when there's one alive already.
   */
  private static void preventResultFromGCWhileInjectedPsiIsReachable(@Nullable InjectionResult result) {
    if (result != null && result.files != null) {
      for (PsiFile injectedPsiFile : result.files) {
        injectedPsiFile.getViewProvider().putUserData(INJECTION_HOLDER_BACK_REFERENCE, result);
      }
    }
  }

  private static @NotNull InjectionResult getEmptyInjectionResult(@NotNull PsiFile host) {
    return CachedValuesManager.getCachedValue(host, INJECTION_RESULT_KEY, () ->
      Result.createSingleDependency(new InjectionResult(host, null, null), PsiModificationTracker.MODIFICATION_COUNT)
    );
  }

  /**
   * Quick check if we should bother injecting something inside this PSI at all
   */
  public static boolean isInjectable(@NotNull PsiElement element, boolean probeUp) {
    return stopLookingForInjection(element) || element.getFirstChild() != null || probeUp;
  }

  /**
   * We can only inject into injection hosts or their ancestors, so if we're sure there are no PsiLanguageInjectionHost descendants,
   * we can skip that PSI safely.
   */
  private static @Nullable PsiElement skipNonInjectablePsi(@NotNull PsiElement element, boolean probeUp) {
    if (!stopLookingForInjection(element) && element.getFirstChild() == null) {
      if (!probeUp) return null;

      element = element.getParent();
      while (element != null && !stopLookingForInjection(element) && element.getFirstChild() == element.getLastChild()) {
        element = element.getParent();
      }
    }
    return element;
  }

  private static boolean stopLookingForInjection(@NotNull PsiElement element) {
    return element instanceof PsiFileSystemItem || element instanceof PsiLanguageInjectionHost;
  }

  private static boolean intersects(@NotNull PsiElement hostElement, @NotNull Place place) {
    TextRange hostElementRange = hostElement.getTextRange();
    boolean intersects = false;
    for (PsiLanguageInjectionHost.Shred shred : place) {
      PsiLanguageInjectionHost shredHost = shred.getHost();
      if (shredHost != null && shredHost.getTextRange().intersects(hostElementRange)) {
        intersects = true;
        break;
      }
    }
    return intersects;
  }

  /**
   * Invocation of this method on uncommitted {@code hostFile} can lead to unexpected results, including throwing an exception!
   */
  static PsiElement findInjectedElementNoCommit(@NotNull PsiFile hostFile, int offset) {
    if (hostFile instanceof PsiCompiledElement) return null;
    Project project = hostFile.getProject();
    if (InjectedLanguageManager.getInstance(project).isInjectedFragment(hostFile)) return null;
    PsiDocumentManager documentManager = PsiDocumentManager.getInstance(project);
    Trinity<PsiElement, PsiElement, Language> result = tryOffset(hostFile, offset, documentManager);
    return result.first;
  }

  // returns (injected psi, leaf element at the offset, language of the leaf element)
  // since findElementAt() is expensive, we trying to reuse its result
  private static @NotNull Trinity<PsiElement, PsiElement, Language> tryOffset(@NotNull PsiFile hostFile,
                                                                     int offset,
                                                                     @NotNull PsiDocumentManager documentManager) {
    FileViewProvider provider = hostFile.getViewProvider();
    Language leafLanguage = null;
    PsiElement leafElement = null;
    for (Language language : provider.getLanguages()) {
      PsiElement element = provider.findElementAt(offset, language);
      if (element != null) {
        if (leafLanguage == null) {
          leafLanguage = language;
          leafElement = element;
        }
        PsiElement injected = findInside(element, hostFile, offset, documentManager);
        if (injected != null) return Trinity.create(injected, element, language);
      }
      // maybe we are at the border between two psi elements, then try to find injection at the end of the left element
      if (offset != 0 && (element == null || element.getTextRange().getStartOffset() == offset)) {
        PsiElement leftElement = provider.findElementAt(offset - 1, language);
        if (leftElement != null && leftElement.getTextRange().getEndOffset() == offset) {
          PsiElement injected = findInside(leftElement, hostFile, offset, documentManager);
          if (injected != null) return Trinity.create(injected, element, language);
        }
      }
    }

    return Trinity.create(null, leafElement, leafLanguage);
  }

  private static PsiElement findInside(@NotNull PsiElement element,
                                       @NotNull PsiFile hostFile,
                                       int hostOffset,
                                       @NotNull PsiDocumentManager documentManager) {
    Ref<PsiElement> out = new Ref<>();
    enumerate(element, hostFile, true, (injectedPsi, places) -> {
      for (PsiLanguageInjectionHost.Shred place : places) {
        TextRange hostRange = place.getHost().getTextRange();
        if (hostRange.cutOut(place.getRangeInsideHost()).grown(1).contains(hostOffset)) {
          DocumentWindowImpl document = (DocumentWindowImpl)documentManager.getCachedDocument(injectedPsi);
          if (document == null) return;
          int injectedOffset = document.hostToInjected(hostOffset);
          PsiElement injElement = injectedPsi.findElementAt(injectedOffset);
          out.set(injElement == null ? injectedPsi : injElement);
        }
      }
    });
    return out.get();
  }


  private static final Key<List<DocumentWindow>> INJECTED_DOCS_KEY = Key.create("INJECTED_DOCS_KEY");

  /**
   * @deprecated use {@link InjectedLanguageManager#getCachedInjectedDocumentsInRange(PsiFile, TextRange)} instead
   */
  @Deprecated
  public static @NotNull ConcurrentList<DocumentWindow> getCachedInjectedDocuments(@NotNull PsiFile hostPsiFile) {
    // modification of cachedInjectedDocuments must be under InjectedLanguageManagerImpl.ourInjectionPsiLock only
    List<DocumentWindow> injected = hostPsiFile.getUserData(INJECTED_DOCS_KEY);
    if (injected == null) {
      injected = ((UserDataHolderEx)hostPsiFile).putUserDataIfAbsent(INJECTED_DOCS_KEY, ContainerUtil.createConcurrentList());
    }
    reattachDetachedInjectedDocuments(hostPsiFile, injected);
    return (ConcurrentList<DocumentWindow>)injected;
  }

  /**
   * Returns the cached injected documents of {@code hostPsiFile}, or an empty list. Unlike {@link #getCachedInjectedDocuments}, it creates no cache.
   */
  static @NotNull List<DocumentWindow> getCachedInjectedDocumentsIfAny(@NotNull PsiFile hostPsiFile) {
    List<DocumentWindow> injected = hostPsiFile.getUserData(INJECTED_DOCS_KEY);
    return injected == null ? List.of() : injected;
  }

  static @Unmodifiable @NotNull List<DocumentWindow> getCachedInjectedDocumentsInRange(@NotNull PsiFile hostPsiFile, @NotNull TextRange range) {
    List<DocumentWindow> injected = getCachedInjectedDocuments(hostPsiFile);

    return ContainerUtil.filter(injected, inj-> Arrays.stream(inj.getHostRanges()).anyMatch(range::intersects));
  }

  private static final Key<Set<DocumentWindow>> REPLACED_DOCS_KEY = Key.create("REPLACED_DOCS_KEY");
  private static final Key<Boolean> REPLACED_INJECTED_FILE_KEY = Key.create("REPLACED_INJECTED_FILE_KEY");

  /**
   * Keeps the replaced {@code documentWindow} valid until a clear under write access,
   * or until the next commit of {@code hostPsiFile} that no other reader can see ({@link InjectedLanguageManagerImpl#clearInjectionsAtCommit}).
   * Schedules a {@link ReplacedInjectedWindowCleanup}, so a host with no commit does not keep the window.
   * The host file and the cleanup keep the window weakly, so the window stays only while other objects use it.
   * Marks {@code injectedFile}, the file of the window, so that {@link #isReplacedInjectedFile} returns {@code true}.
   * Call under {@link InjectedLanguageManagerImpl#ourInjectionPsiLock}.
   */
  static void addReplacedInjectedDocument(@NotNull PsiFile hostPsiFile, @NotNull DocumentWindow documentWindow, @NotNull PsiFile injectedFile) {
    injectedFile.putUserData(REPLACED_INJECTED_FILE_KEY, Boolean.TRUE);
    Set<DocumentWindow> replaced = hostPsiFile.getUserData(REPLACED_DOCS_KEY);
    if (replaced == null) {
      replaced = ((UserDataHolderEx)hostPsiFile).putUserDataIfAbsent(REPLACED_DOCS_KEY, createWeakIdentitySet());
    }
    replaced.add(documentWindow);
    // a mock project of a parser test has no cleanup
    ReplacedInjectedWindowCleanup cleanup = hostPsiFile.getProject().getService(ReplacedInjectedWindowCleanup.class);
    if (cleanup != null) {
      cleanup.schedule(documentWindow);
    }
  }

  /**
   * Removes {@code documentWindow} from the cached injected documents of {@code hostPsiFile},
   * and keeps it as a replaced window (see {@link #addReplacedInjectedDocument}).
   * Call it for a window whose reparse at a commit failed, or that no injector makes any more.
   * So no lookup returns the stale tree of {@code injectedFile}, and the next lookup computes the injection again.
   */
  static void replaceCachedInjectedDocument(@NotNull PsiFile hostPsiFile, @NotNull DocumentWindow documentWindow, @NotNull PsiFile injectedFile) {
    synchronized (InjectedLanguageManagerImpl.ourInjectionPsiLock) {
      removeCachedInjectedDocument(hostPsiFile, documentWindow);
      addReplacedInjectedDocument(hostPsiFile, documentWindow, injectedFile);
    }
  }

  /**
   * Removes {@code documentWindow} from the cached and the detached injected documents of {@code hostPsiFile}.
   * Call under {@link InjectedLanguageManagerImpl#ourInjectionPsiLock}.
   */
  private static void removeCachedInjectedDocument(@NotNull PsiFile hostPsiFile, @NotNull DocumentWindow documentWindow) {
    List<DocumentWindow> injected = getCachedInjectedDocumentsIfAny(hostPsiFile);
    for (int i = injected.size() - 1; i >= 0; i--) {
      if (injected.get(i) == documentWindow) {
        injected.remove(i);
      }
    }
    Set<DocumentWindow> detached = hostPsiFile.getUserData(DETACHED_DOCS_KEY);
    if (detached != null) {
      detached.remove(documentWindow);
    }
  }

  /**
   * Returns {@code true} when {@code injectedFile} is the file of a replaced window (see {@link #addReplacedInjectedDocument}).
   * Such a file stays valid for its current readers, but a new injection lookup must not return it.
   */
  static boolean isReplacedInjectedFile(@NotNull PsiFile injectedFile) {
    return injectedFile.getUserData(REPLACED_INJECTED_FILE_KEY) == Boolean.TRUE;
  }

  /**
   * Returns the windows that {@link #addReplacedInjectedDocument} keeps for {@code hostPsiFile} and that are still alive.
   * Unlike {@link #takeReplacedInjectedDocuments}, it keeps them for the next commit.
   */
  static @NotNull List<DocumentWindow> getReplacedInjectedDocuments(@NotNull PsiFile hostPsiFile) {
    Set<DocumentWindow> replaced = hostPsiFile.getUserData(REPLACED_DOCS_KEY);
    return replaced == null ? List.of() : List.copyOf(replaced);
  }

  /**
   * Removes and returns the windows that {@link #addReplacedInjectedDocument} keeps for {@code hostPsiFile} and that are still alive.
   */
  static @NotNull List<DocumentWindow> takeReplacedInjectedDocuments(@NotNull PsiFile hostPsiFile) {
    Set<DocumentWindow> replaced = hostPsiFile.getUserData(REPLACED_DOCS_KEY);
    if (replaced == null) return List.of();
    synchronized (InjectedLanguageManagerImpl.ourInjectionPsiLock) {
      List<DocumentWindow> result = List.copyOf(replaced);
      replaced.clear();
      return result;
    }
  }

  private static final Key<Set<DocumentWindow>> DETACHED_DOCS_KEY = Key.create("DETACHED_DOCS_KEY");

  /**
   * Moves the cached injected documents of {@code file} into a weak set, so that the host file keeps only the windows that other objects use.
   * The next {@link #getCachedInjectedDocuments} moves the windows that are still alive back.
   * So the commit still reparses them, and a new overlapping injection still replaces them.
   */
  static void detachCachedInjectedDocuments(@NotNull PsiFile file) {
    synchronized (InjectedLanguageManagerImpl.ourInjectionPsiLock) {
      List<DocumentWindow> injected = file.getUserData(INJECTED_DOCS_KEY);
      if (injected == null || injected.isEmpty()) return;
      Set<DocumentWindow> detached = file.getUserData(DETACHED_DOCS_KEY);
      if (detached == null) {
        detached = ((UserDataHolderEx)file).putUserDataIfAbsent(DETACHED_DOCS_KEY, createWeakIdentitySet());
      }
      detached.addAll(injected);
      file.putUserData(INJECTED_DOCS_KEY, null);
    }
  }

  private static void reattachDetachedInjectedDocuments(@NotNull PsiFile hostPsiFile, @NotNull List<DocumentWindow> injected) {
    Set<DocumentWindow> detached = hostPsiFile.getUserData(DETACHED_DOCS_KEY);
    if (detached == null || detached.isEmpty()) return;
    synchronized (InjectedLanguageManagerImpl.ourInjectionPsiLock) {
      // a concurrent detachCachedInjectedDocuments can drop the list after the read of the caller, so keep the windows for the next read
      if (hostPsiFile.getUserData(INJECTED_DOCS_KEY) != injected) return;
      for (DocumentWindow window : List.copyOf(detached)) {
        if (!ContainerUtil.exists(injected, cached -> cached == window)) {
          injected.add(window);
        }
      }
      detached.clear();
    }
  }

  /**
   * Creates a concurrent set of windows that compares them by identity and keeps them weakly.
   */
  static @NotNull Set<DocumentWindow> createWeakIdentitySet() {
    return Collections.newSetFromMap(ConcurrentCollectionFactory.createConcurrentWeakIdentityMap());
  }

  @ApiStatus.Internal
  public static void clearCaches(@NotNull Project project, @NotNull DocumentWindow documentWindow) {
    if (project.isDisposed()) return;
    VirtualFileWindowImpl virtualFile =
      (VirtualFileWindowImpl)Objects.requireNonNull(FileDocumentManager.getInstance().getFile(documentWindow));
    PsiManagerEx psiManagerEx = PsiManagerEx.getInstanceEx(project);

    DebugUtil.performPsiModification("injected clearCaches", () ->
      psiManagerEx.getFileManager().setViewProvider(virtualFile, null));
    removeCachedDocument(psiManagerEx, virtualFile);
  }

  static void removeCachedDocument(@NotNull PsiManagerEx psiManagerEx, @NotNull VirtualFileWindow virtualFile) {
    VirtualFile delegate = virtualFile.getDelegate();
    if (!delegate.isValid()) return;

    var documentWindow = virtualFile.getDocumentWindow();
    for (FileViewProvider viewProvider : psiManagerEx.getFileManager().findCachedViewProviders(delegate)) {
      for (PsiFile hostFile : ((AbstractFileViewProvider)viewProvider).getCachedPsiFiles()) {
        // modification of cachedInjectedDocuments must be under InjectedLanguageManagerImpl.ourInjectionPsiLock
        synchronized (InjectedLanguageManagerImpl.ourInjectionPsiLock) {
          removeCachedInjectedDocument(hostFile, documentWindow);
        }
      }
    }
  }

  /**
   * @deprecated use {@link InjectedLanguageManager#getTopLevelFile(PsiElement)} instead
   */
  @Deprecated
  public static PsiFile getTopLevelFile(@NotNull PsiElement element) {
    PsiFile containingFile = element.getContainingFile();
    if (containingFile == null) return null;
    if (containingFile.getViewProvider() instanceof InjectedFileViewProvider) {
      PsiElement host = InjectedLanguageManager.getInstance(containingFile.getProject()).getInjectionHost(containingFile);
      if (host != null) containingFile = host.getContainingFile();
    }
    return containingFile;
  }

  public static @Nullable String getUnescapedLeafText(PsiElement element, boolean strict) {
    String unescaped = element.getCopyableUserData(LeafPatcher.UNESCAPED_TEXT);
    if (unescaped != null) {
      return unescaped;
    }
    if (!strict && element.getFirstChild() == null) {
      return element.getText();
    }
    return null;
  }

  public static @Nullable PsiLanguageInjectionHost findInjectionHost(@Nullable PsiElement psi) {
    if (psi == null) return null;
    PsiFile containingFile = psi.getContainingFile().getOriginalFile();              // * formatting
    PsiElement fileContext = containingFile.getContext();                            // * quick-edit-handler
    if (fileContext instanceof PsiLanguageInjectionHost injectionHost) return injectionHost;
    Place shreds = getShreds(containingFile.getViewProvider()); // * injection-registrar
    if (shreds == null) {
      VirtualFile virtualFile = PsiUtilCore.getVirtualFile(containingFile);
      if (virtualFile instanceof LightVirtualFile light) {
        virtualFile = light.getOriginalFile();             // * dynamic files-from-text
      }
      if (virtualFile instanceof VirtualFileWindow window) {
        shreds = getShreds(window.getDocumentWindow());
      }
    }
    return shreds != null ? shreds.getHostPointer().getElement() : null;
  }

  public static @Nullable PsiLanguageInjectionHost findInjectionHost(@Nullable VirtualFile virtualFile) {
    return virtualFile instanceof VirtualFileWindow window ?
           getShreds(window.getDocumentWindow()).getHostPointer().getElement() : null;
  }

  /**
   * @deprecated Use {@link InjectedLanguageManager#getInjectedPsiFiles(PsiElement)} != null instead
   */
  @Deprecated(forRemoval = true)
  public static boolean hasInjections(@NotNull PsiLanguageInjectionHost host) {
    if (!host.isPhysical()) return false;
    Ref<Boolean> result = Ref.create(false);
    enumerate(host, (injectedPsi, places) -> result.set(true));
    return result.get().booleanValue();
  }

  public static boolean isInInjectedLanguagePrefixSuffix(@NotNull PsiElement element) {
    PsiFile injectedFile = element.getContainingFile();
    if (injectedFile == null) return false;
    Project project = injectedFile.getProject();
    InjectedLanguageManager languageManager = InjectedLanguageManager.getInstance(project);
    if (!languageManager.isInjectedFragment(injectedFile)) return false;
    TextRange elementRange = element.getTextRange();
    List<TextRange> edibles = languageManager.intersectWithAllEditableFragments(injectedFile, elementRange);
    int combinedEdiblesLength = edibles.stream().mapToInt(TextRange::getLength).sum();

    return combinedEdiblesLength != elementRange.getLength();
  }
}
