package com.jetbrains.python.fixture;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.PsiReference;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.impl.PyBuiltinCache;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public abstract class PyCommonResolveTestCase extends PythonCommonTestCase {
  @NonNls protected static final String MARKER = "<ref>";

  protected PsiReference configureByFile(final String filePath) {
    VirtualFile testDataRoot = myFixture.getTestDataRoot();
    assertNotNull(testDataRoot);
    final VirtualFile file = testDataRoot.findFileByRelativePath(filePath);
    assertNotNull(file);

    String fileText;
    try {
      fileText = StringUtil.convertLineSeparators(VfsUtilCore.loadText(file));
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
    int offset = fileText.indexOf(MARKER);
    assertTrue(offset >= 0);
    fileText = fileText.substring(0, offset) + fileText.substring(offset + MARKER.length());
    final String finalFileText = fileText;
    myFixture.configureByText(new File(filePath).getName(), finalFileText);
    return ReadAction.computeBlocking(() -> myFixture.getFile().findReferenceAt(offset));
  }

  protected abstract PsiElement doResolve();

  protected <T extends PsiElement> T assertResolvesTo(final LanguageLevel langLevel, final Class<T> aClass, final String name) {
    final Ref<T> result = new Ref<>();

    runWithLanguageLevel(
      langLevel,
      () -> result.set(assertResolvesTo(aClass, name, null))
    );

    return result.get();
  }

  protected <T extends PsiElement> T assertResolvesTo(final Class<T> aClass, final String name) {
    return assertResolvesTo(aClass, name, null);
  }

  protected void assertNotResolved() {
    assertNull(doResolve());
  }

  protected <T extends PsiElement> T assertResolvesTo(final Class<T> aClass,
                                                      final String name,
                                                      String containingFilePath) {
    final PsiElement element;
    try {
      element = doResolve();
    }
    catch (Exception e) {
      throw new RuntimeException(e);
    }
    return assertResolveResult(element, aClass, name, containingFilePath);
  }

  protected void assertUnresolved() {
    final PsiElement element;
    try {
      element = doResolve();
    }
    catch (Exception e) {
      throw new RuntimeException(e);
    }
    assertNull(element);
  }

  public static <T extends PsiElement> T assertResolveResult(PsiElement element,
                                                             Class<T> aClass,
                                                             String name) {
    return assertResolveResult(element, aClass, name, null);
  }

  public static <T extends PsiElement> T assertResolveResult(PsiElement element,
                                                             Class<T> aClass,
                                                             String name,
                                                             @Nullable String containingFilePath) {
    assertInstanceOf(element, aClass);
    // The name and the file of a PSI element need a read action off the EDT.
    ReadAction.runBlocking(() -> {
      assertEquals(name, ((PsiNamedElement)element).getName());
      if (containingFilePath != null) {
        VirtualFile virtualFile = element.getContainingFile().getVirtualFile();
        // TODO: find places where it is crucial [utikeev] and support in analysis tool
        //if (virtualFile.getFileSystem() instanceof TempFileSystem) {
        //  assertEquals(containingFilePath, virtualFile.getPath());
        //}
        //else {
        //  assertEquals(containingFilePath, virtualFile.getName());
        //}
        assertEquals(containingFilePath, virtualFile.getName());
      }
    });
    return (T)element;
  }

  public static int findMarkerOffset(final PsiFile psiFile) {
    // TODO: harmonize with CythonResolveTest synax
    // TODO: check and fix work with single letter identifiers
    Document document = PsiDocumentManager.getInstance(psiFile.getProject()).getDocument(psiFile);
    assert document != null;
    int offset = -1;
    for (int i = 1; i < document.getLineCount(); i++) {
      int lineStart = document.getLineStartOffset(i);
      int lineEnd = document.getLineEndOffset(i);
      final int index = document.getCharsSequence().subSequence(lineStart, lineEnd).toString().indexOf("<ref>");
      if (index > 0) {
        offset = document.getLineStartOffset(i - 1) + index;
      }
    }
    assertTrue(offset >= 0, "<ref> in test file not found");
    return offset;
  }

  @NotNull
  public static PsiReference findReferenceByMarker(PsiFile psiFile) {
    final PsiReference ref = ReadAction.computeBlocking(() -> psiFile.findReferenceAt(findMarkerOffset(psiFile)));
    assertNotNull(ref, "No reference found at <ref> position");
    return ref;
  }

  protected static void assertIsBuiltin(@Nullable PsiElement element) {
    assertNotNull(element);
    assertTrue(ReadAction.computeBlocking(() -> PyBuiltinCache.getInstance(element).isBuiltin(element)));
  }
}
