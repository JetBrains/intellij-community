// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.idea.TestFor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.registry.RegistryManager;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileSystemItem;
import com.intellij.psi.PsiManager;
import com.intellij.psi.util.QualifiedName;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyMultiFileResolveTestFixture;
import com.jetbrains.python.namespacePackages.PyNamespacePackagesService;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.resolve.PyQualifiedNameResolveContext;
import com.jetbrains.python.psi.resolve.PyResolveImportUtil;
import com.jetbrains.python.psi.resolve.PythonPathCache;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixture.fixme;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/resolve/multiFile/relativeAndSameDirectoryImports")
@Subsystems.CodeInsight
@Layers.Functional
public class PyRelativeImportResolveTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyMultiFileResolveTestFixture> resolve =
    pyTestFixture("pyMultiFileResolveFixture", moduleFixture,
                  PythonTestUtil.getTestDataPath() + "/resolve/multiFile/relativeAndSameDirectoryImports/",
                  (fixture, testMethodName) -> new PyMultiFileResolveTestFixture(fixture, testMethodName) {
                    @Override
                    public void prepareTestDirectory() {
                      PyRelativeImportResolveTest.this.prepareTestDirectory(this);
                    }
                  });

  private static final String PLAIN_DIR = "plainDirectory";
  private static final String NAMESPACE_PACK_DIR = "namespacePackage";
  private static final String ORDINARY_PACK_DIR = "ordinaryPackage";

  private String myNamespacePackageDirectory = null;

  private void prepareTestDirectory(@NotNull PyMultiFileResolveTestFixture resolve) {
    CodeInsightTestFixture myFixture = resolve.getFixture();
    final String testName = resolve.getTestName(true);
    myFixture.copyDirectoryToProject(testName, "");
    EdtTestUtil.runInEdtAndWait(() -> {
      if (myNamespacePackageDirectory != null) {
        toggleNamespacePackageDirectory(myNamespacePackageDirectory);
      }
      PsiDocumentManager.getInstance(myFixture.getProject()).commitAllDocuments();
    });
  }

  @BeforeEach
  void setUp() {
    myNamespacePackageDirectory = null;
    RegistryManager.getInstance().get("python.explicit.namespace.packages").resetToDefault();
  }

  @AfterEach
  void tearDown() {
    myNamespacePackageDirectory = null;
    RegistryManager.getInstance().get("python.explicit.namespace.packages").resetToDefault();
  }

  @Test
  public void testOrdinaryPackageDottedRelativeFromImport() {
    doTestOrdinaryPackageFromImportOfFunction();
  }

  @Test
  public void testOrdinaryPackageSameDirectoryFromImport() {
    doTestOrdinaryPackageFromImportOfFunction();
  }

  private void doTestOrdinaryPackageFromImportOfFunction() {
    resolve.get().setTestFileName(ORDINARY_PACK_DIR + "/mod.py");
    resolve.get().assertResolvesTo(PyFunction.class, "foo");
  }

  @Test
  public void testNamespacePackageDottedRelativeImport() {
    doTestNamespacePackageImportOfModule();
  }

  @Test
  public void testNamespacePackageSameDirectoryImport() {
    doTestNamespacePackageImportOfModule();
  }

  private void doTestNamespacePackageImportOfModule() {
    resolve.get().setTestFileName(NAMESPACE_PACK_DIR + "/mod.py");
    resolve.get().assertResolvesTo(PyFile.class, "util.py");
  }

  @Test
  public void testNestedNamespacePackageDottedRelativeImport() {
    doTestNestedNamespacePackageImportOfModule();
  }

  @Test
  public void testNestedNamespacePackageSameDirectoryImport() {
    doTestNestedNamespacePackageImportOfModule();
  }

  private void doTestNestedNamespacePackageImportOfModule() {
    resolve.get().setTestFileName(NAMESPACE_PACK_DIR + "/nestedNamespacePackage/mod.py");
    myNamespacePackageDirectory = NAMESPACE_PACK_DIR;
    resolve.get().assertResolvesTo(PyFile.class, "util.py");
  }

  @Test
  public void testPlainDirectoryDottedRelativeImport() {
    doTestPlainDirectoryImportOfModule();
  }

  @Test
  public void testPlainDirectorySameDirectoryImport() {
    doTestPlainDirectoryImportOfModule();
  }

  private void doTestPlainDirectoryImportOfModule() {
    resolve.get().setTestFileName(PLAIN_DIR + "/mod.py");
    resolve.get().assertResolvesTo(PyFunction.class, "foo");
  }

  @Test
  public void testPlainDirectoryDottedRelativeImportRegistryOff() {
    RegistryManager.getInstance().get("python.explicit.namespace.packages").setValue(false);
    doTestPlainDirectoryImportOfModule();
  }

  @Test
  public void testPlainDirectorySameDirectoryImportRegistryOff() {
    RegistryManager.getInstance().get("python.explicit.namespace.packages").setValue(false);
    resolve.get().setTestFileName(PLAIN_DIR + "/mod.py");
    resolve.get().assertUnresolved();
  }

  // PY-45115
  @Test
  public void testSameDirectoryImportsNotCached() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    myFixture.copyDirectoryToProject(resolve.get().getTestName(true), "");
    PsiManager psiManager = myFixture.getPsiManager();
    VirtualFile sameDirMain = myFixture.findFileInTempDir("dir/main.py");
    VirtualFile sameDirOs = myFixture.findFileInTempDir("dir/os.py");
    VirtualFile absMain = myFixture.findFileInTempDir("main.py");

    ReadAction.runBlocking(() -> {
      PsiFile sameDirResolveOrigin = psiManager.findFile(sameDirMain);
      PyQualifiedNameResolveContext sameDirContext = PyResolveImportUtil.fromFoothold(sameDirResolveOrigin).copyWithRelative(0);
      List<PsiElement> sameDirResults = PyResolveImportUtil.resolveQualifiedName(QualifiedName.fromDottedString("os"), sameDirContext);
      PsiElement sameDirOnlyResult = assertThat(sameDirResults).singleElement().actual();
      PsiFileSystemItem sameDirOsModule = assertInstanceOf(PsiFileSystemItem.class, sameDirOnlyResult);
      assertEquals(sameDirOs, sameDirOsModule.getVirtualFile());
      assertTrue(psiManager.isInProject(sameDirOsModule));

      PsiFile absResolveOrigin = psiManager.findFile(absMain);
      PyQualifiedNameResolveContext absContext = PyResolveImportUtil.fromFoothold(absResolveOrigin).copyWithRelative(0);
      List<PsiElement> absResults = PyResolveImportUtil.resolveQualifiedName(QualifiedName.fromDottedString("os"), absContext);
      PsiElement absOnlyResult = assertThat(absResults).singleElement().actual();
      PsiFileSystemItem stdlibOsModule = assertInstanceOf(PsiFileSystemItem.class, absOnlyResult);
      assertNotEquals(sameDirOs, stdlibOsModule.getVirtualFile());
      assertFalse(psiManager.isInProject(stdlibOsModule));
    });
  }

  @TestFor(issues = "PY-92766", classes = {PythonPathCache.class, PyQualifiedNameResolveContext.class})
  @Test
  public void testCachedImportResultIndependentOfEarlierFoothold() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    myFixture.addFileToProject("mod.py", "X = 1");
    myFixture.addFileToProject("lib/mod.py", "Y = 1");
    PsiFile inLib = myFixture.addFileToProject("lib/a.py", "import mod");
    PsiFile inRoot = myFixture.addFileToProject("b.py", "import mod");

    resolve.get().runWithSourceRoots(List.of(inLib.getVirtualFile().getParent()), () -> {
      IndexingTestUtil.waitUntilIndexesAreReady(myFixture.getProject());
      PythonPathCache cache = PythonPathCache.getInstance(myFixture.getModule());

      cache.clearCache();
      List<String> cold = resolveModulePaths("mod", inRoot);
      assertEquals(List.of("mod.py"), cold);

      cache.clearCache();
      resolveModulePaths("mod", inLib);
      fixme("PY-92766 the path cache key omits the foothold", AssertionError.class, "but was: <[mod.py, lib/mod.py]>",
            () -> assertEquals(cold, resolveModulePaths("mod", inRoot)));
    });
  }

  // PY-45114
  @Test
  public void testPlainDirectoryImportPrioritizeFileItselfOverSdk() {
    resolve.get().setTestFileName(PLAIN_DIR + "/os.py");
    assertResolvesInsideProjectTo(PyFile.class);
  }

  // PY-45114
  @Test
  public void testPlainDirectoryImportPrioritizeSameDirectoryModuleOverSdk() {
    resolve.get().setTestFileName(PLAIN_DIR + "/script.py");
    assertResolvesInsideProjectTo(PyFile.class);
  }

  // PY-45114
  @Test
  public void testPlainDirectoryInsideOrdinaryPackageImportPrioritizeSameDirectoryModuleOverSdk() {
    resolve.get().setTestFileName(ORDINARY_PACK_DIR + "/" + PLAIN_DIR + "/script.py");
    assertResolvesInsideProjectTo(PyFile.class);
  }

  // PY-45114
  @Test
  public void testOrdinaryPackageImportPrioritizeSdkOverSameDirectoryModule() {
    resolve.get().setTestFileName(ORDINARY_PACK_DIR + "/script.py");
    assertResolvesOutsideProjectTo(PyFile.class);
  }

  // PY-45114
  @Test
  public void testPython2OrdinaryPackageImportPrioritizeSameDirectoryModuleOverSdk() {
    resolve.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> {
      resolve.get().setTestFileName(ORDINARY_PACK_DIR + "/script.py");
      assertResolvesInsideProjectTo(PyFile.class);
    });
  }

  // PY-45114
  @Test
  public void testOrdinaryPackageSourceRootImportPrioritizeSameDirectoryModuleOverSdk() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    resolve.get().setTestFileName(ORDINARY_PACK_DIR + "/script.py");
    PsiFile currentFile = resolve.get().prepareFile();
    resolve.get().runWithSourceRoots(List.of(myFixture.findFileInTempDir("ordinaryPackage")), () -> {
      PsiManager psiManager = myFixture.getPsiManager();
      PsiElement element = resolve.get().doResolve(currentFile);
      assertInstanceOf(PyFile.class, element);
      assertTrue(psiManager.isInProject(element));
    });
  }

  // PY-45114
  @Test
  public void testOrdinaryPackageRelativeFromImportPrioritizeSameDirectoryModuleOverSdk() {
    resolve.get().setTestFileName(ORDINARY_PACK_DIR + "/script.py");
    assertResolvesInsideProjectTo(PyFile.class);
  }

  // PY-45114
  @Test
  public void testOrdinaryPackageRelativeImportSourcePrioritizeSameDirectoryModuleOverSdk() {
    resolve.get().setTestFileName(ORDINARY_PACK_DIR + "/script.py");
    assertResolvesInsideProjectTo(PyFile.class);
  }

  // PY-45114
  @Test
  public void testOrdinaryPackageImportPrioritizeSdkOverFileItself() {
    resolve.get().setTestFileName(ORDINARY_PACK_DIR + "/os.py");
    assertResolvesOutsideProjectTo(PyFile.class);
  }

  // PY-45114
  @Test
  public void testInitPyImportPrioritizeSubmoduleOverPackageItself() {
    resolve.get().setTestFileName(ORDINARY_PACK_DIR + "/__init__.py");
    resolve.get().assertResolvesTo(PyFile.class, "ordinaryPackage.py", "/src/" + ORDINARY_PACK_DIR + "/ordinaryPackage.py");
  }

  // PY-45114
  @Test
  public void testInitPyFromImportPrioritizeNestedOrdinaryPackageOverNestedOrdinaryPackageModule() {
    resolve.get().setTestFileName(ORDINARY_PACK_DIR + "/__init__.py");
    resolve.get().assertResolvesTo(PyFile.class, "__init__.py", "/src/" + ORDINARY_PACK_DIR + "/" + ORDINARY_PACK_DIR + "/__init__.py");
  }

  // PY-45114
  @Test
  public void testInitPyFromImportPrioritizeNestedOrdinaryPackageOverModule() {
    resolve.get().setTestFileName(ORDINARY_PACK_DIR + "/__init__.py");
    resolve.get().assertResolvesTo(PyFile.class, "__init__.py", "/src/" + ORDINARY_PACK_DIR + "/" + ORDINARY_PACK_DIR + "/__init__.py");
  }

  // PY-45114
  @Test
  public void testInitPyImportPrioritizePackageOverSameDirectoryModule() {
    resolve.get().setTestFileName(ORDINARY_PACK_DIR + "/__init__.py");
    resolve.get().assertResolvesTo(PyFile.class, "__init__.py", "/src/" + ORDINARY_PACK_DIR + "/__init__.py");
  }

  // PY-45114
  @Test
  public void testNamespacePackageImportPrioritizeSdkOverSameDirectoryModule() {
    resolve.get().setTestFileName(NAMESPACE_PACK_DIR + "/script.py");
    myNamespacePackageDirectory = NAMESPACE_PACK_DIR;
    assertResolvesOutsideProjectTo(PyFile.class);
  }

  // PY-45114
  @Test
  public void testNamespacePackageImportPrioritizeSdkOverFileItself() {
    resolve.get().setTestFileName(NAMESPACE_PACK_DIR + "/os.py");
    myNamespacePackageDirectory = NAMESPACE_PACK_DIR;
    assertResolvesOutsideProjectTo(PyFile.class);
  }

  // PY-45114
  @Test
  public void testPlainDirectoryImportPrioritizeUserDirectoryOverSdk() {
    resolve.get().setTestFileName(PLAIN_DIR + "/script.py");
    assertResolvesInsideProjectTo(PsiDirectory.class);
  }

  // PY-45114
  @Test
  public void testPlainDirectoryImportPrioritizeNestedOrdinaryPackageOverSdk() {
    resolve.get().setTestFileName(PLAIN_DIR + "/script.py");
    assertResolvesInsideProjectTo(PyFile.class);
  }

  // PY-45114
  @Test
  public void testPlainDirectoryImportPrioritizeNestedNamespacePackageOverSdk() {
    resolve.get().setTestFileName(PLAIN_DIR + "/script.py");
    myNamespacePackageDirectory = PLAIN_DIR + "/os";
    assertResolvesInsideProjectTo(PsiDirectory.class);
  }

  // PY-45114
  @Test
  public void testOrdinaryPackageImportPrioritizeSdkOverNestedOrdinaryPackage() {
    resolve.get().setTestFileName(ORDINARY_PACK_DIR + "/script.py");
    assertResolvesOutsideProjectTo(PyFile.class);
  }

  // PY-45114
  @Test
  public void testNamespacePackageImportPrioritizeSdkOverNestedOrdinaryPackage() {
    resolve.get().setTestFileName(NAMESPACE_PACK_DIR + "/script.py");
    myNamespacePackageDirectory = NAMESPACE_PACK_DIR;
    assertResolvesOutsideProjectTo(PyFile.class);
  }

  // PY-45114
  @Test
  public void testPlainDirectoryOutsideProjectImportPrioritizeSdkOverSameDirectoryModule() {
    final String testDir = resolve.get().getTestName(true);
    resolve.get().runWithAdditionalClassEntryInSdkRoots(testDir + "/site-packages", () -> {
      resolve.get().assertResolvesTo(PyFile.class, "__init__.pyi", "__init__.pyi");
    });
  }

  @Test
  public void testInitPyImportResolveSameDirectoryModule() {
    resolve.get().setTestFileName(ORDINARY_PACK_DIR + "/__init__.py");
    resolve.get().assertResolvesTo(PyFile.class, "mymod.py", "/src/" + ORDINARY_PACK_DIR + "/mymod.py");
  }

  @Test
  public void testOrdinaryPackageOutsideProjectNotResolveSameDirectoryImportedModule() {
    final String testDir = resolve.get().getTestName(true);
    resolve.get().runWithAdditionalClassEntryInSdkRoots(testDir + "/site-packages", () -> {
      resolve.get().assertUnresolved();
    });
  }

  @Test
  public void testOrdinaryPackageOutsideProjectResolveRelativeImportedModule() {
    final String testDir = resolve.get().getTestName(true);
    resolve.get().runWithAdditionalClassEntryInSdkRoots(testDir + "/site-packages", () -> {
      resolve.get().assertResolvesTo(PyFile.class, "mod.py", "mod.py");
    });
  }

  @Test
  public void testNamespacePackageOutsideProjectNotResolveSameDirectoryImportedModule() {
    final String testDir = resolve.get().getTestName(true);
    resolve.get().runWithAdditionalClassEntryInSdkRoots(testDir + "/site-packages", () -> {
      resolve.get().assertUnresolved();
    });
  }

  @Test
  public void testNamespacePackageOutsideProjectResolveRelativeImportedModule() {
    final String testDir = resolve.get().getTestName(true);
    resolve.get().runWithAdditionalClassEntryInSdkRoots(testDir + "/site-packages", () -> {
      resolve.get().assertResolvesTo(PyFile.class, "mod.py", "mod.py");
    });
  }

  // PY-45776
  @Test
  public void testPlainDirectoryImportResolveSameDirectoryModuleNotThrowsException() {
    resolve.get().setTestFileName("not-valid-identifier/script.py");
    assertResolvesInsideProjectTo(PyFile.class);
  }

  // PY-45776
  @Test
  public void testPlainDirectoryImportResolveExcludedDirectoryModuleNotThrowsException() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    resolve.get().setTestFileName(PLAIN_DIR + "/script.py");
    PsiFile currentFile = resolve.get().prepareFile();
    PsiTestUtil.addExcludedRoot(myFixture.getModule(), myFixture.findFileInTempDir("excluded"));
    PsiElement element = resolve.get().doResolve(currentFile);
    assertInstanceOf(PyFile.class, element);
    assertEquals(myFixture.findFileInTempDir(PLAIN_DIR + "/excluded.py"), ((PyFile)element).getVirtualFile());
  }

  // PY-45776
  @Test
  public void testOrdinaryPackageInvalidNameImportPrioritizeModuleInRootOverSameDirectoryModule() {
    resolve.get().setTestFileName("ordinary package/main.py");
    PsiFile file = assertResolvesInsideProjectTo(PyFile.class);
    assertEquals(resolve.get().getFixture().findFileInTempDir("mod.py"), file.getVirtualFile());
  }

  // PY-45776
  @Test
  public void testPlainDirectoryInvalidNameImportPrioritizeSameDirectoryModuleOverModuleInRoot() {
    resolve.get().setTestFileName("plain directory/main.py");
    PsiFile file = assertResolvesInsideProjectTo(PyFile.class);
    assertEquals(resolve.get().getFixture().findFileInTempDir("plain directory/mod.py"), file.getVirtualFile());
  }

  // PY-45776
  @Test
  public void testOrdinaryPackageImportPrioritizeExcludedDirectoryInRootOverSameDirectoryModule() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    resolve.get().setTestFileName(ORDINARY_PACK_DIR + "/script.py");
    PsiFile currentFile = resolve.get().prepareFile();
    PsiTestUtil.addExcludedRoot(myFixture.getModule(), myFixture.findFileInTempDir("excluded"));
    PsiElement element = resolve.get().doResolve(currentFile);
    assertInstanceOf(PsiDirectory.class, element);
    assertEquals(myFixture.findFileInTempDir("excluded"), ((PsiDirectory)element).getVirtualFile());
  }

  // PY-45776
  @Test
  public void testOrdinaryPackageImportPrioritizeModuleInRootOverSameDirectoryExcludedDirectory() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    resolve.get().setTestFileName(ORDINARY_PACK_DIR + "/script.py");
    PsiFile currentFile = resolve.get().prepareFile();
    PsiTestUtil.addExcludedRoot(myFixture.getModule(), myFixture.findFileInTempDir(ORDINARY_PACK_DIR + "/excluded"));
    PsiElement element = resolve.get().doResolve(currentFile);
    assertInstanceOf(PyFile.class, element);
    assertEquals(myFixture.findFileInTempDir("excluded.py"), ((PyFile)element).getVirtualFile());
  }

  private <T extends PsiElement> T assertResolvesInsideProjectTo(@NotNull Class<T> cls) {
    PsiManager psiManager = resolve.get().getFixture().getPsiManager();
    T resolved = assertResolvesToElementOfClass(cls);
    assertTrue(psiManager.isInProject(resolved));
    return resolved;
  }

  private <T extends PsiElement> T assertResolvesOutsideProjectTo(@NotNull Class<T> cls) {
    PsiManager psiManager = resolve.get().getFixture().getPsiManager();
    T resolved = assertResolvesToElementOfClass(cls);
    assertFalse(psiManager.isInProject(resolved));
    return resolved;
  }

  private <T extends PsiElement> @NotNull T assertResolvesToElementOfClass(@NotNull Class<T> cls) {
    PsiElement resolved = resolve.get().doResolve();
    return assertInstanceOf(cls, resolved);
  }

  /** Returns the paths of the resolved modules, relative to the temp directory of the fixture. */
  private @NotNull List<String> resolveModulePaths(@NotNull String name, @NotNull PsiElement foothold) {
    VirtualFile tempDir = resolve.get().getFixture().findFileInTempDir(".");
    return ReadAction.computeBlocking(() -> {
      PyQualifiedNameResolveContext context = PyResolveImportUtil.fromFoothold(foothold).copyWithRelative(0);
      return ContainerUtil.map(PyResolveImportUtil.resolveQualifiedName(QualifiedName.fromDottedString(name), context),
                               element -> VfsUtilCore.getRelativePath(((PsiFileSystemItem)element).getVirtualFile(), tempDir));
    });
  }

  private void toggleNamespacePackageDirectory(@NotNull String directory) {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    PyNamespacePackagesService
      .getInstance(myFixture.getModule())
      .toggleMarkingAsNamespacePackage(myFixture.findFileInTempDir(directory));
  }
}
