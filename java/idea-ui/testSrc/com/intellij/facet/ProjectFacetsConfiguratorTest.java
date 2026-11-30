// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package com.intellij.facet;

import com.intellij.facet.impl.ProjectFacetsConfigurator;
import com.intellij.facet.impl.ui.FacetEditorImpl;
import com.intellij.facet.mock.MockFacet;
import com.intellij.facet.mock.MockFacetEditorContext;
import com.intellij.facet.mock.MockFacetEditorTab;
import com.intellij.facet.ui.FacetEditorContext;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.Module;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static com.intellij.facet.FacetTestFixture.facetModuleFixture;
import static com.intellij.facet.FacetTestFixture.facetTestFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ProjectFacetsConfiguratorTest {
  private static final TestFixture<Module> moduleFixture = facetModuleFixture();
  private final TestFixture<FacetTestFixture> facetFixture = facetTestFixture(moduleFixture);

  @Test
  public void testAddFacet() {
    FacetTestFixture myFixture = facetFixture.get();
    final ProjectFacetsConfigurator configurator = createConfigurator();
    assertFalse(configurator.getFacetModel(myFixture.getModule()) instanceof ModifiableFacetModel);

    final ModifiableFacetModel modifiableModel = configurator.getOrCreateModifiableModel(myFixture.getModule());
    assertSame(modifiableModel, configurator.getOrCreateModifiableModel(myFixture.getModule()));
    assertSame(modifiableModel, configurator.getFacetModel(myFixture.getModule()));

    assertFalse(configurator.isModified());
    final MockFacet facet = myFixture.createFacet();
    configurator.addFacetInfo(facet);
    modifiableModel.addFacet(facet);
    assertTrue(configurator.isModified());

    WriteAction.runAndWait(() -> configurator.commitFacets());
    assertFalse(configurator.isModified());

    final FacetModel model = configurator.getFacetModel(myFixture.getModule());
    assertFalse(model instanceof ModifiableFacetModel);
    assertSame(facet, assertThat(model.getAllFacets()).singleElement().actual());
  }

  @Test
  public void testEditFacetConfiguration() throws Exception {
    FacetTestFixture myFixture = facetFixture.get();
    final MockFacet facet = myFixture.addFacet();
    facet.getConfiguration().setData("239");

    final ProjectFacetsConfigurator configurator = createConfigurator();
    configurator.addFacetInfo(facet);
    final FacetEditorImpl editor = configurator.getOrCreateEditor(facet);
    assertSame(editor, configurator.getOrCreateEditor(facet));

    assertFalse(editor.isModified());
    final MockFacetEditorTab editorTab = facet.getConfiguration().getEditor();
    assertEquals("239", editorTab.getDataTextField());

    editorTab.setDataTextField("a");
    assertTrue(editor.isModified());

    configurator.applyEditors();
    assertEquals("a", facet.getConfiguration().getData());
    configurator.disposeEditors();
    assertNull(editorTab.getDataTextField());

  }

  private static ProjectFacetsConfigurator createConfigurator() {
    return new ProjectFacetsConfigurator(null, null) {
      @Override
      protected FacetEditorContext createContext(final @NotNull Facet facet, final @Nullable FacetEditorContext parentContext) {
        return new MockFacetEditorContext(facet);
      }
    };
  }
}
