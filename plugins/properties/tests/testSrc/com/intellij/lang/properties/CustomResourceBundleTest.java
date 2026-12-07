// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.lang.properties;

import com.intellij.lang.properties.psi.PropertiesFile;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.refactoring.move.moveFilesOrDirectories.MoveFilesOrDirectoriesProcessor;
import com.intellij.refactoring.move.moveFilesOrDirectories.MoveFilesOrDirectoriesUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static com.intellij.util.containers.ContainerUtil.map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Dmitry Batkovich
 */
@TestApplication
public class CustomResourceBundleTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    ResourceBundleManager.getInstance(codeInsightFixture.get().getProject()).loadState(new ResourceBundleManagerState());
  }

  @Test
  public void testPropertiesFilesDefaultCombiningToResourceBundle() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final PsiFile file = myFixture.addFileToProject("prop_core_en.properties", "");
    final PsiFile file2 = myFixture.addFileToProject("prop_core_fi.properties", "");
    ReadAction.run(() -> {
      final PropertiesFile propertiesFile = PropertiesImplUtil.getPropertiesFile(file);
      final PropertiesFile propertiesFile2 = PropertiesImplUtil.getPropertiesFile(file2);
      assertNotNull(propertiesFile);
      assertNotNull(propertiesFile2);
      final ResourceBundle bundle = propertiesFile.getResourceBundle();
      final ResourceBundle bundle2 = propertiesFile2.getResourceBundle();
      assertTrue(bundle.equals(bundle2));
      assertThat(bundle.getPropertiesFiles()).hasSize(2);
      assertTrue(bundle.getDefaultPropertiesFile().equals(bundle2.getDefaultPropertiesFile()));
      assertEquals("prop_core", bundle.getBaseName());

      assertNotSame(propertiesFile.getLocale().getLanguage(), propertiesFile.getLocale().getDisplayLanguage());
      assertNotSame(propertiesFile2.getLocale().getLanguage(), propertiesFile2.getLocale().getDisplayLanguage());
    });
  }

  @Test
  public void testPropertiesFileNotAssociatedWhileLanguageCodeNotRecognized() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final PsiFile file = myFixture.addFileToProject("some_property_file.properties", "");
    final PsiFile file2 = myFixture.addFileToProject("some_property_fil.properties", "");
    ReadAction.run(() -> {
      final PropertiesFile propertiesFile = PropertiesImplUtil.getPropertiesFile(file);
      assertNotNull(propertiesFile);
      final ResourceBundle resourceBundle = propertiesFile.getResourceBundle();
      assertThat(resourceBundle.getPropertiesFiles()).hasSize(1);

      final PropertiesFile propertiesFile2 = PropertiesImplUtil.getPropertiesFile(file2);
      assertNotNull(propertiesFile2);
      final ResourceBundle resourceBundle2 = propertiesFile.getResourceBundle();
      assertThat(resourceBundle2.getPropertiesFiles()).hasSize(1);

      assertEquals(PropertiesUtil.DEFAULT_LOCALE, propertiesFile.getLocale());
    });
  }

  @Test
  public void testLanguageCodeNotRecognized() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final PsiFile file = myFixture.addFileToProject("p.properties", "");
    final PsiFile file2 = myFixture.addFileToProject("p_asd.properties", "");

    ReadAction.run(() -> {
      final PropertiesFile propertiesFile = PropertiesImplUtil.getPropertiesFile(file);
      final PropertiesFile propertiesFile2 = PropertiesImplUtil.getPropertiesFile(file2);
      assertNotNull(propertiesFile);
      assertNotNull(propertiesFile2);
      final ResourceBundle bundle = propertiesFile.getResourceBundle();
      final ResourceBundle bundle2 = propertiesFile2.getResourceBundle();
      assertThat(bundle.getPropertiesFiles()).hasSize(1);
      assertThat(bundle2.getPropertiesFiles()).hasSize(1);
      assertEquals("p", bundle.getBaseName());
      assertEquals("p_asd", bundle2.getBaseName());

      final ResourceBundleManager manager = ResourceBundleManager.getInstance(myFixture.getProject());
      List<PropertiesFile> rawBundle = List.of(propertiesFile, propertiesFile2);
      final String suggestedBaseName = PropertiesUtil.getDefaultBaseName(rawBundle);
      assertEquals("p", suggestedBaseName);
      manager.combineToResourceBundle(rawBundle, suggestedBaseName);

      assertEquals("asd", propertiesFile2.getLocale().getLanguage());
    });
  }

  @Test
  public void testCombineToCustomResourceBundleAndDissociateAfter() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final PsiFile psiFile = myFixture.addFileToProject("resources-dev/my-app-dev.properties", "");
    final PsiFile psiFile2 = myFixture.addFileToProject("resources-prod/my-app-prod.properties", "");
    final PropertiesFile file = ReadAction.computeBlocking(() -> PropertiesImplUtil.getPropertiesFile(psiFile));
    final PropertiesFile file2 = ReadAction.computeBlocking(() -> PropertiesImplUtil.getPropertiesFile(psiFile2));
    assertNotNull(file);
    assertNotNull(file2);
    final ResourceBundleManager resourceBundleBaseNameManager = ResourceBundleManager.getInstance(myFixture.getProject());
    final String newBaseName = "my-app";
    final ResourceBundle resourceBundle = ReadAction.computeBlocking(() -> {
      assertThat(file.getResourceBundle().getPropertiesFiles()).hasSize(1);
      assertThat(file2.getResourceBundle().getPropertiesFiles()).hasSize(1);

      resourceBundleBaseNameManager.combineToResourceBundle(Arrays.asList(file, file2), newBaseName);
      final ResourceBundle bundle = file.getResourceBundle();
      assertEquals(2, bundle.getPropertiesFiles().size());
      assertEquals(newBaseName, bundle.getBaseName());
      return bundle;
    });

    EdtTestUtil.runInEdtAndWait(() -> resourceBundleBaseNameManager.dissociateResourceBundle(resourceBundle));
    ReadAction.run(() -> {
      assertThat(file.getResourceBundle().getPropertiesFiles()).hasSize(1);
      assertThat(file2.getResourceBundle().getPropertiesFiles()).hasSize(1);
    });
  }

  @Test
  public void testCustomResourceBundleFilesMovedOrDeleted() throws IOException {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final PsiFile psiFile = myFixture.addFileToProject("resources-dev/my-app-dev.properties", "");
    final PsiFile psiFile2 = myFixture.addFileToProject("resources-dev/my-app-test.properties", "");
    final PsiFile psiFile3 = myFixture.addFileToProject("resources-prod/my-app-prod.properties", "");
    final PropertiesFile file = ReadAction.computeBlocking(() -> PropertiesImplUtil.getPropertiesFile(psiFile));
    final PropertiesFile file2 = ReadAction.computeBlocking(() -> PropertiesImplUtil.getPropertiesFile(psiFile2));
    final PropertiesFile file3 = ReadAction.computeBlocking(() -> PropertiesImplUtil.getPropertiesFile(psiFile3));
    assertNotNull(file);
    assertNotNull(file2);
    assertNotNull(file3);
    final ResourceBundleManager resourceBundleBaseNameManager = ResourceBundleManager.getInstance(myFixture.getProject());
    ReadAction.run(() -> {
      assertThat(file.getResourceBundle().getPropertiesFiles()).hasSize(1);
      assertThat(file2.getResourceBundle().getPropertiesFiles()).hasSize(1);
      assertThat(file3.getResourceBundle().getPropertiesFiles()).hasSize(1);
      resourceBundleBaseNameManager.combineToResourceBundle(Arrays.asList(file, file2, file3), "my-app");

      assertThat(file.getResourceBundle().getPropertiesFiles()).hasSize(3);
    });

    final VirtualFile newVirtualDir = myFixture.getTempDirFixture().findOrCreateDir("new-resources-dir");
    final PsiDirectory newDir = ReadAction.computeBlocking(() -> PsiManager.getInstance(myFixture.getProject()).findDirectory(newVirtualDir));
    EdtTestUtil.runInEdtAndWait(
      () -> new MoveFilesOrDirectoriesProcessor(myFixture.getProject(), new PsiElement[] {file2.getContainingFile()}, newDir, false, false, null, null).run());

    assertTrue(ReadAction.computeBlocking(() -> file3.getContainingFile().isValid())); //TODO make sure file3 is re-validated before removing, see IJPL-241524

    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> file3.getContainingFile().delete());


    ReadAction.run(() -> assertThat(file.getResourceBundle().getPropertiesFiles()).hasSize(2));

    final ResourceBundleManagerState state = ResourceBundleManager.getInstance(myFixture.getProject()).getState();
    assertNotNull(state);
    assertThat(state.getCustomResourceBundles()).hasSize(1);
    assertThat(state.getCustomResourceBundles().get(0).getFileUrls()).hasSize(2);
  }

  @Test
  public void testSuggestedCustomResourceBundleName() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final PsiFile file = myFixture.addFileToProject("Base_Page.properties", "");
    final PsiFile file2 = myFixture.addFileToProject("Base_Page_en.properties", "");
    final String baseName = ReadAction.computeBlocking(
      () -> PropertiesUtil.getDefaultBaseName(map(Arrays.asList(file, file2), psiFile -> PropertiesImplUtil.getPropertiesFile(file))));
    assertEquals("Base_Page", baseName);
  }

  @Test
  public void testResourceBundleManagerUpdatesProperlyWhileDirRemoval() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("qwe/asd/p.properties", "");
    final PsiFile file = myFixture.addFileToProject("qwe/asd/p_en.properties", "");
    final PropertiesFile propertiesFile = ReadAction.computeBlocking(() -> PropertiesImplUtil.getPropertiesFile(file));
    assertNotNull(propertiesFile);
    final ResourceBundleManager resourceBundleManager = ResourceBundleManager.getInstance(myFixture.getProject());
    final ResourceBundle resourceBundle = ReadAction.computeBlocking(() -> propertiesFile.getResourceBundle());
    EdtTestUtil.runInEdtAndWait(() -> resourceBundleManager.dissociateResourceBundle(resourceBundle));

    final PsiFile psiFile1 = myFixture.addFileToProject("qwe1/asd1/p.properties", "");
    final PsiFile psiFile2 = myFixture.addFileToProject("qwe1/asd1/p_abc.properties", "");
    final PropertiesFile propFile1 = ReadAction.computeBlocking(() -> PropertiesImplUtil.getPropertiesFile(psiFile1));
    final PropertiesFile propFile2 = ReadAction.computeBlocking(() -> PropertiesImplUtil.getPropertiesFile(psiFile2));
    assertNotNull(propFile1);
    assertNotNull(propFile2);
    resourceBundleManager.combineToResourceBundle(List.of(propFile1, propFile2), "p");

    final PsiFile someFile = myFixture.addFileToProject("to_remove/asd.txt", "");
    final PsiDirectory toRemove = ReadAction.computeBlocking(() -> someFile.getParent());
    assertNotNull(toRemove);
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), toRemove::delete);

    final ResourceBundleManagerState state = resourceBundleManager.getState();
    assertNotNull(state);
    assertThat(state.getCustomResourceBundles()).hasSize(1);
    assertThat(state.getDissociatedFiles()).hasSize(2);

    final PsiDirectory directory = ReadAction.computeBlocking(() -> propertiesFile.getParent().getParent());
    assertNotNull(directory);
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), directory::delete);

    assertThat(state.getCustomResourceBundles()).hasSize(1);
    assertThat(state.getDissociatedFiles()).hasSize(0);

    final PsiDirectory directory1 = ReadAction.computeBlocking(() -> propFile1.getParent().getParent());
    assertNotNull(directory1);
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), directory1::delete);

    assertThat(state.getCustomResourceBundles()).hasSize(0);
    assertThat(state.getDissociatedFiles()).hasSize(0);
  }

  @Test
  public void testResourceBundleManagerUpdatesProperlyWhileDirMove() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final PsiFile psiFile1 = myFixture.addFileToProject("qwe/p.properties", "");
    final PsiFile psiFile2 = myFixture.addFileToProject("qwe/p_abc.properties", "");
    final PropertiesFile propFile1 = ReadAction.computeBlocking(() -> PropertiesImplUtil.getPropertiesFile(psiFile1));
    final PropertiesFile propFile2 = ReadAction.computeBlocking(() -> PropertiesImplUtil.getPropertiesFile(psiFile2));
    assertNotNull(propFile1);
    assertNotNull(propFile2);
    myFixture.addFileToProject("qwe/q.properties", "");
    final PsiFile psiFile = myFixture.addFileToProject("qwe/q_fr.properties", "");
    final PropertiesFile propertiesFile = ReadAction.computeBlocking(() -> PropertiesImplUtil.getPropertiesFile(psiFile));
    assertNotNull(propertiesFile);
    ReadAction.run(() -> assertThat(propertiesFile.getResourceBundle().getPropertiesFiles()).hasSize(2));

    final ResourceBundleManager resourceBundleManager = ResourceBundleManager.getInstance(myFixture.getProject());
    resourceBundleManager.combineToResourceBundle(List.of(propFile1, propFile2), "p");
    final ResourceBundle resourceBundle = ReadAction.computeBlocking(() -> propertiesFile.getResourceBundle());
    EdtTestUtil.runInEdtAndWait(() -> resourceBundleManager.dissociateResourceBundle(resourceBundle));
    ReadAction.run(() -> {
      assertThat(propertiesFile.getResourceBundle().getPropertiesFiles()).hasSize(1);
      assertThat(propFile2.getResourceBundle().getPropertiesFiles()).hasSize(2);
    });

    final PsiFile tempFile = myFixture.addFileToProject("asd/temp.txt", "");
    final PsiDirectory toMove = ReadAction.computeBlocking(() -> tempFile.getParent());
    assertNotNull(toMove);
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> MoveFilesOrDirectoriesUtil.doMoveDirectory(propFile1.getParent(), toMove));

    ReadAction.run(() -> {
      final PsiDirectory movedDir = toMove.findSubdirectory("qwe");
      assertNotNull(movedDir);

      final PropertiesFile newPropFile1 = PropertiesImplUtil.getPropertiesFile(movedDir.findFile("p.properties"));
      assertNotNull(newPropFile1);
      assertThat(newPropFile1.getResourceBundle().getPropertiesFiles()).hasSize(2);

      final PropertiesFile newPropertiesFile = PropertiesImplUtil.getPropertiesFile(movedDir.findFile("q_fr.properties"));
      assertNotNull(newPropertiesFile);
      assertThat(newPropertiesFile.getResourceBundle().getPropertiesFiles()).hasSize(1);
    });
  }
}
