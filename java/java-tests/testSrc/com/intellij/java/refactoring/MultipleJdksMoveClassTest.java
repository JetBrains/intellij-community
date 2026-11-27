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

package com.intellij.java.refactoring;

import com.intellij.JavaTestUtil;
import com.intellij.codeInsight.EditorInfo;
import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.LanguageLevelModuleExtension;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiPackage;
import com.intellij.refactoring.move.moveFilesOrDirectories.MoveFilesOrDirectoriesProcessor;
import com.intellij.refactoring.util.RefactoringConflictsUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.usageView.UsageInfo;
import com.intellij.util.containers.MultiMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class MultipleJdksMoveClassTest {
  private final TestFixture<HeavyJavaCodeInsightFixture> heavyFixture =
    heavyJavaCodeInsightFixture(JavaTestUtil.getJavaTestDataPath() + "/refactoring/multipleJdks");
  private HeavyJavaCodeInsightFixture myFixture;
  private VirtualFile myTempDir;

  @BeforeEach
  void setUp() {
    myFixture = heavyFixture.get();
    myTempDir = myFixture.createTempVirtualDir();
    Module java7Module = myFixture.createModule("java7");
    Module java8Module = myFixture.createModule("java8");
    setUpModule(java7Module, IdeaTestUtil.getMockJdk17(), LanguageLevel.JDK_1_7, "java7");
    setUpModule(java8Module, IdeaTestUtil.getMockJdk18(), LanguageLevel.JDK_1_8, "java8");
  }

  private void setUpModule(Module module, Sdk jdk, LanguageLevel languageLevel, String contentDir) {
    ModuleRootModificationUtil.updateModel(module, model -> {
      model.getModuleExtension(LanguageLevelModuleExtension.class).setLanguageLevel(languageLevel);
      WriteAction.runAndWait(() -> ProjectJdkTable.getInstance().addJdk(jdk, myFixture.getProject()));
      model.setSdk(jdk);
      String contentUrl = myTempDir.getUrl() + "/" + contentDir;
      model.addContentEntry(contentUrl).addSourceFolder(contentUrl, false);
    });
  }

  @Test
  public void testConflictStringUsage() {
    Map<VirtualFile, EditorInfo> editorInfos = myFixture.copyFilesFillingEditorInfos("", myTempDir, "java7/p/Main.java", "java8/p/Foo.java");
    List<VirtualFile> copies = List.copyOf(editorInfos.keySet());
    myFixture.openEditors(Map.of(copies.get(0), editorInfos.get(copies.get(0))));
    IndexingTestUtil.waitUntilIndexesAreReady(myFixture.getProject());
    final MultiMap<PsiElement, String> conflicts = new MultiMap<>();
    ReadAction.runBlocking(() -> {
      PsiFile main = myFixture.getPsiManager().findFile(copies.get(0));
      PsiFile foo = myFixture.getPsiManager().findFile(copies.get(1));
      RefactoringConflictsUtil.getInstance().analyzeModuleConflicts(main.getProject(), Collections.singletonList(main),
                                                                    UsageInfo.EMPTY_ARRAY, foo.getVirtualFile(), conflicts);
    });

    assertThat(conflicts.keySet()).isEmpty();
  }

  @Test
  public void testMoveBetweenDifferentLanguageLevels() throws IOException {
    VirtualFile srcFile = VfsTestUtil.createFile(myTempDir, "java7/p/Some.java", "package p; class Some {}");

    VirtualFile dst = VfsTestUtil.createDir(myTempDir, "java8/p2");
    IndexingTestUtil.waitUntilIndexesAreReady(myFixture.getProject());
    PsiDirectory srcDir = ReadAction.computeBlocking(() -> myFixture.getPsiManager().findFile(srcFile).getContainingDirectory());
    PsiDirectory[] dstDirectories = ReadAction.computeBlocking(() -> {
      PsiPackage dstPackage = JavaPsiFacade.getInstance(myFixture.getProject()).findPackage("p2");
      assertNotNull(dstPackage);
      return dstPackage.getDirectories();
    });
    assertThat(dstDirectories).hasSize(1);

    EdtTestUtil.runInEdtAndWait(() -> {
      new MoveFilesOrDirectoriesProcessor(myFixture.getProject(), new PsiElement[]{srcDir}, dstDirectories[0],
                                          true, true, null, null).run();
      FileDocumentManager.getInstance().saveAllDocuments();
    });

    assertEquals("package p2.p; class Some {}", VfsUtilCore.loadText(dst.findChild("p").findChild("Some.java")));
  }
}
