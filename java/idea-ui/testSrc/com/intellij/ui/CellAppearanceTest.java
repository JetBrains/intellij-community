// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ui;

import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.JavaModuleType;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModifiableRootModel;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.OrderEntry;
import com.intellij.openapi.roots.OrderRootType;
import com.intellij.openapi.roots.RootPolicy;
import com.intellij.openapi.roots.libraries.Library;
import com.intellij.openapi.roots.ui.CellAppearanceEx;
import com.intellij.openapi.roots.ui.OrderEntryAppearanceService;
import com.intellij.openapi.roots.ui.configuration.ProjectStructureConfigurable;
import com.intellij.openapi.roots.ui.configuration.SharedJavaModuleTestUtil;
import com.intellij.openapi.roots.ui.util.CompositeAppearance;
import com.intellij.openapi.roots.ui.util.SimpleTextCellAppearance;
import com.intellij.openapi.roots.ui.util.ValidFileCellAppearance;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Iterator;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSharedModuleProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class CellAppearanceTest {
  private static final TestFixture<Project> projectFixture = javaSharedModuleProjectFixture();

  private Project myProject;
  private Module myModule;
  private VirtualFile myTempDir;
  private OrderEntryAppearanceService myService;

  @BeforeEach
  public void setUp(@TempDir Path tempDir) throws IOException {
    myProject = projectFixture.get();
    myModule = ModuleManager.getInstance(myProject).getModules()[0];
    myTempDir = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(tempDir.toRealPath());
    assertNotNull(myTempDir);
    myService = OrderEntryAppearanceService.getInstance();
  }

  @AfterEach
  public void tearDown() {
    try {
      EdtTestUtil.runInEdtAndWait(
        () -> ProjectStructureConfigurable.getInstance(myProject).getContext().getModulesConfigurator().disposeUIResources());
    }
    finally {
      SharedJavaModuleTestUtil.restoreSharedModule(myModule);
    }
  }

  @Test
  public void testGeneralOrderEntry() {
    MockOrderEntry orderEntry = new MockOrderEntry("name", true);
    CompositeAppearance appearance = (CompositeAppearance)simpleTextAppearance(orderEntry);
    assertEquals("name", appearance.getText());
    checkSingleSection(appearance, SimpleTextAttributes.REGULAR_ATTRIBUTES);
  }

  @Test
  public void testInvalidOrderEntry() {
    MockOrderEntry orderEntry = new MockOrderEntry("name", false);
    CellAppearanceEx appearance = simpleTextAppearance(orderEntry);
    assertEquals("name", appearance.getText());
    checkSingleSection(appearance, SimpleTextAttributes.ERROR_ATTRIBUTES);
  }

  @Test
  public void testLibraryOrderEntry() {
    ModifiableRootModel rootModel = createRootModel();
    Library library = rootModel.getModuleLibraryTable().createLibrary();
    VirtualFile vFile = addClassRoot(library);
    ValidFileCellAppearance appearance = (ValidFileCellAppearance)myService.forOrderEntry(myProject, getLastOrderEntry(rootModel), false);
    assertEquals(vFile, appearance.getFile());
  }

  @Test
  public void testSourceOrderEntry() {
    ModifiableRootModel rootModel = createRootModel();
    OrderEntry[] order = rootModel.getOrderEntries();
    CellAppearanceEx appearance = simpleTextAppearance(order[0]);
    assertEquals(order[0].getPresentableName(), appearance.getText());
    checkSingleSection(appearance, SimpleTextAttributes.SYNTHETIC_ATTRIBUTES);
  }

  private @NotNull Module createTempModule() {
    Module module = WriteAction.computeAndWait(
      () -> ModuleManager.getInstance(myProject).newModule(myTempDir.toNioPath().resolve("module.iml"), JavaModuleType.getModuleType().getId()));
    IndexingTestUtil.waitUntilIndexesAreReady(myProject);
    return module;
  }

  private static void checkSingleSection(CellAppearanceEx appearance, SimpleTextAttributes expectedAttribute) {
    if (appearance instanceof SimpleTextCellAppearance) {
      assertEquals(expectedAttribute, ((SimpleTextCellAppearance)appearance).getTextAttributes());
    } else if (appearance instanceof CompositeAppearance) {
      Iterator<CompositeAppearance.TextSection> iterator = ((CompositeAppearance)appearance).getSectionsIterator();
      CompositeAppearance.TextSection section = iterator.next();
      assertEquals(expectedAttribute.toTextAttributes(), section.getTextAttributes());
      assertFalse(iterator.hasNext());
    } else fail("Unknown class: " + appearance.getClass().getName());
  }

  @Test
  public void testEmptyRelativePath() {
    ModifiableRootModel rootModel = createRootModel();
    VirtualFile vFile = VfsTestUtil.createDir(myTempDir, "dir");
    ContentEntry contentEntry = rootModel.addContentEntry(vFile);
    CellAppearanceEx appearance = myService.forContentFolder(contentEntry.addSourceFolder(vFile, false));
    assertEquals("." + File.separator, appearance.getText());
  }

  @Test
  public void testNamedLibrary() {
    ModifiableRootModel rootModel = createRootModel();
    Library library = rootModel.getModuleLibraryTable().createLibrary("named");
    CellAppearanceEx appearance = simpleTextAppearance(getLastOrderEntry(rootModel));
    assertEquals("named", appearance.getText());
    addClassRoot(library);
    appearance = simpleTextAppearance(getLastOrderEntry(rootModel));
    assertEquals("named", appearance.getText());
  }

  @Test
  public void testSingleUrlLibrary() {
    ModifiableRootModel rootModel = createRootModel();
    Library library = rootModel.getModuleLibraryTable().createLibrary();
    VirtualFile virtualFile = addClassRoot(library);
    ValidFileCellAppearance appearance = (ValidFileCellAppearance)myService.forLibrary(myProject, library, false);
    assertEquals(virtualFile, appearance.getFile());
  }

  @Test
  public void testRenderAbsentJdk() {
    SimpleTextCellAppearance appearance = (SimpleTextCellAppearance)myService.forJdk(null, false, false, true);
    assertEquals("<No SDK>", appearance.getText());
    assertEquals(SimpleTextAttributes.ERROR_ATTRIBUTES, appearance.getTextAttributes());
  }

  private VirtualFile addClassRoot(Library library) {
    VirtualFile vFile = VfsTestUtil.createFile(myTempDir, "yyy");
    addClassesRoot(library, vFile);
    return vFile;
  }

  public static void addClassesRoot(Library library, VirtualFile vFile) {
    final Library.ModifiableModel modifiableModel = library.getModifiableModel();
    modifiableModel.addRoot(vFile.getUrl(), OrderRootType.CLASSES);
    WriteAction.runAndWait(() -> modifiableModel.commit());
  }

  private static OrderEntry getLastOrderEntry(ModifiableRootModel rootModel) {
    OrderEntry[] orders = rootModel.getOrderEntries();
    return orders[orders.length - 1];
  }

  private ModifiableRootModel createRootModel() {
    Module module = createTempModule();
    ModifiableRootModel rootModel = ModuleRootManager.getInstance(module).getModifiableModel();
    Disposer.register(module, () -> rootModel.dispose());
    return rootModel;
  }

  private CellAppearanceEx simpleTextAppearance(OrderEntry orderEntry) {
    return myService.forOrderEntry(myProject, orderEntry, false);
  }

  private static class MockOrderEntry implements OrderEntry {
    private final String myName;
    private final boolean myValid;

    MockOrderEntry(String name, boolean valid) {
      myName = name;
      myValid = valid;
    }

    @Override
    public VirtualFile @NotNull [] getFiles(@NotNull OrderRootType type) {
      notImplemented();
      return null;
    }

    private static void notImplemented() {
      fail("Not implemented");
    }

    @NotNull
    @Override
    public String getPresentableName() {
      return myName;
    }

    @Override
    public boolean isValid() {
      return myValid;
    }

    @Override
    @NotNull
    public Module getOwnerModule() {
      throw new UnsupportedOperationException();
    }

    @Override
    public <R> R accept(@NotNull RootPolicy<R> policy, R initialValue) {
      return policy.visitOrderEntry(this, initialValue);
    }

    @Override
    public boolean isSynthetic() {
      return false;
    }

    @Override
    public int compareTo(@NotNull OrderEntry orderEntry) {
      notImplemented();
      return 0;
    }
  }
}
