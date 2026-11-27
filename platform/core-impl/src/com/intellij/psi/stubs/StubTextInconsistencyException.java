// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.stubs;

import com.intellij.openapi.diagnostic.Attachment;
import com.intellij.openapi.diagnostic.ExceptionWithAttachments;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.FileViewProvider;
import com.intellij.psi.PsiFile;
import com.intellij.psi.impl.DebugUtil;
import com.intellij.psi.impl.FreeThreadedFileViewProvider;
import com.intellij.psi.impl.source.PsiFileImpl;
import com.intellij.psi.stubs.StubInconsistencyReporter.InconsistencyType;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.indexing.FileContentImpl;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class StubTextInconsistencyException extends RuntimeException implements ExceptionWithAttachments {
  private final String myStubsFromText;
  private final String myStubsFromPsi;
  private final String myFileName;
  private final String myFileText;

  private StubTextInconsistencyException(String message, String fileName, CharSequence fileText,
                                         List<PsiFileStub<?>> fromText, List<PsiFileStub<?>> fromPsi) {
    super(message);
    myStubsFromText = StringUtil.join(fromText, DebugUtil::stubTreeToString, "\n");
    myStubsFromPsi = StringUtil.join(fromPsi, DebugUtil::stubTreeToString, "\n");
    myFileName = fileName;
    myFileText = fileText.toString();
  }

  public @NotNull String getStubsFromText() {
    return myStubsFromText;
  }

  public @NotNull String getStubsFromPsi() {
    return myStubsFromPsi;
  }

  @Override
  public Attachment @NotNull [] getAttachments() {
    return new Attachment[]{
      new Attachment(myFileName, myFileText),
      new Attachment("stubsRestoredFromText.txt", myStubsFromText),
      new Attachment("stubsFromExistingPsi.txt", myStubsFromPsi)};
  }

  /**
   * Recommended method for plugins
   */
  @SuppressWarnings("unused")
  public static void checkStubTextConsistency(@NotNull PsiFile file) {
    checkStubTextConsistency(file, null);
  }

  /**
   * `reason` parameter is used for tracking statistic of the errors' sources.
   * {@code null}  is recommended values for callers outside IntelliJ repository.
   * <p/>
   * On an inconsistency, requests the stub recovery when the application provides {@link StubRecoveryService} and then throws.
   * The caller does not request it again.
   */
  public static void checkStubTextConsistency(@NotNull PsiFile file,
                                              @Nullable StubInconsistencyReporter.SourceOfCheck reason)
    throws StubTextInconsistencyException {
    PsiUtilCore.ensureValid(file);

    FileViewProvider viewProvider = file.getViewProvider();
    if (viewProvider instanceof FreeThreadedFileViewProvider || viewProvider.getVirtualFile() instanceof LightVirtualFile) {
      return;
    }

    PsiFile bindingRoot = viewProvider.getStubBindingRoot();
    if (!(bindingRoot instanceof PsiFileImpl)) {
      return;
    }

    LanguageStubDescriptor stubDescriptor = ((PsiFileImpl)bindingRoot).getStubDescriptor();
    if (stubDescriptor == null || !stubDescriptor.getStubDefinition().shouldBuildStubFor(viewProvider.getVirtualFile())) {
      return;
    }

    CharSequence fileText = viewProvider.getContents();
    List<PsiFileStub<?>> fromText = restoreStubsFromText(viewProvider, fileText);

    List<PsiFileStub<?>> fromPsi = ContainerUtil
      .map(StubTreeBuilder.getStubbedRootDescriptors(viewProvider), p -> ((PsiFileImpl)p.getSecond()).calcStubTree().getRoot());

    if (fromPsi.size() != fromText.size()) {
      reportInconsistency(file, reason, InconsistencyType.DifferentNumberOfPsiTrees);
      throw new StubTextInconsistencyException("Inconsistent stub roots: " +
                                               "PSI says it's " + ContainerUtil.map(fromPsi, s -> s.getElementType()) +
                                               " but re-parsing the text gives " + ContainerUtil.map(fromText, s -> s.getElementType()),
                                               file.getName(), fileText, fromText, fromPsi);
    }

    for (int i = 0; i < fromPsi.size(); i++) {
      PsiFileStub<?> psiStub = fromPsi.get(i);
      PsiFileStub<?> textStub = fromText.get(i);
      if (!DebugUtil.stubTreeToString(psiStub).equals(DebugUtil.stubTreeToString(textStub))) {
        reportInconsistency(file, reason, InconsistencyType.MismatchingPsiTree);
        throw new StubTextInconsistencyException("Stub is inconsistent with text in " + file.getLanguage(),
                                                 file.getName(), fileText, fromText, fromPsi);
      }
    }
  }

  private static void reportInconsistency(@NotNull PsiFile file,
                                          @Nullable StubInconsistencyReporter.SourceOfCheck reason,
                                          @NotNull InconsistencyType inconsistencyType) {
    StubInconsistencyReporter.getInstance().reportStubInconsistencyBetweenPsiAndText(file.getProject(), reason, inconsistencyType);
    StubRecoveryService recovery = StubRecoveryService.getInstanceOrNull();
    if (recovery != null) {
      recovery.scheduleReindexing(file.getProject(), file.getViewProvider().getVirtualFile(),
                                  StubRecoveryExtraStep.DROP_PSI_CACHES, StubRecoveryExtraStep.REPARSE_FILE);
    }
  }

  private static @NotNull List<PsiFileStub<?>> restoreStubsFromText(FileViewProvider viewProvider, CharSequence fileText) {
    Project project = viewProvider.getManager().getProject();
    FileContentImpl fc = (FileContentImpl)FileContentImpl.createByText(viewProvider.getVirtualFile(), fileText, project);
    fc.setProject(project);
    PsiFileStubImpl<?> copyTree = (PsiFileStubImpl<?>)StubTreeBuilder.buildStubTree(fc);
    return copyTree == null ? Collections.emptyList() : Arrays.asList(copyTree.getStubRoots());
  }
}
