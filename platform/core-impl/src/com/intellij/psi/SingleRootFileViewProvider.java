// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi;

import com.intellij.diagnostic.ControlFlowExceptionsKt;
import com.intellij.lang.FileASTNode;
import com.intellij.lang.Language;
import com.intellij.lang.LanguageUtil;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileUtil;
import com.intellij.openapi.vfs.limits.FileSizeLimit;
import com.intellij.psi.impl.DebugUtil;
import com.intellij.psi.impl.PsiDocumentManagerEx;
import com.intellij.psi.impl.PsiFileEx;
import com.intellij.psi.impl.source.PsiFileImpl;
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning;
import com.intellij.psi.impl.source.tree.mvcc.PsiVersionCleanable;
import com.intellij.psi.impl.source.tree.mvcc.PsiVersionedField;
import com.intellij.psi.impl.source.tree.mvcc.VersionedPayloadMap;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.util.ReflectionUtil;
import com.intellij.util.ThreeState;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.containers.VarHandleWrapper;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.Collections;
import java.util.List;
import java.util.Set;

public class SingleRootFileViewProvider extends AbstractFileViewProvider implements FileViewProvider, PsiVersionCleanable {
  /** set on a file to bypass file size limit check */
  private static final Key<Boolean> OUR_NO_SIZE_LIMIT_KEY = Key.create("no.size.limit");
  private static final Logger LOG = Logger.getInstance(SingleRootFileViewProvider.class);
  private static final VarHandleWrapper PSI_FILE =
    VarHandleWrapper.getFactory().create(SingleRootFileViewProvider.class, "myPsiFile", Object.class);
  /**
   * @see com.intellij.psi.impl.source.tree.TreeElement#creationVersion
   */
  private final long myCreationVersion = InternalPsiVersioning.getCurrentPsiVersion();
  /**
   * The PSI file, as {@link PsiVersionedField} content.
   * A PSI file stores its trees only for the versions that can see the version that created it.
   * So a reader at another version must not get the file that a newer version or a fork created.
   */
  @SuppressWarnings("unused") // accessed through PSI_FILE
  private volatile Object myPsiFile;
  private final @NotNull Language myBaseLanguage;

  public SingleRootFileViewProvider(@NotNull PsiManager manager, @NotNull VirtualFile file) {
    this(manager, file, true);
  }

  public SingleRootFileViewProvider(@NotNull PsiManager manager,
                                    @NotNull VirtualFile virtualFile,
                                    boolean eventSystemEnabled) {
    this(manager, virtualFile, eventSystemEnabled, calcBaseLanguage(virtualFile, manager.getProject(), virtualFile.getFileType()));
  }

  public SingleRootFileViewProvider(@NotNull PsiManager manager,
                                    @NotNull VirtualFile virtualFile,
                                    boolean eventSystemEnabled,
                                    @NotNull FileType fileType) {
    this(manager, virtualFile, eventSystemEnabled, calcBaseLanguage(virtualFile, manager.getProject(), fileType));
  }

  protected SingleRootFileViewProvider(@NotNull PsiManager manager,
                                       @NotNull VirtualFile virtualFile,
                                       boolean eventSystemEnabled,
                                       @NotNull Language language) {
    super(manager, virtualFile, eventSystemEnabled);
    myBaseLanguage = language;
    PsiDocumentManager documentManager = PsiDocumentManager.getInstance(manager.getProject());
    if (documentManager instanceof PsiDocumentManagerEx) {
      ((PsiDocumentManagerEx)documentManager).assertFileIsFromCorrectProject(virtualFile);
    }
  }

  @Override
  public @NotNull Language getBaseLanguage() {
    return myBaseLanguage;
  }

  private static Language calcBaseLanguage(@NotNull VirtualFile file, @NotNull Project project, @NotNull FileType fileType) {
    if (fileType.isBinary()) return Language.ANY;
    if (isTooLargeForIntelligence(file)) return PlainTextLanguage.INSTANCE;

    Language language = LanguageUtil.getLanguageForPsi(project, file, fileType);

    return language != null ? language : PlainTextLanguage.INSTANCE;
  }

  @Override
  public @NotNull Set<Language> getLanguages() {
    return Collections.singleton(getBaseLanguage());
  }

  @Override
  public @Unmodifiable @NotNull List<@NotNull PsiFile> getAllFiles() {
    return ContainerUtil.createMaybeSingletonList(getPsi(getBaseLanguage()));
  }

  @Override
  protected @Nullable PsiFile getPsiInner(@NotNull Language target) {
    // todo fix tests and uncomment this assertion
    //ThreadingAssertions.assertReadAccess();

    if (target != getBaseLanguage()) {
      return null;
    }
    PsiFile file = getCachedPsiFile();
    if (file == null) {
      file = createFile();
      if (file == null) {
        ThreadingAssertions.assertReadAccess();
        file = PsiUtilCore.NULL_PSI_FILE;
      }
      PsiFile alreadyCreated = PsiVersionedField.getOrPut(PSI_FILE, this, myCreationVersion, file);
      if (alreadyCreated != file && file != PsiUtilCore.NULL_PSI_FILE) {
        if (file instanceof PsiFileEx) {
          PsiFile finalPsiFile = file;
          DebugUtil.performPsiModification("invalidating throw-away copy", () ->
            ((PsiFileEx)finalPsiFile).markInvalidated()
          );
        }
        file = alreadyCreated;
      }
    }
    return file == PsiUtilCore.NULL_PSI_FILE ? null : file;
  }

  @Override
  public final @Nullable PsiFile getCachedPsi(@NotNull Language target) {
    if (target != getBaseLanguage()) return null;
    PsiFile obj = getCachedPsiFile();
    return obj == PsiUtilCore.NULL_PSI_FILE ? null : obj;
  }

