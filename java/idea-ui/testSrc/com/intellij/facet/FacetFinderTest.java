// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.facet;

import com.intellij.facet.mock.MockFacet;
import com.intellij.facet.mock.MockFacetType;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;

import static com.intellij.facet.FacetTestFixture.facetModuleFixture;
import static com.intellij.facet.FacetTestFixture.facetTestFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

@TestApplication
public class FacetFinderTest {
  private static final TestFixture<Module> moduleFixture = facetModuleFixture();
  private final TestFixture<FacetTestFixture> facetFixture = facetTestFixture(moduleFixture);
  private FacetFinder myFacetFinder;

  @BeforeEach
  public void setUp() {
    FacetTestFixture myFixture = facetFixture.get();
    myFacetFinder = FacetFinder.getInstance(myFixture.getProject());
  }

  @Test
  public void testAddRemoveRoot() {
    FacetTestFixture myFixture = facetFixture.get();
    final MockFacet mockFacet = myFixture.addFacet();
    final VirtualFile configFile = findFile("config.xml");

    assertNull(findFacet(configFile));
    mockFacet.addRoot(configFile);
    assertSame(mockFacet, findFacet(configFile));
    assertNull(myFacetFinder.findFacet(configFile, new FacetTypeId<MockFacet>("mock")));

    final VirtualFile root = findFile("dir");
    mockFacet.addRoot(root);
    assertSame(mockFacet, findFacet(findFile("dir/file.txt")));

    mockFacet.removeRoot(configFile);
    assertNull(findFacet(configFile));
    assertSame(mockFacet, findFacet(findFile("dir/file.txt")));

    mockFacet.removeRoot(root);
    assertNull(findFacet(findFile("dir/file.txt")));
  }

  @Test
  public void testAddRemoveFacet() {
    FacetTestFixture myFixture = facetFixture.get();
    final VirtualFile configFile = findFile("config.xml");

    final MockFacet facet = myFixture.createFacet();
    facet.addRoot(configFile);

    assertNull(findFacet(configFile));
    myFixture.addFacet(facet);
    assertSame(facet, findFacet(configFile));

    myFixture.removeFacet(facet);
    assertNull(findFacet(configFile));
  }

  @Test
  public void testAddRemoveModule() throws Exception {
    FacetTestFixture myFixture = facetFixture.get();
    VirtualFile file = findFile("../module/src/pack/MyClass.java");

    assertThat(findFacet(file)).isNull();
    File imlFile = PathManagerEx.findFileUnderCommunityHome("java/java-tests/testData/facet/module/MyFacetModule.iml");
    Module module = WriteAction.computeAndWait(() -> ModuleManager.getInstance(myFixture.getProject()).loadModule(imlFile.toPath()));
    MockFacet facet = findFacet(file);
    assertThat(facet).isNotNull();
    assertSame(module, facet.getModule());

    WriteAction.runAndWait(() -> ModuleManager.getInstance(myFixture.getProject()).disposeModule(module));
    assertNull(findFacet(file));
  }

  private MockFacet findFacet(final VirtualFile root) {
    return myFacetFinder.findFacet(root, MockFacetType.ID);
  }

  private static VirtualFile findFile(final String path) {
    final File file = new File(PathManagerEx.getTestDataPath(), "facet/findByFile/" + path);
    final VirtualFile virtualFile = StandardFileSystems.local().findFileByPath(file.getAbsolutePath());
    assertNotNull(virtualFile);
    return virtualFile;
  }
}
