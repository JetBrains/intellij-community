// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.facet;

import com.intellij.facet.impl.ui.libraries.FacetLibrariesValidatorImpl;
import com.intellij.facet.mock.MockFacet;
import com.intellij.facet.mock.MockFacetEditorContext;
import com.intellij.facet.mock.MockFacetValidatorsManager;
import com.intellij.facet.ui.FacetEditorContext;
import com.intellij.facet.ui.FacetEditorsFactory;
import com.intellij.facet.ui.libraries.FacetLibrariesValidator;
import com.intellij.facet.ui.libraries.FacetLibrariesValidatorDescription;
import com.intellij.facet.ui.libraries.LibraryInfo;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.roots.OrderEnumerator;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.assertj.core.api.Assertions;
import org.jetbrains.annotations.NonNls;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static com.intellij.facet.FacetTestFixture.facetModuleFixture;
import static com.intellij.facet.FacetTestFixture.facetTestFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class FacetLibrariesValidatorTest {
  private final TestFixture<Module> moduleFixture = facetModuleFixture();
  private final TestFixture<FacetTestFixture> facetFixture = facetTestFixture(moduleFixture);
  private MockFacetValidatorsManager myValidatorsManager;
  private static final LibraryInfo ASSERTJ = new LibraryInfo("assertj.jar", (String)null, null, null, Assertions.class.getName());
  private static final LibraryInfo JUNIT = new LibraryInfo("junit.jar", (String)null, null, null, Test.class.getName());
  private VirtualFile myAssertJJar;
  private VirtualFile myJUnitJar;
  @NonNls private static final String LIB_NAME = "lib";
  private MockFacet myFacet;
  private FacetLibrariesValidatorDescription myDescription;

  @BeforeEach
  public void setUp() {
    FacetTestFixture myFixture = facetFixture.get();
    myValidatorsManager = new MockFacetValidatorsManager();
    myFacet = myFixture.createFacet();
    myAssertJJar = jarOf(Assertions.class);
    myJUnitJar = jarOf(Test.class);
    myDescription = new FacetLibrariesValidatorDescription(LIB_NAME);
  }

  /**
   * Finds the jar on the test classpath. The JPS model points at the local Maven repository,
   * and a Bazel test run does not populate it.
   */
  private static VirtualFile jarOf(Class<?> aClass) {
    String path = PathManager.getJarPathForClass(aClass);
    assertNotNull(path, aClass.getName());
    VirtualFile jar = VirtualFileManager.getInstance().refreshAndFindFileByUrl(VfsUtil.getUrlForLibraryRoot(Path.of(path)));
    assertNotNull(jar, path);
    return jar;
  }


  private FacetLibrariesValidatorImpl createValidator(final LibraryInfo... infos) {
    final FacetEditorContext editorContext = new MockFacetEditorContext(myFacet);
    final FacetEditorsFactory factory = FacetEditorsFactory.getInstance();
    FacetLibrariesValidator validator = factory.createLibrariesValidator(infos, myDescription, editorContext, myValidatorsManager);
    myValidatorsManager.registerValidator(validator);
    myValidatorsManager.validate();
    return (FacetLibrariesValidatorImpl)validator;
  }

  @Test
  public void testEmptyLibrariesList() {
    createValidator();
    assertNoErrors();
  }

  @Test
  public void testShowError() {
    final FacetLibrariesValidator validator = createValidator(ASSERTJ);
    assertError("assertj.jar");

    validator.setRequiredLibraries(LibraryInfo.EMPTY_ARRAY);
    assertNoErrors();

    validator.setRequiredLibraries(new LibraryInfo[]{JUNIT});
    assertError("junit.jar");
  }

  @Test
  public void testAddJars() {
    FacetTestFixture myFixture = facetFixture.get();
    final FacetLibrariesValidatorImpl validator = createValidator(ASSERTJ, JUNIT);
    assertError("");

    ModuleRootModificationUtil.addModuleLibrary(myFixture.getModule(), myAssertJJar.getUrl());
    IndexingTestUtil.waitUntilIndexesAreReady(myFixture.getProject());
    myValidatorsManager.validate();
    assertError("junit");

    ModuleRootModificationUtil.addModuleLibrary(myFixture.getModule(), myJUnitJar.getUrl());
    IndexingTestUtil.waitUntilIndexesAreReady(myFixture.getProject());
    myValidatorsManager.validate();
    validator.onFacetInitialized(myFixture.createFacet());

    final List<VirtualFile> classpath = Arrays.asList(OrderEnumerator.orderEntries(myFixture.getModule()).getClassesRoots());
    assertTrue(classpath.contains(myAssertJJar));
    assertTrue(classpath.contains(myJUnitJar));
  }

  @Test
  public void testUnresolvedLibrary() {
    createValidator(ASSERTJ);
    assertError("assertj.jar");
  }

  @Test
  public void testLibrary() {
    FacetTestFixture myFixture = facetFixture.get();
    PsiTestUtil.addProjectLibrary(myFixture.getModule(), "lib1", myAssertJJar, myJUnitJar);
    createValidator(ASSERTJ, JUNIT);
    assertNoErrors();
  }

  private void assertError(@NonNls String s) {
    assertThat(myValidatorsManager.getErrorMessage()).contains(s);
  }


  private void assertNoErrors() {
    assertSame(null, myValidatorsManager.getErrorMessage());
  }
}