  private @Nullable PsiFile getCachedPsiFile() {
    return PsiVersionedField.get(myPsiFile, myCreationVersion);
  }

  @Override
  public final @Unmodifiable @NotNull List<PsiFile> getCachedPsiFiles() {
    return ContainerUtil.createMaybeSingletonList(getCachedPsi(getBaseLanguage()));
  }

  @Override
  public final @Unmodifiable @NotNull List<FileASTNode> getKnownTreeRoots() {
    PsiFile psiFile = getCachedPsi(getBaseLanguage());
    if (!(psiFile instanceof PsiFileImpl)) return Collections.emptyList();
    FileASTNode element = ((PsiFileImpl)psiFile).getNodeIfLoaded();
    return ContainerUtil.createMaybeSingletonList(element);
  }

  private PsiFile createFile() {
    // todo fix tests and uncomment this
    //ThreadingAssertions.assertReadAccess();

    try {
      return shouldCreatePsi() ? createFile(getManager().getProject(), getVirtualFile(), getFileType()) : null;
    }
    catch (Throwable e) {
      ControlFlowExceptionsKt.rethrowControlFlowException(e);
      LOG.error(e);
      return null;
    }
  }

  public static boolean isTooLargeForIntelligence(@NotNull VirtualFile vFile) {
    return isTooLargeForIntelligence(vFile, null);
  }

  public static boolean isTooLargeForIntelligence(@NotNull VirtualFile file,
                                                  @Nullable("if content size should be retrieved from a file") Long contentSize) {
    if (shouldBypassFileSizeLimitCheck(file)) {
      return false;
    }
    if (file instanceof LightVirtualFile && ((LightVirtualFile)file).isTooLargeForIntelligence() == ThreeState.YES) {
      //MAYBE RC: shouldn't we also return 'false' immediately, if isTooLargeForIntelligence() == NO?
      return true;
    }
    int maxSize = FileSizeLimit.getIntellisenseLimit(file.getExtension());
    return contentSize == null
           ? fileSizeIsGreaterThan(file, maxSize)
           : contentSize > maxSize;
  }

  public static boolean isTooLargeForContentLoading(@NotNull VirtualFile vFile) {
    int contentLoadLimit = FileSizeLimit.getContentLoadLimit(vFile.getExtension());
    return fileSizeIsGreaterThan(vFile, contentLoadLimit);
  }

  public static boolean isTooLargeForContentLoading(@NotNull VirtualFile vFile,
                                                    @Nullable("if content size should be retrieved from a file") Long contentSize) {
    long maxLength = FileSizeLimit.getContentLoadLimit(vFile.getExtension());
    return contentSize == null
           ? fileSizeIsGreaterThan(vFile, maxLength)
           : contentSize > maxLength;
  }

  private static boolean shouldBypassFileSizeLimitCheck(@NotNull VirtualFile vFile) {
    if (Boolean.TRUE.equals(vFile.getCopyableUserData(OUR_NO_SIZE_LIMIT_KEY))) {
      return true;
    }
    VirtualFile original = VirtualFileUtil.originalFile(vFile);
    if (original != null) return shouldBypassFileSizeLimitCheck(original);
    return false;
  }

  public static void doNotCheckFileSizeLimit(@NotNull VirtualFile vFile) {
    vFile.putCopyableUserData(OUR_NO_SIZE_LIMIT_KEY, Boolean.TRUE);
  }

  @ApiStatus.Internal
  public static void clearFileSizeLimitCheck(@NotNull VirtualFile vFile) {
    vFile.putCopyableUserData(OUR_NO_SIZE_LIMIT_KEY, null);
  }

  public static boolean fileSizeIsGreaterThan(@NotNull VirtualFile vFile, long maxBytes) {
    if (vFile instanceof LightVirtualFile && !vFile.getFileType().isBinary()) {
      // this is an optimization to avoid conversion of [large] file contents to bytes
      int lengthInChars = ((LightVirtualFile)vFile).getContent().length();
      if (lengthInChars < maxBytes / 2) {
        return false;
      }
      if (lengthInChars > maxBytes ) {
        return true;
      }
    }

    return vFile.getLength() > maxBytes;
  }

  @Override
  public @NotNull SingleRootFileViewProvider createCopy(@NotNull VirtualFile copy) {
    return new SingleRootFileViewProvider(getManager(), copy, false, getBaseLanguage());
  }

  @Override
  public PsiReference findReferenceAt(int offset) {
    PsiFile psiFile = getPsi(getBaseLanguage());
    return findReferenceAt(psiFile, offset);
  }

  @Override
  public PsiElement findElementAt(int offset) {
    return findElementAt(getPsi(getBaseLanguage()), offset);
  }


  @Override
  public PsiElement findElementAt(int offset, @NotNull Class<? extends Language> lang) {
    if (!ReflectionUtil.isAssignable(lang, getBaseLanguage().getClass())) return null;
    return findElementAt(offset);
  }

  public final void forceCachedPsi(@NotNull PsiFile psiFile) {
    PsiFile prev = PsiVersionedField.set(PSI_FILE, this, myCreationVersion, psiFile);
    if (prev != psiFile && prev instanceof PsiFileEx) {
      DebugUtil.performPsiModification(getClass().getName() + " PSI change", () -> ((PsiFileEx)prev).markInvalidated());
    }
    getManager().getFileManager().setViewProvider(getVirtualFile(), this);
  }

  @Override
  @ApiStatus.Internal
  public void liveVersionChanged(long minVersion) {
    if (myPsiFile instanceof VersionedPayloadMap) {
      PsiVersionedField.cleanUp(PSI_FILE, this, myCreationVersion, minVersion);
    }
  }
}
