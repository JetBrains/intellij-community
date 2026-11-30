// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package com.intellij.facet;

import com.intellij.facet.mock.MockFacet;
import com.intellij.facet.mock.MockFacetType;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.File;

import static com.intellij.facet.FacetTestFixture.facetModuleFixture;
import static com.intellij.facet.FacetTestFixture.facetTestFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class ProjectWideFacetListenersTest {
  private static final TestFixture<Module> moduleFixture = facetModuleFixture();
  private final TestFixture<FacetTestFixture> facetFixture = facetTestFixture(moduleFixture);

  @Test
  public void testAddRemoveFacet() {
    FacetTestFixture myFixture = facetFixture.get();
    final MyProjectWideFacetListener listener = new MyProjectWideFacetListener();
    final ProjectWideFacetListenersRegistry listenersRegistry = ProjectWideFacetListenersRegistry.getInstance(myFixture.getProject());
    listenersRegistry.registerListener(MockFacetType.ID, listener);

    final MockFacet facet1 = myFixture.addFacet("1");
    assertEquals("firstAdded;added[1];", listener.getEvents());

    final MockFacet facet2 = myFixture.addFacet("2");
    assertEquals("added[2];", listener.getEvents());

    myFixture.removeFacet(facet1);
    assertEquals("beforeRemoved[1];removed[1];", listener.getEvents());

    myFixture.removeFacet(facet2);
    assertEquals("beforeRemoved[2];removed[2];allRemoved;", listener.getEvents());

    listenersRegistry.unregisterListener(MockFacetType.ID, listener);
  }

  @Test
  public void testLoadModuleWithFacet() throws Exception {
    FacetTestFixture myFixture = facetFixture.get();
    final MyProjectWideFacetListener listener = new MyProjectWideFacetListener();
    final ProjectWideFacetListenersRegistry listenersRegistry = ProjectWideFacetListenersRegistry.getInstance(myFixture.getProject());
    listenersRegistry.registerListener(MockFacetType.ID, listener);

    assertEquals("", listener.getEvents());
    File imlFile = PathManagerEx.findFileUnderCommunityHome("java/java-tests/testData/facet/module/MyFacetModule.iml");
    Module module = WriteAction.computeAndWait(() -> ModuleManager.getInstance(myFixture.getProject()).loadModule(imlFile.toPath()));
    assertEquals("firstAdded;added[MyMockFacet];", listener.getEvents());

    WriteAction.runAndWait(() -> ModuleManager.getInstance(myFixture.getProject()).disposeModule(module));
    assertEquals("beforeRemoved[MyMockFacet];removed[MyMockFacet];allRemoved;", listener.getEvents());

    listenersRegistry.unregisterListener(MockFacetType.ID, listener);
  }

  private static class MyProjectWideFacetListener implements ProjectWideFacetListener<MockFacet> {
    private final StringBuilder myBuilder = new StringBuilder();

    @Override
    public void firstFacetAdded() {
      myBuilder.append("firstAdded;");
    }

    @Override
    public void allFacetsRemoved() {
      myBuilder.append("allRemoved;");
    }

    @Override
    public void facetConfigurationChanged(@NotNull final MockFacet facet) {
    }

    @Override
    public void facetAdded(@NotNull final MockFacet facet) {
      myBuilder.append("added[").append(facet.getName()).append("];");
    }

    @Override
    public void beforeFacetRemoved(@NotNull final MockFacet facet) {
      myBuilder.append("beforeRemoved[").append(facet.getName()).append("];");
    }

    @Override
    public void facetRemoved(@NotNull final MockFacet facet) {
      myBuilder.append("removed[").append(facet.getName()).append("];");
    }

    public String getEvents() {
      final String s = myBuilder.toString();
      myBuilder.setLength(0);
      return s;
    }
  }
}
