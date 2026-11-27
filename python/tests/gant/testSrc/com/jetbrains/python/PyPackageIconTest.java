// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.registry.RegistryManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.IconTestUtil;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.namespacePackages.PyNamespacePackagesService;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.Icon;
import java.util.Collections;
import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/packageIcon")
@Subsystems.IDE
@Layers.Functional
public class PyPackageIconTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/packageIcon");

  @BeforeEach
  void setUp() {
    py.get().getFixture().copyDirectoryToProject(py.get().getTestName(false), "");
    RegistryManager.getInstance().get("python.explicit.namespace.packages").resetToDefault();
  }

  @AfterEach
  void tearDown() {
    RegistryManager.getInstance().get("python.explicit.namespace.packages").resetToDefault();
  }

  // PY-38642
  // upd: PY-42750
  @Test
  public void testNamespacePackage() {
    toggleNamespacePackageDirectory("nspkg");
    checkPackageIcon("nspkg", true);
    checkPackageIcon("nspkg/subpkg", true);
  }

  @Test
  public void testNamespacePackageRegistryOff() {
    RegistryManager.getInstance().get("python.explicit.namespace.packages").setValue(false);
    toggleNamespacePackageDirectory("nspkg");
    checkPackageIcon("nspkg", false);
    checkPackageIcon("nspkg/subpkg", false);
  }

  @Test
  public void testPlainDirectoryInsideOldStylePackage() {
    checkPackageIcon("pkg", true);
    checkPackageIcon("pkg/plainDirectory", false);
  }

  @Test
  public void testNamespacePackageInsideOldStylePackage() {
    toggleNamespacePackageDirectory("pkg/nspkg");
    checkPackageIcon("pkg", true);
    checkPackageIcon("pkg/nspkg", true);
  }

  @Test
  public void testNamespacePackageInsideOldStylePackageRegistryOff() {
    RegistryManager.getInstance().get("python.explicit.namespace.packages").setValue(false);
    toggleNamespacePackageDirectory("pkg/nspkg");
    checkPackageIcon("pkg", true);
    checkPackageIcon("pkg/nspkg", false);
  }

  @Test
  public void testOldStylePackage() {
    checkPackageIcon("pkg", true);
    checkPackageIcon("pkg/subpkg", true);
  }

  @Test
  public void testOldStylePackageRegistryOff() {
    RegistryManager.getInstance().get("python.explicit.namespace.packages").setValue(false);
    checkPackageIcon("pkg", true);
    checkPackageIcon("pkg/subpkg", true);
  }

  @Test
  public void testOldStylePackageWithIllegalName() {
    checkPackageIcon("illegally named", true);
    checkPackageIcon(".pkg", true);
  }

  @Test
  public void testOldStylePackageInsideNamespacePackage() {
    toggleNamespacePackageDirectory("nspkg");
    checkPackageIcon("nspkg", true);
    checkPackageIcon("nspkg/pkg", true);
  }

  @Test
  public void testOldStylePackageInsideNamespacePackageRegistryOff() {
    RegistryManager.getInstance().get("python.explicit.namespace.packages").setValue(false);
    toggleNamespacePackageDirectory("nspkg");
    checkPackageIcon("nspkg", false);
    checkPackageIcon("nspkg/pkg", true);
  }

  @Test
  public void testOldStylePackageInsideSourceRoot() {
    final List<VirtualFile> roots = Collections.singletonList(py.get().getFixture().findFileInTempDir("src"));
    py.get().runWithSourceRoots(roots, () -> {
      checkPackageIcon("src", false);
      checkPackageIcon("src/pkg", true);
    });
  }

  @Test
  public void testDirectoryInOrdinaryPackageInNamespacePackage() {
    toggleNamespacePackageDirectory("nspkg");
    checkPackageIcon("nspkg", true);
    checkPackageIcon("nspkg/pkg", true);
    checkPackageIcon("nspkg/pkg/directory", false);
  }

  // PY-39274
  @Test
  public void testStubPackage() {
    checkPackageIcon("stubpkg", true);
    checkPackageIcon("stubpkg/subpkg", true);
  }

  private void checkPackageIcon(@NotNull String path, boolean has) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    VirtualFile found = myFixture.findFileInTempDir(path);
    assertNotNull(found);
    PsiDirectory dir = ReadAction.computeBlocking(() -> PsiManager.getInstance(myFixture.getProject()).findDirectory(found));
    assertNotNull(dir);
    Icon icon = ReadAction.computeBlocking(() -> dir.getIcon(0));
    assertEquals(AllIcons.Nodes.Package.equals(IconTestUtil.unwrapIcon(icon)), has);
  }

  private void toggleNamespacePackageDirectory(@NotNull String directory) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    EdtTestUtil.runInEdtAndWait(() -> {
      PyNamespacePackagesService
        .getInstance(myFixture.getModule())
        .toggleMarkingAsNamespacePackage(myFixture.findFileInTempDir(directory));
    });
  }
}
