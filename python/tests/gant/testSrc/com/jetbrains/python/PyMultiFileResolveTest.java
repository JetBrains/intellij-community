// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.google.common.collect.Lists;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileSystemItem;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiPolyVariantReference;
import com.intellij.psi.PsiReference;
import com.intellij.psi.ResolveResult;
import com.intellij.psi.impl.source.PsiFileImpl;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.util.QualifiedName;
import com.intellij.python.sdk.backend.PythonInterpreter;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.codeInsight.PyCustomMember;
import com.jetbrains.python.fixtures.PyMultiFileResolveTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyCustomPackageIdentifier;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyImportElement;
import com.jetbrains.python.psi.PyStarImportElement;
import com.jetbrains.python.psi.PyStringLiteralExpression;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.PyTypedElement;
import com.jetbrains.python.psi.PyUtil;
import com.jetbrains.python.psi.impl.PyImportResolver;
import com.jetbrains.python.psi.impl.PyPsiUtils;
import com.jetbrains.python.psi.resolve.PyResolveContext;
import com.jetbrains.python.psi.resolve.QualifiedNameFinder;
import com.jetbrains.python.psi.stubs.PyClassNameIndex;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import com.jetbrains.python.sdk.skeleton.PySkeletonUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.jetbrains.python.fixtures.PyResolveTestFixture.assertResolveResult;
import static com.jetbrains.python.fixtures.PyResolveTestFixture.findReferenceByMarker;
import static com.jetbrains.python.fixtures.PyResolveTestFixtures.pyMultiFileResolveFixture;
import static com.jetbrains.python.fixtures.PyTestFixture.assertNotParsed;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/resolve/multiFile")
@Subsystems.CodeInsight
@Layers.Functional
public class PyMultiFileResolveTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyMultiFileResolveTestFixture> resolve = pyMultiFileResolveFixture(moduleFixture);

  private static void checkInitPyDir(PsiElement elt, String dirname) {
    assertTrue(elt instanceof PyFile);
    PyFile f = (PyFile)elt;
    assertEquals("__init__.py", f.getName());
    assertEquals(dirname, ReadAction.computeBlocking(f::getContainingDirectory).getName());
  }

  @Test
  public void testSimple() {
    PsiElement element = resolve.get().doResolve();
    assertTrue(element instanceof PyFile);
    assertEquals("ImportedFile.py", ((PyFile)element).getName());
  }

  @Test
  public void testFromImport() {
    List<PsiElement> results = resolve.get().doMultiResolve();
    assertEquals(2, results.size()); // func and import stmt
    PsiElement funcElt = results.get(0);
    assertTrue(funcElt instanceof PyFunction, "is PyFunction?");
    assertEquals("func", ((PyFunction)funcElt).getName(), "named 'func'?");
    PsiElement importElt = results.get(1);
    assertTrue(importElt instanceof PyImportElement, "is import?");
  }

  @Test
  public void testFromImportStar() {
    List<PsiElement> results = resolve.get().doMultiResolve();
    assertEquals(2, results.size()); // func and import-* stmt
    PsiElement funcElt = results.get(0);
    assertTrue(funcElt instanceof PyFunction, "is PyFunction?");
    assertEquals("func", ((PyFunction)funcElt).getName(), "named 'func'?");
    PsiElement importElt = results.get(1);
    assertTrue(importElt instanceof PyStarImportElement, "is import?");
  }

  @Test
  public void testFromPackageImport() {
    PsiElement element = resolve.get().doResolve();
    checkInitPyDir(element, "mypackage");
  }

  @Test
  public void testFromPackageImportFile() {
    PsiElement element = resolve.get().doResolve();
    assertTrue(element instanceof PsiFile);
    assertEquals("myfile.py", ((PyFile)element).getName());
  }

  @Test
  public void testFromQualifiedPackageImport() {
    PsiElement element = resolve.get().doResolve();
    checkInitPyDir(element, "mypackage");
  }

  @Test
  public void testFromQualifiedFileImportClass() {
    PsiElement element = resolve.get().doResolve();
    assertTrue(element instanceof PsiFile);
    assertEquals("myfile.py", ((PsiFile)element).getName());
    assertEquals("mypackage", ReadAction.computeBlocking(((PsiFile)element)::getContainingDirectory).getName());
  }

  @Test
  public void testCustomPackageIdentifier() {
    PyCustomPackageIdentifier.EP_NAME.getPoint().registerExtension(new PyCustomPackageIdentifier() {
      @Override
      public boolean isPackage(PsiDirectory directory) {
        return true;
      }

      @Override
      public boolean isPackageFile(PsiFile file) {
        return false;
      }
    }, resolve.get().getTestRootDisposable());
    PsiElement element = resolve.get().doResolve();
    assertTrue(element instanceof PsiFile);
    assertEquals("myfile.py", ((PyFile)element).getName());
  }

  @Test
  public void testImportAs() {
    PsiElement element = resolve.get().doResolve();
    assertTrue(element instanceof PyFunction);
    assertEquals("func", ((PyFunction)element).getName());
  }

  @Test
  public void testFromQualifiedPackageImportFile() {
    PsiElement element = resolve.get().doResolve();
    assertTrue(element instanceof PsiFile);
    assertEquals("testfile.py", ((PsiFile)element).getName());
  }

  @Test
  public void testFromInitPyImportFunction() {
    PsiElement element = resolve.get().doResolve();
    assertTrue(element instanceof PyFunction);
  }

  @Test
  public void testTransitiveImport() {
    List<PsiElement> results = resolve.get().doMultiResolve();
    assertEquals(2, results.size()); // func and import stmt
    PsiElement elt = results.get(0);
    assertTrue(elt instanceof PyTargetExpression, "is target?");
  }

  @Test
  public void testFromPackageImportIntoInit() {  // PY-6305
    resolve.get().getFixture().copyDirectoryToProject("fromPackageImportIntoInit/pack", "pack");
    final PsiFile psiFile = resolve.get().getFixture().configureByFile("pack/__init__.py");
    final PsiElement result = resolve.get().doResolve(psiFile);
    assertInstanceOf(PyFile.class, result);
    assertEquals("mod.py", ((PyFile)result).getName());
  }

  @Test
  public void testResolveInPkg() {
    List<PsiElement> results = resolve.get().doMultiResolve();
    assertEquals(2, results.size()); // func and import stmt
    final PsiElement funcElt = results.get(0);
    assertTrue(funcElt instanceof PyFunction, "is PyFunction?");
    assertEquals("token", ((PyFunction)funcElt).getName(), "named 'token'?");
    PsiElement importElt = results.get(1);
    assertTrue(importElt instanceof PyImportElement, "is import?");
  }

  @Test
  public void testCircularImport() {
    PsiElement element = resolve.get().doResolve();
    assertTrue(element instanceof PyTargetExpression, element == null ? "resolve failed" : element.toString());
  }


  @Test
  public void testRelativeSimple() {
    PsiElement element = resolve.get().doResolve();
    assertTrue(element instanceof PyTargetExpression);
    ReadAction.runBlocking(() -> {
      PsiElement value = ((PyTargetExpression)element).findAssignedValue();
      assertEquals("local", ((PyStringLiteralExpression)value).getStringValue());
    });
  }

  @Test
  public void testRelativeFromInit() {
    PsiElement element = resolve.get().doResolve();
    assertTrue(element instanceof PyTargetExpression);
    ReadAction.runBlocking(() -> {
      PsiElement value = ((PyTargetExpression)element).findAssignedValue();
      assertEquals("unimaginable", ((PyStringLiteralExpression)value).getStringValue());
    });
  }

  @Test
  public void testRelativeDotsOnly() {
    PsiElement element = resolve.get().doResolve();
    assertTrue(element instanceof PyTargetExpression);
    ReadAction.runBlocking(() -> {
      PsiElement value = ((PyTargetExpression)element).findAssignedValue();
      assertEquals("silicate", ((PyStringLiteralExpression)value).getStringValue());
    });
  }

  @Test
  public void testModuleValueCollision() {
    PsiElement element = resolve.get().doResolve();
    assertTrue(element instanceof PyTargetExpression);
    ReadAction.runBlocking(() -> {
      PsiElement value = ((PyTargetExpression)element).findAssignedValue();
      assertEquals("only kidding", ((PyStringLiteralExpression)value).getStringValue());
    });
  }

  @Test
  public void testModuleClassCollision() {
    PsiElement element = resolve.get().doResolve();
    assertTrue(element instanceof PyClass);
    assertEquals("boo", ((PyClass)element).getName());
  }

  @Test
  public void testModulePackageCollision() {  // PY-3194
    resolve.get().assertResolvesTo(PyFile.class, "module1.py");
  }

  @Test
  public void testDirectoryVsClass() {
    resolve.get().assertResolvesTo(PyClass.class, "Context");
  }

  @Test
  public void testReimportStar() {
    resolve.get().assertResolvesTo(PyClass.class, "CharField");
  }

  @Test
  public void testStackOverflowOnEmptyFile() {
    assertNull(resolve.get().doResolve());  // make sure we don't have a SOE here
  }

  @Test
  public void testResolveQualifiedSuperClass() {
    resolve.get().assertResolvesTo(PyFunction.class, "copy");
  }

  @Test
  public void testResolveQualifiedSuperClassInPackage() {
    resolve.get().assertResolvesTo(PyFunction.class, "copy");
  }

  @Test
  public void testNestedPackage() {
    resolve.get().assertResolvesTo(PyFile.class, "__init__.py");
  }

  @Test
  public void testNestedPackageElement() {
    PsiElement element = resolve.get().doResolve();
    element = ReadAction.computeBlocking(element::getNavigationElement);
    assertInstanceOf(PyFile.class, element);
    assertEquals("__init__.py", ((PyFile)element).getName());
  }

  @Test
  public void testImportOsPath() {
    resolve.get().assertResolvesTo(PyFunction.class, "makedir");
  }

  @Test
  public void testImportOsPath2() {
    resolve.get().assertResolvesTo(PyFunction.class, "do_stuff");
  }

  // PY-1153
  // TODO: This case requires collecting transitive imports in all imported submodules
  public void _testReimportExported() {
    resolve.get().assertResolvesTo(PyFunction.class, "dostuff");
  }

  @Test
  public void testFromImportExplicit() {
    resolve.get().assertResolvesTo(PyFunction.class, "dostuff");
  }

  @Test
  public void testLocalImport() {
    resolve.get().assertResolvesTo(PyFunction.class, "dostuff");
  }

  @Test
  public void testNameConflict() {
    resolve.get().assertResolvesTo(PyFunction.class, "do_stuff", "/src/pack2.py");
  }

  @Test
  public void testDunderAll() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "__all__");
  }

  @Test
  public void testDunderAllConflict() {
    resolve.get().assertResolvesTo(PyFunction.class, "do_stuff", "/src/mypackage1.py");
  }

  // TODO: Create package attributes for its imported submodules
  public void _testImportPackageIntoSelf() {
    resolve.get().assertResolvesTo(PyFunction.class, "foo", "/src/mygame/display.py");
  }

  @Test
  public void testImportPackageIntoSelfInit() {
    resolve.get().setTestFileName("mygame/__init__.py");
    try {
      resolve.get().assertResolvesTo(PyFile.class, "display.py");
    }
    finally {
      resolve.get().setTestFileName(null);
    }
  }

  @Test
  public void testFromImportPackageIntoSelf() {
    resolve.get().setTestFileName("mygame/__init__.py");
    try {
      resolve.get().assertResolvesTo(PyFile.class, "display.py");
    }
    finally {
      resolve.get().setTestFileName(null);
    }
  }

  @Test
  public void testImportPrivateNameWithStar() { // PY-2717
    PsiElement psiElement = resolve.get().doResolve();
    assertNull(psiElement);
  }

  @Test
  public void testModulePackageConflict() {  // PY-6011
    resolve.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> resolve.get().assertResolvesTo(PyFunction.class, "foo"));
  }

  @Test
  public void testRelativePackageStarImport() {   // PY-7204
    resolve.get().setTestFileName("b/c/__init__.py");
    try {
      resolve.get().assertResolvesTo(PyFunction.class, "foo", "/src/b/__init__.py");
    }
    finally {
      resolve.get().setTestFileName(null);
    }
  }

  // PY-2813
  @Test
  public void testFromNamespacePackageImport() {
    resolve.get().assertResolvesTo(PyFunction.class, "foo");
  }

  // PY-2813
  @Test
  public void testNamespacePackage() {
    resolve.get().assertResolvesTo(PsiDirectory.class, "p1");
  }

  // PY-2813
  @Test
  public void testNamespacePackageImport() {
    resolve.get().assertResolvesTo(PsiDirectory.class, "p1");
  }

  // PY-2813
  @Test
  public void testFromNamespacePackageImportModule() {
    resolve.get().assertResolvesTo(PyFile.class, "m1.py");
  }

  @Test
  public void testImportSubmodule() {
    resolve.get().assertResolvesTo(PyFile.class, "m1.py");
  }

  // PY-6575
  @Test
  public void testRelativeFromSubmodule() {
    resolve.get().assertResolvesTo(PyFile.class, "m2.py");
  }

  public void _testImplicitFromImport() {   // PY-7929
    resolve.get().assertResolvesTo(PyClass.class, "Database");
  }

  // PY-6866
  @Test
  public void testFunctionAndSubmoduleNamedIdentically() {
    resolve.get().assertResolvesTo(PyFunction.class, "m1");
  }

  // PY-7026
  @Test
  public void testFromImportStarReassignment() {
    resolve.get().assertResolvesTo(PyFunction.class, "foo");
  }

  // PY-7156
  @Test
  public void testPython33NamespacePackage() {
    resolve.get().assertResolvesTo(PsiDirectory.class, "p1");
  }

  // PY-7156
  @Test
  public void testFromPython33NamespacePackageImport() {
    resolve.get().assertResolvesTo(PyFunction.class, "foo");
  }

  // PY-7775
  @Test
  public void testProjectSourcesFirst() {
    resolve.get().setTestFileName("mod/" + resolve.get().getTestName(false) + ".py");
    resolve.get().assertResolvesTo(PyFunction.class, "foobar");
  }

  // PY-6805
  @Test
  public void testAttributeDefinedInNew() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "foo");
  }

  // PY-10819
  @Test
  public void testFromPackageModuleImportElementNamedAsModule() {
    resolve.get().assertResolvesTo(PyFunction.class, "foo");
    final PsiManager psiManager = resolve.get().getFixture().getPsiManager();
    assertNotParsed(ReadAction.computeBlocking(() -> psiManager.findFile(resolve.get().getFixture().findFileInTempDir("p1/__init__.py"))));
    assertNotParsed(ReadAction.computeBlocking(() -> psiManager.findFile(resolve.get().getFixture().findFileInTempDir("p1/foo.py"))));
  }

  // PY-10819
  @Test
  public void testFromPackageModuleImportStarElementNamedAsModule() {
    resolve.get().assertResolvesTo(PyFunction.class, "foo");
  }

  // PY-13140
  @Test
  public void testModulePrivateName() {
    assertNull(resolve.get().doResolve());
  }

  // PY-13140
  @Test
  public void testModulePrivateNameInDunderAll() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "_private_name");
  }

  // PY-7378
  @Test
  public void testModuleInDeeplyNestedNamespacePackage() {
    resolve.get().assertResolvesTo(PyFile.class, "m1.py");
  }

  @Test
  public void testKeywordArgument() {
    final PsiFile file = resolve.get().prepareFile();
    final PsiManager psiManager = resolve.get().getFixture().getPsiManager();
    final VirtualFile dir = resolve.get().getFixture().findFileInTempDir("a.py");
    final PsiFile psiFile = ReadAction.computeBlocking(() -> psiManager.findFile(dir));
    //noinspection ConstantConditions   we need to unstub a.py here
    ReadAction.runBlocking(() -> ((PsiFileImpl)psiFile).calcTreeElement());
    final PsiElement element;
    try {
      element = resolve.get().doResolve(file);
    }
    catch (Exception e) {
      throw new RuntimeException(e);
    }
    assertResolveResult(element, PyClass.class, "A");
  }

  @Test
  public void testRelativeImport() {
    resolve.get().assertResolvesTo(PyFile.class, "z.py");
  }

  // PY-11454
  @Test
  public void testImportSubModuleDunderAll() {
    resolve.get().assertResolvesTo(PyFile.class, "m1.py");
  }

  // PY-11454
  @Test
  public void testFromImportSubModuleDunderAll() {
    resolve.get().assertResolvesTo(PyFile.class, "m1.py");
  }

  // PY-91608
  @Test
  public void testLazyModulesReference() {
    resolve.get().assertResolvesTo(PyFile.class, "m1.py");
  }

  // PY-17941
  @Test
  public void testEmptyModuleNamesake() {
    final PsiElement module = resolve.get().doResolve();
    assertNotNull(module);
    final PythonInterpreter interpreter = resolve.get().getPythonInterpreter();
    assertFalse(PySkeletonUtil.isStdLib(module.getContainingFile().getVirtualFile(), interpreter));
  }

  // PY-18626
  @Test
  public void testManySourceRoots() {
    resolve.get().getFixture().copyDirectoryToProject("manySourceRoots", "");
    resolve.get().runWithSourceRoots(Lists.newArrayList(resolve.get().getFixture().findFileInTempDir("root1"), resolve.get().getFixture().findFileInTempDir("root2")), () -> {
      final PsiFile psiFile = resolve.get().getFixture().configureByFile("a.py");
      final PsiReference ref = findReferenceByMarker(psiFile);
      assertInstanceOf(PsiPolyVariantReference.class, ref);
      final List<PsiElement> elements = ReadAction.computeBlocking(() -> PyUtil.multiResolveTopPriority((PsiPolyVariantReference)ref));
      assertEquals(1, elements.size());
      final PsiElement element = elements.get(0);
      assertInstanceOf(PyFile.class, element);
      final VirtualFile file = ((PyFile)element).getVirtualFile();
      assertEquals("root1", file.getParent().getName());
    });
  }

  // PY-28321
  @Test
  public void testImportManySourceRoots() {
    resolve.get().getFixture().copyDirectoryToProject("importManySourceRoots", "");
    resolve.get().runWithSourceRoots(Lists.newArrayList(resolve.get().getFixture().findFileInTempDir("root2"), resolve.get().getFixture().findFileInTempDir("root1")), () -> {
      final PsiFile psiFile = resolve.get().getFixture().configureByFile("root1/pkg/a.py");
      final PsiReference ref = findReferenceByMarker(psiFile);
      assertInstanceOf(PsiPolyVariantReference.class, ref);
      final List<PsiElement> elements = ReadAction.computeBlocking(() -> PyUtil.multiResolveTopPriority((PsiPolyVariantReference)ref));
      assertEquals(1, elements.size());
      final PsiElement element = elements.get(0);
      assertInstanceOf(PyFile.class, element);
      final VirtualFile file = ((PyFile)element).getVirtualFile();
      assertEquals("m1.py", file.getName());
    });
  }

  // PY-28321
  @Test
  public void testImportManySourceRootsReverseRootOrder() {
    resolve.get().getFixture().copyDirectoryToProject("importManySourceRoots", "");
    resolve.get().runWithSourceRoots(Lists.newArrayList(resolve.get().getFixture().findFileInTempDir("root1"), resolve.get().getFixture().findFileInTempDir("root2")), () -> {
      final PsiFile psiFile = resolve.get().getFixture().configureByFile("root1/pkg/a.py");
      final PsiReference ref = findReferenceByMarker(psiFile);
      assertInstanceOf(PsiPolyVariantReference.class, ref);
      final List<PsiElement> elements = ReadAction.computeBlocking(() -> PyUtil.multiResolveTopPriority((PsiPolyVariantReference)ref));
      assertEquals(0, elements.size());
    });
  }

  // PY-16688
  @Test
  public void testPkgResourcesNamespace() {
    doTestResolveInNamespacePackage(resolve.get().getTestName(true));
  }

  // PY-23087
  @Test
  public void testPkgutilNamespace() {
    doTestResolveInNamespacePackage(resolve.get().getTestName(true));
  }

  // PY-38434
  @Test
  public void testPkgutilNamespaceWithComments() {
    doTestResolveInNamespacePackage(resolve.get().getTestName(true));
  }

  // PY-39748
  @Test
  public void testPkgResourcesNamespaceWithDocstring() {
    doTestResolveInNamespacePackage(resolve.get().getTestName(true));
  }

  // PY-39748
  @Test
  public void testTryExceptNamespace() {
    doTestResolveInNamespacePackage(resolve.get().getTestName(true));
  }

  // PY-39748
  @Test
  public void testTryExceptMultilineNamespace() {
    doTestResolveInNamespacePackage(resolve.get().getTestName(true));
  }

  private void doTestResolveInNamespacePackage(String namespace) {
    resolve.get().getFixture().copyDirectoryToProject(namespace, "");
    resolve.get().runWithSourceRoots(Lists.newArrayList(resolve.get().getFixture().findFileInTempDir("root1"), resolve.get().getFixture().findFileInTempDir("root2")), () -> {
      final PsiFile psiFile = resolve.get().getFixture().configureByFile("root1/pkg/a.py");
      final PsiReference ref = findReferenceByMarker(psiFile);
      assertInstanceOf(PsiPolyVariantReference.class, ref);
      final List<PsiElement> elements = ReadAction.computeBlocking(() -> PyUtil.multiResolveTopPriority((PsiPolyVariantReference)ref));
      assertEquals(1, elements.size());
      PsiFile root1 = ReadAction.computeBlocking(
        () -> resolve.get().getFixture().getPsiManager().findFile(resolve.get().getFixture().findFileInTempDir("root1/pkg/__init__.py")));
      PsiFile root2 = ReadAction.computeBlocking(
        () -> resolve.get().getFixture().getPsiManager().findFile(resolve.get().getFixture().findFileInTempDir("root2/pkg/__init__.py")));
      assertNotParsed(root1);
      assertNotParsed(root2);
    });
  }

  // PY-22522
  @Test
  public void testBothForeignAndSourceRootImportResultsReturned() {
    resolve.get().getFixture().copyDirectoryToProject("bothForeignAndSourceRootImportResultsReturned", "");

    VirtualFile vf = resolve.get().getFixture().findFileInTempDir("ext/m1.py");

    resolve.get().runWithSourceRoots(Lists.newArrayList(resolve.get().getFixture().findFileInTempDir("root")), () -> {
      final PsiFile extSource = ReadAction.computeBlocking(() -> resolve.get().getFixture().getPsiManager().findFile(vf));
      PyImportResolver foreignResolver = (name, context, withRoots) -> name.toString().equals("m1") ? extSource : null;
      PyImportResolver.EP_NAME.getPoint().registerExtension(foreignResolver, resolve.get().getTestRootDisposable());

      final PsiFile psiFile = resolve.get().getFixture().configureByFile("a.py");
      final PsiReference ref = findReferenceByMarker(psiFile);
      assertInstanceOf(PsiPolyVariantReference.class, ref);
      final List<PsiElement> elements = ReadAction.computeBlocking(() -> PyUtil.multiResolveTopPriority((PsiPolyVariantReference)ref));
      assertEquals(2, elements.size());
      final Set<String> parentNames = elements.stream()
        .filter(e -> e instanceof PyFile)
        .map(e -> ((PyFile)e).getVirtualFile().getParent().getName()).collect(Collectors.toSet());
      assertThat(parentNames).contains("root", "ext");
    });
  }

  // PY-19989
  @Test
  public void testAmbiguousImplicitRelativeImport() {
    resolve.get().prepareTestDirectory();
    assertThat(doMultiResolveAndGetFileUrls("pkg2/__init__.py")).containsExactlyInAnyOrder("pkg2/mod.py");
    assertThat(doMultiResolveAndGetFileUrls("pkg/__init__.py")).containsExactlyInAnyOrder("pkg/mod.py");
  }

  // PY-21088
  @Test
  public void testDontResolveToMissingNameInDynamicDunderAll() {
    assertNull(resolve.get().doResolve());
  }

  @NotNull
  private List<String> doMultiResolveAndGetFileUrls(@NotNull String currentFilePath) {
    resolve.get().getFixture().configureByFile(currentFilePath);
    final PsiReference reference = findReferenceByMarker(resolve.get().getFixture().getFile());
    final VirtualFile root = ModuleRootManager.getInstance(resolve.get().getFixture().getModule()).getSourceRoots()[0];

    return ReadAction.computeBlocking(() -> {
      final Stream<PsiFileSystemItem> fileSystemItems;
      if (reference instanceof PsiPolyVariantReference) {
        final ResolveResult[] results = ((PsiPolyVariantReference)reference).multiResolve(false);
        fileSystemItems = Arrays.stream(results).map(r -> PyPsiUtils.getFileSystemItem(r.getElement()));
      }
      else {
        fileSystemItems = Stream.of(PyPsiUtils.getFileSystemItem(reference.resolve()));
      }
      return fileSystemItems.map(f -> VfsUtilCore.getRelativeLocation(f.getVirtualFile(), root)).collect(Collectors.toList());
    });
  }

  @Test
  public void testCustomMemberTargetClass() {
    resolve.get().prepareTestDirectory();

    final PyCustomMember customMember = new PyCustomMember("Clazz").resolvesToClass("pkg.mod1.Clazz");
    final PsiFile context = resolve.get().getFixture().configureByText("a.py", "");

    final TypeEvalContext typeEvalContext = TypeEvalContext.codeAnalysis(resolve.get().getFixture().getProject(), context);
    final PyResolveContext resolveContext = PyResolveContext.defaultContext(typeEvalContext);

    ReadAction.runBlocking(() -> {
      final PsiElement resolved = customMember.resolve(context, resolveContext);
      assertInstanceOf(PyTypedElement.class, resolved);

      final PyType type = typeEvalContext.getType((PyTypedElement)resolved);
      assertInstanceOf(PyClassType.class, type);
    });
  }

  @Test
  public void testImportAliasTargetReference() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "bar");
  }

  //PY-28685
  @Test
  public void testImplicitImportSelf() {
    resolve.get().prepareTestDirectory();
    assertThat(doMultiResolveAndGetFileUrls("pkg1/pkg2/mod1.py")).containsExactlyInAnyOrder("pkg1/pkg2/mod1.py");
  }

  @Test
  public void testImportResolvesToPkgInit() {
    resolve.get().prepareTestDirectory();
    assertThat(doMultiResolveAndGetFileUrls("pkg1/pkg2/mod1.py")).containsExactlyInAnyOrder("pkg1/pkg2/__init__.py");
  }

  // EA-121262
  @Test
  public void testIncompleteFromImport() {
    resolve.get().assertUnresolved();
  }

  // PY-38322
  @Test
  public void testDunderAllDynamicallyBuiltInHelperFunction() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "bar");
  }

  // PY-38322 PY-39171
  @Test
  public void testImportAttributeFromNestedBinarySubModule() {
    final String testDir = resolve.get().getTestName(true);
    resolve.get().runWithAdditionalClassEntryInSdkRoots(testDir + "/site-packages", () -> {
      resolve.get().runWithAdditionalClassEntryInSdkRoots(testDir + "/python_stubs", () -> {
        PsiFile file = resolve.get().getFixture().configureByFile(testDir + "/ImportAttributeFromNestedBinarySubModule.py");
        assertResolveResult(resolve.get().doResolve(file), PyFunction.class, "func", "binary.py");
      });
    });
  }

  @Test
  public void testImportNestedBinarySubModule() {
    final String testDir = resolve.get().getTestName(true);
    resolve.get().runWithAdditionalClassEntryInSdkRoots(testDir + "/site-packages", () -> {
      resolve.get().runWithAdditionalClassEntryInSdkRoots(testDir + "/python_stubs", () -> {
        for (PsiFile file : resolve.get().getFixture().configureByFiles(testDir + "/import_binary.py",
                                                       testDir + "/import_and_reference_binary.py",
                                                       testDir + "/from_import_binary.py")) {
          assertResolveResult(resolve.get().doResolve(file), PyFile.class, "binary.py", null);
        }
      });
    });
  }

  // PY-45541
  @Test
  public void testCanonicalNameOfNumpyNdarray() {
    Project project = resolve.get().getFixture().getProject();
    final String testDir = resolve.get().getTestName(true);
    resolve.get().runWithAdditionalClassEntryInSdkRoots(testDir + "/site-packages", () -> {
      resolve.get().runWithAdditionalClassEntryInSdkRoots(testDir + "/python_stubs", () -> {
        QualifiedName canonicalImportPath = ReadAction.computeBlocking(() -> {
          PyClass ndarrayClass = assertThat(PyClassNameIndex.findByQualifiedName("numpy.core._multiarray_umath.ndarray",
                                                                                 project, GlobalSearchScope.allScope(project))).singleElement().actual();
          return QualifiedNameFinder.findCanonicalImportPath(ndarrayClass, null);
        });
        assertEquals(QualifiedName.fromDottedString("numpy"), canonicalImportPath);
      });
    });
  }

  // PY-49156
  @Test
  public void testFromPackageImportIntoInitConflictWithAssignment() {
    resolve.get().getFixture().copyDirectoryToProject("fromPackageImportIntoInitConflictWithAssignment/pack", "pack");
    final PsiFile psiFile = resolve.get().getFixture().configureByFile("pack/__init__.py");
    final PsiElement result = resolve.get().doResolve(psiFile);
    assertInstanceOf(PyFile.class, result);
    assertEquals("mod.py", ((PyFile)result).getName());
  }

  // PY-17627
  @Test
  public void testClassAttributeDefinedInClassMethodInOtherFile() {
    resolve.get().assertResolvesTo(PyTargetExpression.class, "attr");
  }
}
