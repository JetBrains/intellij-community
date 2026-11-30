// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.facet;

import com.intellij.facet.mock.MockFacet;
import com.intellij.facet.mock.MockFacetConfiguration;
import com.intellij.facet.mock.MockFacetType;
import com.intellij.facet.mock.MockSubFacetType;
import com.intellij.idea.TestFor;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.EmptyModuleType;
import com.intellij.openapi.module.ModifiableModuleModel;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.roots.ModuleRootEvent;
import com.intellij.openapi.roots.ModuleRootListener;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.File;

import static com.intellij.facet.FacetTestFixture.facetModuleFixture;
import static com.intellij.facet.FacetTestFixture.facetTestFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.disposableFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class FacetManagerTest {
  private static final TestFixture<Module> moduleFixture = facetModuleFixture();
  private final TestFixture<FacetTestFixture> facetFixture = facetTestFixture(moduleFixture);
  private final TestFixture<Disposable> testRootDisposable = disposableFixture();

  @Test
  public void testAddDeleteFacet() {
    FacetTestFixture myFixture = facetFixture.get();
    myFixture.getProject().getMessageBus().connect(testRootDisposable.get()).subscribe(ModuleRootListener.TOPIC, new ModuleRootListener() {
      @Override
      public void rootsChanged(@NotNull ModuleRootEvent event) {
        fail("rootsChanged must not be called on change of facets");
      }
    });
    final FacetManager manager = myFixture.getFacetManager();
    assertEquals(0, manager.getAllFacets().length);
    assertEquals(0, manager.getFacetsByType(MockFacetType.ID).size());
    assertNull(manager.getFacetByType(MockFacetType.ID));

    ModifiableFacetModel model = manager.createModifiableModel();
    final MockFacet facet = myFixture.createFacet();
    model.addFacet(facet);
    assertTrue(model.isNewFacet(facet));

    assertEquals(0, manager.getAllFacets().length);
    assertSame(facet, assertThat(model.getAllFacets()).singleElement().actual());
    assertSame(facet, assertThat(model.getFacetsByType(MockFacetType.ID)).singleElement().actual());
    assertFalse(facet.isInitialized());

    myFixture.commit(model);
    assertTrue(facet.isInitialized());
    assertSame(facet, assertThat(manager.getAllFacets()).singleElement().actual());
    assertSame(facet, assertThat(manager.getFacetsByType(MockFacetType.ID)).singleElement().actual());

    model = manager.createModifiableModel();
    assertFalse(model.isNewFacet(facet));
    model.removeFacet(facet);
    assertFalse(facet.isDisposed());
    assertFalse(model.isNewFacet(facet));
    myFixture.commit(model);
    assertEquals(0, manager.getAllFacets().length);
    assertEquals(0, manager.getFacetsByType(MockFacetType.ID).size());
    assertTrue(facet.isDisposed());
  }

  @Test
  public void testAddFacetToNotYetCommittedModule() {
    FacetTestFixture myFixture = facetFixture.get();
    ModifiableModuleModel moduleModel = ModuleManager.getInstance(myFixture.getProject()).getModifiableModel();
    Module newModule = moduleModel.newModule(new File(myFixture.getProject().getBasePath(), "new.iml").toPath(), EmptyModuleType.EMPTY_MODULE);
    FacetManager manager = FacetManager.getInstance(newModule);
    assertNull(manager.getFacetByType(MockFacetType.ID));

    ModifiableFacetModel model = manager.createModifiableModel();
    final MockFacet facet = new MockFacet(newModule, "mock");
    model.addFacet(facet);
    assertSame(facet, assertThat(model.getAllFacets()).singleElement().actual());
    assertSame(facet, assertThat(model.getFacetsByType(MockFacetType.ID)).singleElement().actual());
    myFixture.commit(model);
    assertSame(facet, assertThat(manager.getAllFacets()).singleElement().actual());
    assertSame(facet, assertThat(manager.getFacetsByType(MockFacetType.ID)).singleElement().actual());

    WriteAction.runAndWait(() -> moduleModel.commit());
    assertSame(facet, assertThat(manager.getAllFacets()).singleElement().actual());
    assertSame(facet, assertThat(manager.getFacetsByType(MockFacetType.ID)).singleElement().actual());
  }

  @Test
  public void testAddRemoveSubFacet() {
    FacetTestFixture myFixture = facetFixture.get();
    final MockFacet mockFacet = myFixture.addFacet();
    assertNull(myFixture.getFacetManager().getFacetByType(mockFacet, MockSubFacetType.ID));
    assertNull(myFixture.getFacetManager().getFacetByType(mockFacet, MockFacetType.ID));

    final Facet subFacet = myFixture.addSubFacet(mockFacet, "sub");
    assertSame(subFacet, myFixture.getFacetManager().getFacetByType(mockFacet, MockSubFacetType.ID));
    assertNull(myFixture.getFacetManager().getFacetByType(mockFacet, MockFacetType.ID));

    ModifiableFacetModel model = myFixture.getFacetManager().createModifiableModel();
    model.removeFacet(subFacet);
    myFixture.commit(model);

    assertNull(myFixture.getFacetManager().getFacetByType(MockSubFacetType.ID));
    assertSame(mockFacet, myFixture.getFacetManager().getFacetByType(MockFacetType.ID));

    model = myFixture.getFacetManager().createModifiableModel();
    model.removeFacet(mockFacet);
    myFixture.commit(model);
    assertNull(myFixture.getFacetManager().getFacetByType(MockFacetType.ID));
  }

  @Test
  public void testTwoSubFacets() {
    FacetTestFixture myFixture = facetFixture.get();
    MockFacet mockFacet = myFixture.addFacet();
    Facet<?> subFacet1 = myFixture.addSubFacet(mockFacet, "sub1");
    Facet<?> subFacet2 = myFixture.addSubFacet(mockFacet, "sub2");
    assertThat(myFixture.getFacetManager().getFacetsByType(mockFacet, MockSubFacetType.ID)).containsExactlyInAnyOrder(subFacet1, subFacet2);

    ModifiableFacetModel model = myFixture.getFacetManager().createModifiableModel();
    model.removeFacet(subFacet1);
    myFixture.commit(model);

    assertThat(myFixture.getFacetManager().getFacetsByType(mockFacet, MockSubFacetType.ID)).containsExactlyInAnyOrder(subFacet2);
    assertThat(myFixture.getFacetManager().getFacetsByType(MockSubFacetType.ID)).containsExactlyInAnyOrder(subFacet2);

    model = myFixture.getFacetManager().createModifiableModel();
    model.removeFacet(mockFacet);
    myFixture.commit(model);
    assertNull(myFixture.getFacetManager().getFacetByType(MockFacetType.ID));
    assertNull(myFixture.getFacetManager().getFacetByType(MockSubFacetType.ID));
  }

  @Test
  public void testChangeFacetConfiguration() {
    FacetTestFixture myFixture = facetFixture.get();
    String configData = "data";
    ModifiableFacetModel model = myFixture.getFacetManager().createModifiableModel();
    MockFacet mockFacet = new MockFacet(myFixture.getModule(), "mock");
    model.addFacet(mockFacet);
    mockFacet.getConfiguration().setData(configData);
    myFixture.commit(model);

    MockFacet facetByType = myFixture.getFacetManager().getFacetByType(MockFacetType.ID);
    assertEquals(configData, facetByType.getConfiguration().getData());
    assertSame(mockFacet, facetByType);
  }

  @Test
  public void testAddRemoveFacetWithSubFacet() {
    FacetTestFixture myFixture = facetFixture.get();
    assertNull(myFixture.getFacetManager().getFacetByType(MockSubFacetType.ID));
    assertNull(myFixture.getFacetManager().getFacetByType(MockFacetType.ID));

    ModifiableFacetModel model = myFixture.getFacetManager().createModifiableModel();
    MockFacet mockFacet = new MockFacet(myFixture.getModule(), "mock");
    model.addFacet(mockFacet);
    Facet subFacet = MockSubFacetType.getInstance().createFacet(myFixture.getModule(), "mock", new MockFacetConfiguration(), mockFacet);
    model.addFacet(subFacet);
    myFixture.commit(model);

    assertSame(subFacet, myFixture.getFacetManager().getFacetByType(mockFacet, MockSubFacetType.ID));
    assertSame(mockFacet, myFixture.getFacetManager().getFacetByType(MockFacetType.ID));
    assertNull(myFixture.getFacetManager().getFacetByType(mockFacet, MockFacetType.ID));

    model = myFixture.getFacetManager().createModifiableModel();
    model.removeFacet(subFacet);
    model.removeFacet(mockFacet);
    myFixture.commit(model);

    assertNull(myFixture.getFacetManager().getFacetByType(MockSubFacetType.ID));
    assertNull(myFixture.getFacetManager().getFacetByType(MockFacetType.ID));
  }

  @Test
  public void testRenameNewFacet() {
    FacetTestFixture myFixture = facetFixture.get();
    final FacetManager manager = myFixture.getFacetManager();
    final ModifiableFacetModel model = manager.createModifiableModel();
    final MockFacet facet = myFixture.createFacet();
    model.addFacet(facet);
    model.rename(facet, "newName");
    myFixture.commit(model);

    assertEquals("newName", assertThat(manager.getAllFacets()).singleElement().actual().getName());
  }

  @Test
  public void testRenameExistingFacet() {
    FacetTestFixture myFixture = facetFixture.get();
    final MockFacet mockFacet = myFixture.addFacet("facet");

    assertEquals("facet", mockFacet.getName());
    myFixture.renameFacet(mockFacet, "newName");
    assertEquals("newName", mockFacet.getName());
  }

  @TestFor(issues = "IDEA-296991")
  @Test
  public void testFacetIsCreatedOnlyOnce() {
    FacetTestFixture myFixture = facetFixture.get();
    MockFacet.setConstructorCounter(0);
    myFixture.addFacet("facet");

    assertEquals(1, MockFacet.getConstructorCounter());
  }

  @Test
  public void testListeners() {
    FacetTestFixture myFixture = facetFixture.get();
    final FacetManager manager = myFixture.getFacetManager();
    final MyFacetManagerListener listener = new MyFacetManagerListener();
    myFixture.getModule().getProject().getMessageBus().connect(/*getTestRootDisposable()*/).subscribe(FacetManager.FACETS_TOPIC, listener);

    ModifiableFacetModel model = manager.createModifiableModel();
    final MockFacet facet = new MockFacet(myFixture.getModule(), "1");
    model.addFacet(facet);
    assertEquals("", listener.getEvents());
    myFixture.commit(model);
    assertEquals("before added[1]\nadded[1]\n", listener.getEvents());

    FacetManager.getInstance(myFixture.getModule()).facetConfigurationChanged(facet);
    assertEquals("changed[1]\n", listener.getEvents());

    facet.getConfiguration().setData("updated");
    FacetManager.getInstance(myFixture.getModule()).facetConfigurationChanged(facet);
    assertEquals("changed[1]\n", listener.getEvents());

    model = manager.createModifiableModel();
    model.rename(facet, "3");
    assertEquals("", listener.getEvents());
    myFixture.commit(model);
    assertEquals("before renamed[1]\nrenamed[3]\n", listener.getEvents());

    model = manager.createModifiableModel();
    model.removeFacet(facet);
    myFixture.commit(model);
    assertEquals("before removed[3]\nremoved[3]\n", listener.getEvents());

    model = manager.createModifiableModel();
    final MockFacet facet2 = new MockFacet(myFixture.getModule(), "2");
    model.addFacet(facet2);
    model.removeFacet(facet2);
    myFixture.commit(model);
    assertTrue(listener.getEvents().isEmpty());
  }

  @Test
  public void testGetSortedFacets() {
    FacetTestFixture myFixture = facetFixture.get();
    final MockFacet facet = myFixture.addFacet();
    assertThat(myFixture.getFacetManager().getSortedFacets()).containsExactly(facet);
    final Facet subFacet = myFixture.addSubFacet(facet, "subfacet");
    assertThat(myFixture.getFacetManager().getSortedFacets()).containsExactly(facet, subFacet);
  }

  private static class MyFacetManagerListener implements FacetManagerListener {
    private final StringBuilder myEvents = new StringBuilder();

    @Override
    public void beforeFacetAdded(@NotNull Facet facet) {
      myEvents.append("before added[").append(facet.getName()).append("]\n");
    }

    @Override
    public void beforeFacetRemoved(@NotNull Facet facet) {
      myEvents.append("before removed[").append(facet.getName()).append("]\n");
    }

    @Override
    public void beforeFacetRenamed(@NotNull final Facet facet) {
      myEvents.append("before renamed[").append(facet.getName()).append("]\n");
    }

    @Override
    public void facetRenamed(@NotNull final Facet facet, @NotNull final String oldName) {
      myEvents.append("renamed[").append(facet.getName()).append("]\n");
    }

    @Override
    public void facetConfigurationChanged(@NotNull final Facet facet) {
      myEvents.append("changed[").append(facet.getName()).append("]\n");
    }

    @Override
    public void facetAdded(@NotNull Facet facet) {
      myEvents.append("added[").append(facet.getName()).append("]\n");
    }

    @Override
    public void facetRemoved(@NotNull Facet facet) {
      myEvents.append("removed[").append(facet.getName()).append("]\n");
    }

    public String getEvents() {
      final String s = myEvents.toString();
      myEvents.setLength(0);
      return s;
    }
  }
}
