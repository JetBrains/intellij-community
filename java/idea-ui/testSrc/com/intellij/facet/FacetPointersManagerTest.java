// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package com.intellij.facet;

import com.intellij.facet.impl.pointers.FacetPointersManagerImpl;
import com.intellij.facet.mock.MockFacet;
import com.intellij.facet.mock.MockFacetType;
import com.intellij.facet.pointers.FacetPointer;
import com.intellij.facet.pointers.FacetPointerListener;
import com.intellij.facet.pointers.FacetPointersManager;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.ModifiableModuleModel;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.module.ModuleWithNameAlreadyExists;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static com.intellij.facet.FacetTestFixture.facetModuleFixture;
import static com.intellij.facet.FacetTestFixture.facetTestFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.disposableFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class FacetPointersManagerTest {
  private final TestFixture<Module> moduleFixture = facetModuleFixture();
  private final TestFixture<FacetTestFixture> facetFixture = facetTestFixture(moduleFixture);
  private final TestFixture<Disposable> testRootDisposable = disposableFixture();

  @Test
  public void testCreatePointerFromFacet()  {
    FacetTestFixture myFixture = facetFixture.get();
    final MockFacet mockFacet = myFixture.addFacet();
    final FacetPointer<MockFacet> pointer = getManager().create(mockFacet);
    assertRefersTo(pointer, mockFacet);

    assertTrue(getManager().isRegistered(pointer));
    myFixture.removeFacet(mockFacet);
    assertFalse(getManager().isRegistered(pointer));
  }

  @Test
  public void testCreatePointerById()  {
    FacetTestFixture myFixture = facetFixture.get();
    final FacetPointer<Facet> pointer = getManager().create(getId(MockFacetType.getInstance().getStringId(), "myFacet"));
    assertNull(pointer.getFacet());
    assertEquals(myFixture.getModule().getName(), pointer.getModuleName());
    assertEquals("myFacet", pointer.getFacetName());
    FacetType<?, ?> expected = MockFacetType.getInstance();
    assertSame(expected, pointer.getFacetType());

    final MockFacet mockFacet = myFixture.addFacet("myFacet");
    assertRefersTo(pointer, mockFacet);
  }

  @Test
  public void testResolveAfterRenaming()  {
    FacetTestFixture myFixture = facetFixture.get();
    final FacetPointer<Facet> pointer = getManager().create(getId(MockFacetType.getInstance().getStringId(), "myFacet"));
    assertNull(pointer.getFacet());

    final MockFacet mockFacet = myFixture.addFacet("facet");
    assertNull(pointer.getFacet());

    myFixture.renameFacet(mockFacet, "myFacet");
    assertRefersTo(pointer, mockFacet);
  }

  @Test
  public void testRenameFacetForResolvedPointer()  {
    FacetTestFixture myFixture = facetFixture.get();
    final MockFacet mockFacet = myFixture.addFacet("facet");
    final FacetPointer<MockFacet> pointer = getManager().create(mockFacet);
    assertRefersTo(pointer, mockFacet);

    myFixture.renameFacet(mockFacet, "newName");
    assertRefersTo(pointer, mockFacet);
  }

  @Test
  public void testRenameFacetForUnresolvedPointer() {
    FacetTestFixture myFixture = facetFixture.get();
    final FacetPointer<Facet> pointer = getManager().create(getId(MockFacetType.getInstance().getStringId(), "myFacet"));
    assertNull(pointer.getFacet());
    MockFacet facet = myFixture.addFacet("myFacet");
    myFixture.renameFacet(facet, "newName");
    assertRefersTo(pointer, facet);
  }

  @Test
  public void testRenameModuleForUnresolvedPointer() throws ModuleWithNameAlreadyExists {
    FacetTestFixture myFixture = facetFixture.get();
    FacetPointer<Facet> pointer = getManager().create(FacetPointersManager.constructId("newModule", MockFacetType.getInstance().getStringId(), "myFacet"));
    assertNull(pointer.getFacet());
    final Module module = FacetTestFixture.createEmptyModule(myFixture.getProject(), "newModule");
    WriteAction.runAndWait(() -> {
      FacetManager.getInstance(module).addFacet(MockFacetType.getInstance(), "myFacet", null);
    });

    renameModule(module, "newModule2");
    assertEquals("newModule2", pointer.getModuleName());
    assertNotNull(pointer.getFacet());
  }

  @Test
  public void testRenameUnresolved()  {
    FacetTestFixture myFixture = facetFixture.get();
    final MockFacet facet = myFixture.addFacet("facet");
    final FacetPointer<Facet> pointer = getManager().create(getId(MockFacetType.getInstance().getStringId(), "facet"));
    myFixture.renameFacet(facet, "newName");
    assertRefersTo(pointer, facet);
  }

  @Test
  public void testRenameModule() throws ModuleWithNameAlreadyExists {
    FacetTestFixture myFixture = facetFixture.get();
    final FacetPointer<Facet> pointer = getManager().create(getId(MockFacetType.getInstance().getStringId(), "facet"));
    final MockFacet mockFacet = myFixture.addFacet("facet");
    assertSame(mockFacet, pointer.getFacet());
    assertEquals(myFixture.getModule().getName(), pointer.getModuleName());

    renameModule(myFixture.getModule(), "newName");

    assertSame(mockFacet, pointer.getFacet());
    assertEquals("newName", pointer.getModuleName());
  }

  private void renameModule(final Module module, final String newName) throws ModuleWithNameAlreadyExists {
    FacetTestFixture myFixture = facetFixture.get();
    WriteAction.runAndWait(() -> {
      final ModifiableModuleModel model = ModuleManager.getInstance(myFixture.getProject()).getModifiableModel();
      model.renameModule(module, newName);
      model.commit();
    });
  }

  @Test
  public void testListeners()  {
    FacetTestFixture myFixture = facetFixture.get();
    final MockFacet mockFacet = myFixture.addFacet("facet");
    final FacetPointer<MockFacet> pointer = getManager().create(mockFacet);

    final Facet subFacet = myFixture.addSubFacet(mockFacet, "subFacet");
    final FacetPointer<Facet> subPointer = getManager().create(subFacet);

    final MyFacetPointerListener<Facet> allPointersListener = new MyFacetPointerListener<>();
    getManager().addListener(allPointersListener, testRootDisposable.get());
    final MyFacetPointerListener<MockFacet> mockPointersListener = new MyFacetPointerListener<>();
    getManager().addListener(MockFacet.class, mockPointersListener, testRootDisposable.get());

    myFixture.renameFacet(mockFacet, "newName");
    assertSame(pointer, assertThat(allPointersListener.getChanged()).singleElement().actual());
    assertSame(pointer, assertThat(mockPointersListener.getChanged()).singleElement().actual());

    myFixture.renameFacet(subFacet, "newSub");

    assertSame(subPointer, assertThat(allPointersListener.getChanged()).singleElement().actual());
    assertEquals(0, mockPointersListener.getChanged().length);
  }

  private void assertRefersTo(final FacetPointer<?> pointer, final Facet facet) {
    FacetTestFixture myFixture = facetFixture.get();
    assertSame(facet, pointer.getFacet());
    assertEquals(myFixture.getModule().getName(), pointer.getModuleName());
    assertEquals(facet.getName(), pointer.getFacetName());
    assertSame(facet.getType(), pointer.getFacetType());
    assertEquals(getId(facet.getType().getStringId(), facet.getName()), pointer.getId());
  }

  private String getId(String facetTypeId, String facetName) {
    FacetTestFixture myFixture = facetFixture.get();
    return FacetPointersManager.constructId(myFixture.getModule().getName(), facetTypeId, facetName);
  }

  private FacetPointersManagerImpl getManager() {
    FacetTestFixture myFixture = facetFixture.get();
    return (FacetPointersManagerImpl)FacetPointersManager.getInstance(myFixture.getProject());
  }

  private static class MyFacetPointerListener<F extends Facet> implements FacetPointerListener<F> {
    private final Set<FacetPointer<?>> myChanged = new HashSet<>();

    @Override
    public void pointerIdChanged(@NotNull final FacetPointer<F> facetPointer, @NotNull final String oldId) {
      myChanged.add(facetPointer);
    }

    public FacetPointer<Facet>[] getChanged() {
      final FacetPointer[] pointers = myChanged.toArray(new FacetPointer[0]);
      myChanged.clear();
      return pointers;
    }
  }
}
