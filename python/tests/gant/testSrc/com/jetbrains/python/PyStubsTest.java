// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.google.common.collect.ImmutableRangeSet;
import com.google.common.collect.Range;
import com.google.common.collect.RangeSet;
import com.intellij.idea.TestFor;
import com.intellij.lang.FileASTNode;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Version;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.PsiManager;
import com.intellij.psi.SingleRootFileViewProvider;
import com.intellij.psi.impl.source.PsiFileImpl;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.ProjectScope;
import com.intellij.psi.stubs.StubElement;
import com.intellij.psi.stubs.StubIndex;
import com.intellij.psi.util.QualifiedName;
import com.intellij.testFramework.DumbModeTestUtils;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ObjectUtils;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PythonFileType;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Components;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.ast.PyAstFunction;
import com.jetbrains.python.codeInsight.typing.PyTypedDictTypeProvider;
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.FutureFeature;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.Property;
import com.jetbrains.python.psi.PyCallable;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyDecorator;
import com.jetbrains.python.psi.PyDecoratorList;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFromImportStatement;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyImportElement;
import com.jetbrains.python.psi.PyNamedParameter;
import com.jetbrains.python.psi.PyParameter;
import com.jetbrains.python.psi.PyPsiFacade;
import com.jetbrains.python.psi.PyRecursiveElementVisitor;
import com.jetbrains.python.psi.PySingleStarParameter;
import com.jetbrains.python.psi.PySlashParameter;
import com.jetbrains.python.psi.PyStatementList;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.PyTypeAliasStatement;
import com.jetbrains.python.psi.PyTypeParameter;
import com.jetbrains.python.psi.PyTypeParameterListOwner;
import com.jetbrains.python.psi.impl.PyBuiltinCache;
import com.jetbrains.python.psi.impl.PyFileImpl;
import com.jetbrains.python.psi.impl.PyFunctionImpl;
import com.jetbrains.python.psi.impl.PythonLanguageLevelPusher;
import com.jetbrains.python.psi.impl.stubs.PyTypingAliasStubType;
import com.jetbrains.python.psi.stubs.PyClassNameIndex;
import com.jetbrains.python.psi.stubs.PyClassStub;
import com.jetbrains.python.psi.stubs.PyDataclassFieldStub;
import com.jetbrains.python.psi.stubs.PyDataclassStub;
import com.jetbrains.python.psi.stubs.PyDataclassTransformDecoratorStub;
import com.jetbrains.python.psi.stubs.PyFileStub;
import com.jetbrains.python.psi.stubs.PyFromImportStatementStub;
import com.jetbrains.python.psi.stubs.PyFunctionStub;
import com.jetbrains.python.psi.stubs.PyImportStatementStub;
import com.jetbrains.python.psi.stubs.PyNamedTupleStub;
import com.jetbrains.python.psi.stubs.PySuperClassIndex;
import com.jetbrains.python.psi.stubs.PyTargetExpressionStub;
import com.jetbrains.python.psi.stubs.PyTypeAliasNameIndex;
import com.jetbrains.python.psi.stubs.PyTypeAliasStatementStub;
import com.jetbrains.python.psi.stubs.PyTypedDictStub;
import com.jetbrains.python.psi.stubs.PyTypingAliasStub;
import com.jetbrains.python.psi.stubs.PyTypingNewTypeStub;
import com.jetbrains.python.psi.stubs.PyVariableNameIndex;
import com.jetbrains.python.psi.stubs.PyVersionSpecificStub;
import com.jetbrains.python.psi.types.PyAnyType;
import com.jetbrains.python.psi.types.PyCallableType;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyNamedTupleType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.PyTypedDictType;
import com.jetbrains.python.psi.types.PyTypingNewTypeFactoryType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import com.jetbrains.python.toolbox.Maybe;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

import static com.jetbrains.python.fixtures.PyTestFixture.assertNotParsed;
import static com.jetbrains.python.fixtures.PyTestFixture.assertType;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/stubs")
@Subsystems.CodeInsight
@Components.Parsing
@Layers.Functional
public class PyStubsTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/stubs/");

  @Test
  public void testStubStructure() {
    // vfile is problematic, but we need an SDK to check builtins
    final Project project = py.get().getFixture().getProject();

    py.get().runWithLanguageLevel(
      LanguageLevel.PYTHON26, // we need 2.6+ for @foo.setter
      () -> {
        final PyFile file = getTestFile();
        ReadAction.runBlocking(() -> {
          final List<PyClass> classes = file.getTopLevelClasses();
          assertEquals(3, classes.size());
          PyClass pyClass = classes.get(0);
          assertEquals("FooClass", pyClass.getName());
          assertEquals("StubStructure.FooClass", pyClass.getQualifiedName());

          final List<PyTargetExpression> attrs = pyClass.getClassAttributes();
          assertEquals(2, attrs.size());
          assertEquals("staticField", attrs.get(0).getName());
          assertTrue(attrs.get(0).getAssignedQName().matches("deco"));

          final PyFunction[] methods = pyClass.getMethods();
          assertEquals(2, methods.length);
          assertEquals("__init__", methods [0].getName());
          assertEquals("fooFunction", methods [1].getName());

          final PyParameter[] parameters = methods[1].getParameterList().getParameters();
          assertFalse(parameters [0].hasDefaultValue());
          assertTrue(parameters [1].hasDefaultValue());

          // decorators
          PyFunction decorated = methods[1];
          PyDecoratorList decos = decorated.getDecoratorList();
          assertNotNull(decos);
          assertNotParsed(file);
          PyDecorator[] da = decos.getDecorators();
          assertNotNull(da);
          assertEquals(1, da.length);
          assertNotParsed(file);
          PyDecorator deco = da[0];
          assertNotNull(deco);
          assertEquals("deco", deco.getName());
          assertNotParsed(file);

          final List<PyTargetExpression> instanceAttrs = pyClass.getInstanceAttributes();
          assertEquals(1, instanceAttrs.size());
          assertEquals("instanceField", instanceAttrs.get(0).getName());

          final List<PyFunction> functions = file.getTopLevelFunctions();
          assertEquals(2, functions.size()); // "deco" and "topLevelFunction"
          PyFunction func = functions.get(0);
          assertEquals("deco", func.getName());

          func = functions.get(1);
          assertEquals("topLevelFunction", func.getName());

          final List<PyTargetExpression> exprs = file.getTopLevelAttributes();
          assertEquals(2, exprs.size());
          assertEquals("top1", exprs.get(0).getName());
          assertEquals("top2", exprs.get(1).getName());

          // properties by call
          pyClass = classes.get(1);
          assertEquals("BarClass", pyClass.getName());

          Property prop = pyClass.findProperty("value", true, null);
          Maybe<PyCallable> maybe_function = prop.getGetter();
          assertTrue(maybe_function.isDefined());
          assertEquals(pyClass.getMethods()[0], maybe_function.value());

          Property setvalueProp = pyClass.findProperty("setvalue", true, null);
          Maybe<PyCallable> setter = setvalueProp.getSetter();
          assertTrue(setter.isDefined());
          assertEquals("__set", setter.value().getName());

          // properties by decorator
          pyClass = classes.get(2);
          assertEquals("BazClass", pyClass.getName());
          prop = pyClass.findProperty("x", true, null);
          maybe_function = prop.getGetter();
          assertTrue(maybe_function.isDefined());
          assertEquals(pyClass.getMethods()[0], maybe_function.value());
          maybe_function = prop.getSetter();
          assertTrue(maybe_function.isDefined());
          assertEquals(pyClass.getMethods()[1], maybe_function.value());

          // ...and the juice:
          assertNotParsed(file);
        });
      }
    );
  }

  // PY-34617
  @Test
  public void testStubStructureWithVersionChecks() {
    final PsiFileImpl file = (PsiFileImpl)getTestFile();
    EdtTestUtil.runInEdtAndWait(() -> {
      element(PyFileStub.class)
        .withChildren(
          element(PyImportStatementStub.class),
          element(PyFunctionStub.class, versionRange("3.0", "3.12")),
          element(PyTypeAliasStatementStub.class, versionLessThan("2.2")),
          element(PyTargetExpressionStub.class, versionRange("2.2", "2.5")),
          element(PyClassStub.class, versionRange("2.5", "3.0"))
            .withChildren(
              element(PyClassStub.class, versionRange("2.5", "3.0"))
                .withChildren(
                  element(PyFunctionStub.class, ImmutableRangeSet.of()),
                  element(PyTargetExpressionStub.class, versionRange("2.5", "3.0"))
                ),
              element(PyTargetExpressionStub.class, ImmutableRangeSet.of())
            ),
          element(PyTargetExpressionStub.class,
                  ImmutableRangeSet.of(Range.greaterThan(Version.parseVersion("2.1")))
                    .intersection(ImmutableRangeSet.unionOf(
                      List.of(Range.atMost(Version.parseVersion("2.2")), Range.greaterThan(Version.parseVersion("3.0")))))),
          element(PyImportStatementStub.class, versionAtMost("2.1")),
          element(PyImportStatementStub.class, versionAtMost("2.1")),
          element(PyFromImportStatementStub.class, versionAtMost("2.1")),
          element(PyFromImportStatementStub.class, versionAtMost("2.1")),
          element(PyFromImportStatementStub.class, versionAtMost("2.1"))
        )
        .test(file.getStub());
    });
  }

  @TestFor(issues = "PY-83189")
  @Test
  public void testContainsVersionMatchesVersions() {
    final PsiFileImpl file = (PsiFileImpl)getTestFile("StubStructureWithVersionChecks.py");
    final List<Version> versions =
      ContainerUtil.map(List.of("2.0", "2.1", "2.2", "2.5", "3.0", "3.11", "3.12", "3.13"), Version::parseVersion);
    final List<StubElement<?>> stubs = new ArrayList<>();
    ReadAction.runBlocking(() -> collectStubs(file.getStub(), stubs));
    int allVersions = 0;
    int someVersions = 0;
    for (StubElement<?> stub : stubs) {
      if (!(stub instanceof PyVersionSpecificStub versionSpecific)) continue;
      if (versionSpecific.getVersions().encloses(Range.all())) {
        allVersions++;
      }
      else {
        someVersions++;
      }
      for (Version version : versions) {
        assertEquals(versionSpecific.getVersions().contains(version), versionSpecific.containsVersion(version), stub + " at " + version);
      }
    }
    assertTrue(allVersions > 0);
    assertTrue(someVersions > 0);
  }

  private static void collectStubs(@NotNull StubElement<?> stub, @NotNull List<StubElement<?>> result) {
    result.add(stub);
    for (StubElement<?> child : stub.getChildrenStubs()) {
      collectStubs(child, result);
    }
  }

  @TestFor(issues = "PY-83189")
  @Test
  public void testVersionSpecificMembersFollowLanguageLevel() {
    final VirtualFile vFile = py.get().getFixture().copyFileToProject(py.get().getTestName(false) + ".py");
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON312, () -> assertMembers(vFile, List.of("new", "common"), List.of("top_new")));
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON311, () -> assertMembers(vFile, List.of("old", "common"), List.of("top_old")));
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON312, () -> assertMembers(vFile, List.of("new", "common"), List.of("top_new")));
  }

  @TestFor(issues = "PY-83189")
  @Test
  public void testMembersFollowSpecifiedLanguageLevel() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final VirtualFile vFile = myFixture.copyFileToProject("VersionSpecificMembersFollowLanguageLevel.py");
    final PsiFile file = ReadAction.computeBlocking(() -> myFixture.getPsiManager().findFile(vFile));
    try {
      PythonLanguageLevelPusher.specifyFileLanguageLevel(vFile, LanguageLevel.PYTHON312);
      assertMembers(vFile, List.of("new", "common"), List.of("top_new"));
      // A specified level reloads no PSI, so only the level stamp can drop the caches of the same file
      PythonLanguageLevelPusher.specifyFileLanguageLevel(vFile, LanguageLevel.PYTHON311);
      ReadAction.runBlocking(() -> assertSame(file, myFixture.getPsiManager().findFile(vFile)));
      assertMembers(vFile, List.of("old", "common"), List.of("top_old"));
    }
    finally {
      PythonLanguageLevelPusher.specifyFileLanguageLevel(vFile, null);
    }
  }

  @TestFor(issues = "PY-83189")
  @Test
  public void testTopLevelAttributesIncludeATargetOfAnExceptClause() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final VirtualFile vFile = myFixture.copyFileToProject("TopLevelAttributeInExceptClause.py");
    final PyFile file = ReadAction.computeBlocking(() -> (PyFile)myFixture.getPsiManager().findFile(vFile));
    assertNotNull(file);
    // An except part is the only part of a compound statement with a stub of its own, so the stub of the file does not
    // hold its children. Without the walk descending into it, the stub answers without `threading` and the AST with it.
    ReadAction.runBlocking(() -> assertThat(ContainerUtil.map(file.getTopLevelAttributes(), PyTargetExpression::getName)).containsExactlyInAnyOrderElementsOf(List.of("GUARDED", "threading")));
    assertNotParsed(file);
  }

  @TestFor(issues = "PY-83189")
  @Test
  public void testTopLevelChildrenAgreeBetweenTheStubAndTheAst() throws IOException {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final VirtualFile vFile = myFixture.copyFileToProject("TopLevelChildrenStubAndAst.py");
    final PyFile stubFile = ReadAction.computeBlocking(() -> (PyFile)myFixture.getPsiManager().findFile(vFile));
    assertNotNull(stubFile);
    // The same text with no stub at all: a file from text is not physical, so nothing stubs it. A parsed physical file
    // keeps a green stub and answers from the stub path again, which would compare that path with itself.
    final PyFile astFile = ReadAction.computeBlocking(() -> (PyFile)PsiFileFactory.getInstance(myFixture.getProject())
      .createFileFromText("fromText.py", PythonFileType.INSTANCE, VfsUtilCore.loadText(vFile)));

    ReadAction.runBlocking(() -> assertNotNull(((PyFileImpl)stubFile).getGreenStub()));
    ReadAction.runBlocking(() -> assertNull(((PyFileImpl)astFile).getGreenStub()));
    assertNotParsed(stubFile);

    // The file guards members by sys.version_info, so both files have to answer for one level
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON312, () -> {
      final List<String> fromStub = describeTopLevelChildren(stubFile);
      // Reading the top-level children of a stub-based file must not load its AST
      assertNotParsed(stubFile);
      final List<String> fromAst = describeTopLevelChildren(astFile);
      assertEquals(fromStub, fromAst, "The AST and the stub report different top-level children");
      // The walk stops at a class and at a function, so nothing nested is top level
      assertFalse(fromAst.toString().contains("Nested"));
      assertFalse(fromAst.toString().contains("LocalClass"));
      assertFalse(fromAst.toString().contains("local_function"));
      assertFalse(fromAst.toString().contains("inner_attr"));
      // The level selects the branch, so the 3.12 members are there and the older ones are not
      assertTrue(fromAst.toString().contains("NewClass"));
      assertFalse(fromAst.toString().contains("OldClass"));
    });
  }

  private static @NotNull List<String> describeTopLevelChildren(@NotNull PyFile file) {
    return ReadAction.computeBlocking(() -> List.of(
      "classes=" + ContainerUtil.map(file.getTopLevelClasses(), PyClass::getName),
      "functions=" + ContainerUtil.map(file.getTopLevelFunctions(), PyFunction::getName),
      "attributes=" + ContainerUtil.map(file.getTopLevelAttributes(), PyTargetExpression::getName),
      "typeAliases=" + ContainerUtil.map(file.getTypeAliasStatements(), PyTypeAliasStatement::getName),
      // Not getText: that forces the AST on a stub-based element, which this test must not do
      "importTargets=" + ContainerUtil.map(file.getImportTargets(), one -> String.valueOf(one.getImportedQName())),
      "fromImports=" + ContainerUtil.map(file.getFromImports(), one -> String.valueOf(one.getImportSourceQName()))));
  }

  @TestFor(issues = "PY-83189")
  @Test
  public void testMembersFollowAMoveBetweenDirectoriesOfDifferentLevels() throws IOException {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final VirtualFile vFile = myFixture.copyFileToProject("VersionSpecificMembersFollowLanguageLevel.py", "old/a.py");
    final VirtualFile oldDir = vFile.getParent();
    final VirtualFile newDir = WriteAction.computeAndWait(() -> oldDir.getParent().createChildDirectory(this, "new"));
    try {
      PythonLanguageLevelPusher.specifyFileLanguageLevel(oldDir, LanguageLevel.PYTHON311);
      PythonLanguageLevelPusher.specifyFileLanguageLevel(newDir, LanguageLevel.PYTHON312);
      final PyFileImpl file = ReadAction.computeBlocking(() -> (PyFileImpl)myFixture.getPsiManager().findFile(vFile));
      assertNotNull(file);
      assertEquals(LanguageLevel.PYTHON311, file.getEffectiveLanguageLevel());
      assertMembers(vFile, List.of("old", "common"), List.of("top_old"));
      // The move specifies no level: each directory keeps the level it was given, so the level stamp does not change.
      // The file takes the level of its new parent, and only the PSI change of the move reports it.
      WriteAction.runAndWait(() -> vFile.move(this, newDir));
      ReadAction.runBlocking(() -> assertSame(file, myFixture.getPsiManager().findFile(vFile)));
      assertEquals(LanguageLevel.PYTHON312, file.getEffectiveLanguageLevel());
      assertMembers(vFile, List.of("new", "common"), List.of("top_new"));
    }
    finally {
      PythonLanguageLevelPusher.specifyFileLanguageLevel(oldDir, null);
      PythonLanguageLevelPusher.specifyFileLanguageLevel(newDir, null);
    }
  }

  @TestFor(issues = "PY-83189")
  @Test
  public void testMembersFollowFileChange() throws IOException {
    final VirtualFile vFile = py.get().getFixture().copyFileToProject(py.get().getTestName(false) + ".py");
    assertMembers(vFile, List.of("first"), List.of("f"));
    WriteAction.runAndWait(() -> VfsUtil.saveText(vFile, """
      class A:
          def first(self): ...
          def second(self): ...


      def f(): ...
      def g(): ...
      """));
    assertMembers(vFile, List.of("first", "second"), List.of("f", "g"));
  }

  @TestFor(issues = "PY-83189")
  @Test
  public void testMethodsFollowEditOfClass() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("a.py", """
      class A:
          def first(self): ...
      """);
    final PyClass cls = ReadAction.computeBlocking(() -> ((PyFile)myFixture.getFile()).findTopLevelClass("A"));
    assertNotNull(cls);
    ReadAction.runBlocking(() -> assertThat(ContainerUtil.map(cls.getMethods(), PyFunction::getName)).containsExactlyInAnyOrder("first"));
    final Document document = myFixture.getEditor().getDocument();
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      document.insertString(document.getTextLength(), "    def second(self): ...\n");
      PsiDocumentManager.getInstance(myFixture.getProject()).commitDocument(document);
    });
    // The same class object, so the methods come from its cache
    ReadAction.runBlocking(() -> {
      assertTrue(cls.isValid());
      assertThat(ContainerUtil.map(cls.getMethods(), PyFunction::getName)).containsExactlyInAnyOrder("first", "second");
    });
  }

  /** Checks the methods of the class {@code A} and the top-level functions of the file, and that the stub answers both. */
  private void assertMembers(@NotNull VirtualFile vFile, @NotNull List<String> methods, @NotNull List<String> functions) {
    final PyFile file = ReadAction.computeBlocking(() -> (PyFile)py.get().getFixture().getPsiManager().findFile(vFile));
    assertNotNull(file);
    final PyClass cls = ReadAction.computeBlocking(() -> file.findTopLevelClass("A"));
    assertNotNull(cls);
    assertThat(ContainerUtil.map(cls.getMethods(), PyFunction::getName)).containsExactlyInAnyOrderElementsOf(methods);
    assertThat(ContainerUtil.map(file.getTopLevelFunctions(), PyFunction::getName)).containsExactlyInAnyOrderElementsOf(functions);
    assertNotParsed(file);
  }

  @Test
  public void testLoadingDeeperTreeRemainsKnownPsiElement() {
    final PyFile file = getTestFile();
    ReadAction.runBlocking(() -> {
      final List<PyClass> classes = file.getTopLevelClasses();
      assertEquals(1, classes.size());
      PyClass pyClass = classes.get(0);

      assertEquals("SomeClass", pyClass.getName());

      assertNotParsed(file);

      // load the tree now
      final PyStatementList statements = pyClass.getStatementList();
      assertNotNull(((PyFileImpl)file).getTreeElement());

      final PsiElement[] children = file.getChildren();

      assertEquals(1, children.length);
      assertSame(pyClass, children[0]);
    });
  }

  @Test
  public void testLoadingTreeRetainsKnownPsiElement() {
    final PyFile file = getTestFile();
    ReadAction.runBlocking(() -> {
      final List<PyClass> classes = file.getTopLevelClasses();
      assertEquals(1, classes.size());
      PyClass pyClass = classes.get(0);

      assertEquals("SomeClass", pyClass.getName());

      assertNotParsed(file);

      final PsiElement[] children = ReadAction.computeBlocking(() -> file.getChildren()); // Load the tree

      assertNotNull(((PyFileImpl)file).getTreeElement());
      assertEquals(1, children.length);
      assertSame(pyClass, children[0]);
    });
  }

  @Test
  public void testRenamingUpdatesTheStub() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PyFile file = getTestFile("LoadingTreeRetainsKnownPsiElement.py");
    final List<PyClass> classes = ReadAction.computeBlocking(() -> file.getTopLevelClasses());
    assertEquals(1, classes.size());
    final PyClass pyClass = classes.get(0);

    assertEquals("SomeClass", pyClass.getName());

    // Ensure we haven't loaded the tree yet.
    final PyFileImpl fileImpl = (PyFileImpl)file;
    assertNull(fileImpl.getTreeElement());

    final PsiElement[] children = ReadAction.computeBlocking(() -> file.getChildren()); // Load the tree

    assertNotNull(fileImpl.getTreeElement());
    assertEquals(1, children.length);
    assertSame(pyClass, children[0]);

    WriteCommandAction.writeCommandAction(myFixture.getProject(), fileImpl).run(() -> {
      pyClass.setName("RenamedClass");
      assertEquals("RenamedClass", pyClass.getName());
    });

    StubElement fileStub = ReadAction.computeBlocking(() -> fileImpl.getStub());
    assertNull(fileStub, "There should be no stub if file holds tree element");

    WriteCommandAction.writeCommandAction(myFixture.getProject(), fileImpl).run(() -> ((SingleRootFileViewProvider)fileImpl.getViewProvider()).onContentReload());
    ReadAction.runBlocking(() -> {
      assertNull(fileImpl.getTreeElement()); // Test unload succeeded.

      assertEquals("RenamedClass", fileImpl.getTopLevelClasses().get(0).getName());
    });
  }

  @Test
  public void testImportStatement() {
    final PyFileImpl file = (PyFileImpl) getTestFile();

    final List<PyFromImportStatement> fromImports = ReadAction.computeBlocking(() -> file.getFromImports());
    assertEquals(1, fromImports.size());
    final PyFromImportStatement fromImport = fromImports.get(0);
    final PyImportElement[] importElements = fromImport.getImportElements();
    assertEquals(1, importElements.length);
    assertEquals("argv", importElements [0].getVisibleName());
    assertFalse(fromImport.isStarImport());
    assertEquals(0, fromImport.getRelativeLevel());
    final QualifiedName qName = fromImport.getImportSourceQName();
    assertThat(qName.getComponents()).containsExactlyInAnyOrder("sys");

    final List<PyImportElement> importTargets = file.getImportTargets();
    assertEquals(1, importTargets.size());
    final PyImportElement importElement = importTargets.get(0);
    final QualifiedName importQName = importElement.getImportedQName();
    assertThat(importQName.getComponents()).containsExactlyInAnyOrder("os", "path");

    assertNotParsed(file);
  }

  @TestFor(issues = "PY-91818")
  @Test
  public void testLazyRelativeImportStatement() {
    final PyFileImpl file = (PyFileImpl)getTestFile();

    final List<PyFromImportStatement> fromImports = ReadAction.computeBlocking(() -> file.getFromImports());
    assertEquals(2, fromImports.size());
    assertEquals(1, fromImports.getFirst().getRelativeLevel());
    assertEquals(2, fromImports.get(1).getRelativeLevel());

    assertNotParsed(file);
  }

  @Test
  public void testDunderAll() {
    final PyFileImpl file = (PyFileImpl) getTestFile();
    final List<String> all = ReadAction.computeBlocking(() -> file.getDunderAll());
    assertThat(all).containsExactlyInAnyOrder("foo", "bar");
    assertNotParsed(file);
  }

  @Test
  public void testDynamicDunderAll() {
    final PyFileImpl file = (PyFileImpl) getTestFile();
    final List<String> all = ReadAction.computeBlocking(() -> file.getDunderAll());
    assertNull(all);
    assertNotParsed(file);
  }

  @Test
  public void testAugAssignDunderAll() {
    final PyFileImpl file = (PyFileImpl) getTestFile();
    final List<String> all = ReadAction.computeBlocking(() -> file.getDunderAll());
    assertNull(all);
    assertNotParsed(file);
  }

  @Test
  public void testDunderAllAsSum() {
    final PyFileImpl file = (PyFileImpl) getTestFile();
    final List<String> all = ReadAction.computeBlocking(() -> file.getDunderAll());
    assertThat(all).containsExactlyInAnyOrder("md5", "sha1", "algorithms_guaranteed", "algorithms_available");
    assertNotParsed(file);
  }

  @Test
  public void testSlots() {
    final PyFileImpl file = (PyFileImpl) getTestFile();
    ReadAction.runBlocking(() -> {
      final PyClass pyClass = file.getTopLevelClasses().get(0);
      assertThat(pyClass.getSlots(null)).containsExactlyInAnyOrder("foo", "bar");
      assertNotParsed(file);
    });
  }

  @Test
  public void testImportInTryExcept() {
    final PyFileImpl file = (PyFileImpl) getTestFile();
    final PsiElement element = ReadAction.computeBlocking(() -> file.findExportedName("sys"));
    assertTrue(element instanceof PyImportElement, element != null ? element.toString() : "null");
    assertNotParsed(file);
  }

  @Test
  public void testNameInExcept() {
    final PyFileImpl file = (PyFileImpl) getTestFile();
    final PsiElement element = ReadAction.computeBlocking(() -> file.findExportedName("md5"));
    assertTrue(element instanceof PyTargetExpression, element != null ? element.toString() : "null");
    assertNotParsed(file);
  }

  @Test
  public void testVariableIndex() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    getTestFile();
    ReadAction.runBlocking(() -> {
      GlobalSearchScope scope = GlobalSearchScope.allScope(myFixture.getProject());
      Collection<PyTargetExpression> result = PyVariableNameIndex.find("xyzzy", myFixture.getProject(), scope);
      assertEquals(1, result.size());
      assertEquals(0, PyVariableNameIndex.find("shazam", myFixture.getProject(), scope).size());
      assertEquals(0, PyVariableNameIndex.find("boohoo", myFixture.getProject(), scope).size());
      assertEquals(0, PyVariableNameIndex.find("__all__", myFixture.getProject(), scope).size());
    });
  }

  @Test
  public void testImportInExcept() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON26, () -> {
      final PyFileImpl file = (PyFileImpl)getTestFile();
      final PsiElement element = ReadAction.computeBlocking(() -> file.getElementNamed("tzinfo"));
      assertTrue(element instanceof PyClass, element != null ? element.toString() : "null");
      assertNotParsed(file);
    });
  }

  @Test
  public void testImportFeatures() {
    final PyFileImpl file = (PyFileImpl) getTestFile();
    ReadAction.runBlocking(() -> {
      assertTrue(file.hasImportFromFuture(FutureFeature.DIVISION));
      assertTrue(file.hasImportFromFuture(FutureFeature.UNICODE_LITERALS));
      assertNotParsed(file);
    });
  }

  @Test
  public void testIfNameMain() {  // PY-4008
    final PyFileImpl file = (PyFileImpl) getTestFile();
    ensureVariableNotInIndex("xyzzy");
    assertNotParsed(file);
    ReadAction.runBlocking(() -> file.acceptChildren(new PyRecursiveElementVisitor()));  // assert no error on switching from stub to AST
    assertNotNull(file.getTreeElement());
  }

  @Test
  public void testVariableInComprehension() {  // PY-4029
    ensureVariableNotInIndex("xyzzy");
  }

  @Test
  public void testWrappedStaticMethod() {
    final PyFileImpl file = (PyFileImpl) getTestFile();
    final PyClass pyClass = ReadAction.computeBlocking(() -> file.getTopLevelClasses().get(0));
    final PyFunction[] methods = pyClass.getMethods();
    assertEquals(1, methods.length);
    final PyFunction.Modifier modifier = methods[0].getModifier();
    assertEquals(PyAstFunction.Modifier.STATICMETHOD, modifier);
    assertNotParsed(file);
  }

  @TestFor(classes = PyFunctionImpl.class)
  @Test
  public void testWrappedModifiersOfSiblings() {
    PyFileImpl file = (PyFileImpl)getTestFile();
    ReadAction.runBlocking(() -> assertWrappedModifiersOfSiblings(file));
    assertNotParsed(file);
    ReadAction.runBlocking(() -> {
      assertNotNull(file.getNode());
      assertWrappedModifiersOfSiblings(file);
    });
  }

  private static void assertWrappedModifiersOfSiblings(@NotNull PyFile file) {
    Map<String, PyAstFunction.Modifier> modifiers = new LinkedHashMap<>();
    for (PyFunction method : file.getTopLevelClasses().get(0).getMethods()) {
      modifiers.put(method.getName(), method.getModifier());
    }
    Map<String, PyAstFunction.Modifier> expected = new LinkedHashMap<>();
    expected.put("plain", null);
    expected.put("static_wrapped", PyAstFunction.Modifier.STATICMETHOD);
    expected.put("class_wrapped", PyAstFunction.Modifier.CLASSMETHOD);
    expected.put("wrapped_twice", PyAstFunction.Modifier.STATICMETHOD);
    expected.put("defined_later", null);
    assertEquals(expected, modifiers);
  }

  @TestFor(classes = PyFunctionImpl.class)
  @Test
  public void testWrappedModifierFollowsFileChange() throws IOException {
    VirtualFile vFile = py.get().getFixture().copyFileToProject(py.get().getTestName(false) + ".py");
    assertEquals(Collections.singletonList(null), stubModifiersOfMethods(vFile));
    WriteAction.runAndWait(() -> VfsUtil.saveText(vFile, """
      class A:
          def foo(x): pass
          foo = staticmethod(foo)
      """));
    assertEquals(List.of(PyAstFunction.Modifier.STATICMETHOD), stubModifiersOfMethods(vFile));
  }

  private @NotNull List<PyAstFunction.Modifier> stubModifiersOfMethods(@NotNull VirtualFile vFile) {
    return ReadAction.computeBlocking(() -> {
      PyFile file = (PyFile)py.get().getFixture().getPsiManager().findFile(vFile);
      assertNotNull(file);
      List<PyAstFunction.Modifier> modifiers = ContainerUtil.map(file.getTopLevelClasses().get(0).getMethods(), PyFunction::getModifier);
      assertNotParsed(file);
      return modifiers;
    });
  }

  @TestFor(classes = PyFunctionImpl.class)
  @Test
  public void testWrappedModifierFollowsEditOfSibling() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("a.py", """
      class A:
          def foo(x): pass
      """);
    PyFunction foo = ReadAction.computeBlocking(() -> {
      assertNotNull(myFixture.getFile().getNode());
      PyClass cls = ((PyFile)myFixture.getFile()).findTopLevelClass("A");
      assertNotNull(cls);
      return cls.findMethodByName("foo", false, null);
    });
    assertNotNull(foo);
    ReadAction.runBlocking(() -> assertNull(foo.getModifier()));
    Document document = myFixture.getEditor().getDocument();
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      document.insertString(document.getTextLength(), "    foo = staticmethod(foo)\n");
      PsiDocumentManager.getInstance(myFixture.getProject()).commitDocument(document);
    });
    // The same function object, so the modifier comes from the cache of its parent
    ReadAction.runBlocking(() -> {
      assertTrue(foo.isValid());
      assertEquals(PyAstFunction.Modifier.STATICMETHOD, foo.getModifier());
    });
  }

  @Test
  public void testBuiltinAncestor() {
    final PyFileImpl file = (PyFileImpl) getTestFile();
    ReadAction.runBlocking(() -> {
      final PyClass pyClass = file.getTopLevelClasses().get(0);
      final PyClass cls = pyClass.getAncestorClasses(null).iterator().next();
      assertNotNull(cls);
      assertNotParsed(file);
    });
  }

  private void ensureVariableNotInIndex(String name) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    getTestFile();
    GlobalSearchScope scope = GlobalSearchScope.allScope(myFixture.getProject());
    Collection<PyTargetExpression> result = ReadAction.computeBlocking(() -> PyVariableNameIndex.find(name, myFixture.getProject(), scope));
    assertEquals(0, result.size());
  }

  // ---

  private PyFile getTestFile() {
    return getTestFile(py.get().getTestName(false) + ".py");
  }

  private PyFile getTestFile(final String fileName) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    VirtualFile sourceFile = myFixture.copyFileToProject(fileName);
    PsiFile psiFile = ReadAction.computeBlocking(() -> myFixture.getPsiManager().findFile(sourceFile));
    return (PyFile)psiFile;
  }

  @Test
  public void testStubIndexMismatch() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    VirtualFile vFile = myFixture.getTempDirFixture().createFile("foo.py");
    final Project project = myFixture.getProject();
    PsiFileImpl fooPyFile = ReadAction.computeBlocking(() -> (PsiFileImpl)PsiManager.getInstance(project).findFile(vFile));
    assertNotNull(fooPyFile);
    final Document fooDocument = ReadAction.computeBlocking(() -> fooPyFile.getViewProvider().getDocument());
    assertNotNull(fooDocument);
    final Collection<PyClass> classes = ReadAction.computeBlocking(() -> PyClassNameIndex.find("Foo123", project, GlobalSearchScope.allScope(project)));
    assertEquals(0, classes.size());
    WriteCommandAction.writeCommandAction(project, fooPyFile).run(() -> fooDocument.setText("class Foo123: pass"));
    final PsiDocumentManager documentManager = PsiDocumentManager.getInstance(project);
    EdtTestUtil.runInEdtAndWait(() -> documentManager.commitDocument(fooDocument));
    documentManager.performForCommittedDocument(fooDocument, () -> {
      fooPyFile.setTreeElementPointer(null);
      //classes = PyClassNameIndex.find("Foo", project, GlobalSearchScope.allScope(project));
      //fooPyFile.unloadContent();
      DumbModeTestUtils.runInDumbModeSynchronously(project, () -> {
        assertEquals(1, ((PyFile)fooPyFile).getTopLevelClasses().size());
        if (Registry.is("ide.dumb.mode.check.awareness")) {
          assertFalse(fooPyFile.isContentsLoaded());
        }
      });
      final Collection<PyClass> committedClasses = PyClassNameIndex.find("Foo123", project, GlobalSearchScope.allScope(project));
      assertEquals(1, committedClasses.size());
    });
  }

  @Test
  public void testTargetExpressionDocString() {
    final PyFile file = getTestFile();
    final PyClass c = ReadAction.computeBlocking(() -> file.findTopLevelClass("C"));
    assertNotNull(c);
    final PyTargetExpression foo = c.findClassAttribute("foo", false, null);
    final String docString = foo.getDocStringValue();
    assertEquals("Foo docstring.", docString);
  }

  @Test
  public void testTargetExpressionArgument() {
    final PyFile file = getTestFile();
    final PyFunction function = ReadAction.computeBlocking(() -> file.findTopLevelFunction("f"));
    assertNotNull(function);
    final PyTargetExpressionStub targetExpressionStub = (PyTargetExpressionStub)function.getStub().findChildStubByElementType(PyElementTypes.TARGET_EXPRESSION);
    assertNotNull(targetExpressionStub);
    assertEquals("number", targetExpressionStub.getName());
  }

  @Test
  public void testMetaClass() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> {
      final PyFile file = getTestFile();
      ReadAction.runBlocking(() -> {
        final PyClass c = file.findTopLevelClass("C");
        assertNotNull(c);
        final TypeEvalContext context = TypeEvalContext.codeInsightFallback(py.get().getFixture().getProject());
        assertNotNull(c.getMetaClassType(false, context));
        final PyClass d = file.findTopLevelClass("D");
        assertNotNull(d);
        assertNotNull(d.getMetaClassType(false, context));
        assertNotParsed(file);
      });
    });
  }

  // PY-18254
  @Test
  public void testFunctionTypeComment() {
    final PyFile file = getTestFile();
    final PyFunction func = ReadAction.computeBlocking(() -> file.findTopLevelFunction("func"));
    assertNotNull(func);
    final String annotation = func.getTypeCommentAnnotation();
    assertEquals("(str) -> int", annotation);
    assertNotParsed(file);
  }

  @Test
  public void testFullyQualifiedNamedTuple() {
    doTestNamedTuple(
      QualifiedName.fromDottedString("collections.namedtuple")
    );
  }

  @Test
  public void testFullyQualifiedNamedTupleWithAs() {
    doTestNamedTuple(
      QualifiedName.fromDottedString("C.namedtuple")
    );
  }

  @Test
  public void testImportedNamedTuple() {
    doTestNamedTuple(
      QualifiedName.fromComponents("namedtuple")
    );
  }

  @Test
  public void testImportedNamedTupleWithAs() {
    doTestNamedTuple(
      QualifiedName.fromComponents("NT")
    );
  }

  @Test
  public void testNamedTupleFieldsSequence() {
    doTestNamedTupleArguments();
  }

  @Test
  public void testNamedTupleNameReference() {
    doTestNamedTupleArguments();
  }

  // PY-29983
  @Test
  public void testNamedTupleNameKeyword() {
    doTestNamedTupleArguments();
  }

  @Test
  public void testNamedTupleFieldsReference() {
    doTestNamedTupleArguments();
  }

  // PY-29983
  @Test
  public void testNamedTupleFieldsKeyword() {
    doTestNamedTupleArguments();
  }

  @Test
  public void testNamedTupleNameChain() {
    doTestNamedTupleArguments();
  }

  @Test
  public void testNamedTupleFieldsChain() {
    doTestNamedTupleArguments();
  }

  @Test
  public void testImportedNamedTupleName() {
    doTestUnsupportedNamedTuple(getTestFile());
  }

  @Test
  public void testImportedNamedTupleFields() {
    doTestUnsupportedNamedTuple(getTestFile());
  }

  @Test
  public void testFullyQualifiedTypingNamedTuple() {
    doTestTypingNamedTuple(
      QualifiedName.fromDottedString("typing.NamedTuple")
    );
  }

  @Test
  public void testFullyQualifiedTypingNamedTupleWithAs() {
    doTestTypingNamedTuple(
      QualifiedName.fromDottedString("T.NamedTuple")
    );
  }

  @Test
  public void testImportedTypingNamedTuple() {
    doTestTypingNamedTuple(
      QualifiedName.fromComponents("NamedTuple")
    );
  }

  @Test
  public void testImportedTypingNamedTupleWithAs() {
    doTestTypingNamedTuple(
      QualifiedName.fromComponents("NT")
    );
  }

  @Test
  public void testTypingNamedTupleNameReference() {
    doTestTypingNamedTupleArguments();
  }

  // PY-34134
  @Test
  public void testTypingNamedTupleNameKeyword() {
    doTestTypingNamedTupleArguments();
  }

  @Test
  public void testTypingNamedTupleFieldsReference() {
    doTestTypingNamedTupleArguments();
  }

  // PY-34134
  @Test
  public void testTypingNamedTupleFieldsKeyword() {
    doTestTypingNamedTupleArguments();
  }

  @Test
  public void testTypingNamedTupleNameChain() {
    doTestTypingNamedTupleArguments();
  }

  @Test
  public void testTypingNamedTupleFieldsChain() {
    doTestTypingNamedTupleArguments();
  }

  @Test
  public void testImportedTypingNamedTupleName() {
    doTestUnsupportedTypingNamedTuple(getTestFile());
  }

  @Test
  public void testImportedTypingNamedTupleFields() {
    doTestUnsupportedTypingNamedTuple(getTestFile());
  }

  @Test
  public void testFullyQualifiedTypingNamedTupleKwargs() {
    doTestTypingNamedTuple(
      QualifiedName.fromDottedString("typing.NamedTuple")
    );
  }

  @Test
  public void testFullyQualifiedTypingNamedTupleKwargsWithAs() {
    doTestTypingNamedTuple(
      QualifiedName.fromDottedString("T.NamedTuple")
    );
  }

  @Test
  public void testImportedTypingNamedTupleKwargs() {
    doTestTypingNamedTuple(
      QualifiedName.fromComponents("NamedTuple")
    );
  }

  @Test
  public void testImportedTypingNamedTupleKwargsWithAs() {
    doTestTypingNamedTuple(
      QualifiedName.fromComponents("NT")
    );
  }

  @Test
  public void testTypingNamedTupleKwargsNameReference() {
    doTestTypingNamedTupleArguments();
  }

  @Test
  public void testTypingNamedTupleKwargsNameChain() {
    doTestTypingNamedTupleArguments();
  }

  @Test
  public void testImportedTypingNamedTupleKwargsName() {
    doTestUnsupportedTypingNamedTuple(getTestFile());
  }

  @Test
  public void testImportedTypingNamedTupleKwargsFields() {
    doTestUnsupportedTypingNamedTuple(getTestFile());
  }

  private void doTestNamedTuple(@NotNull QualifiedName expectedCalleeName) {
    doTestNamedTuple("name", Collections.singletonList("field"), Collections.singletonList(PyNames.UNKNOWN_TYPE), expectedCalleeName);
  }

  private void doTestTypingNamedTuple(@NotNull QualifiedName expectedCalleeName) {
    doTestNamedTuple("name", Collections.singletonList("field"), Collections.singletonList("str"), expectedCalleeName);
  }

  private void doTestNamedTupleArguments() {
    doTestNamedTuple("name", Arrays.asList("x", "y"), Arrays.asList(PyNames.UNKNOWN_TYPE, PyNames.UNKNOWN_TYPE), QualifiedName.fromComponents("namedtuple"));
  }

  private void doTestTypingNamedTupleArguments() {
    doTestNamedTuple("name", Arrays.asList("x", "y"), Arrays.asList("str", "int"), QualifiedName.fromComponents("NamedTuple"));
  }

  private void doTestNamedTuple(@NotNull String expectedName,
                                @NotNull List<String> expectedFieldsNames,
                                @NotNull List<String> expectedFieldsTypes,
                                @NotNull QualifiedName expectedCalleeName) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PyFile file = getTestFile();

    ReadAction.runBlocking(() -> {
      final PyTargetExpression attribute = file.findTopLevelAttribute("nt");
      assertNotNull(attribute);

      final PyNamedTupleStub stub = attribute.getStub().getCustomStub(PyNamedTupleStub.class);
      assertNotNull(stub);
      assertEquals(expectedCalleeName, stub.getCalleeName());

      final PyType typeFromStub = TypeEvalContext.codeInsightFallback(myFixture.getProject()).getType(attribute);
      doTestNamedTuple(expectedName, expectedFieldsNames, expectedFieldsTypes, typeFromStub);
      assertNotParsed(file);

      final FileASTNode astNode = file.getNode();
      assertNotNull(astNode);

      final PyType typeFromAst = TypeEvalContext.userInitiated(myFixture.getProject(), file).getType(attribute);
      doTestNamedTuple(expectedName, expectedFieldsNames, expectedFieldsTypes, typeFromAst);
    });
  }

  private void doTestUnsupportedNamedTuple(@NotNull PsiElement anchor) {
    doTestUnsupportedNT(
      (typeFromAst, context) -> {
        assertInstanceOf(PyCallableType.class, typeFromAst);

        final PyType returnType = ((PyCallableType)typeFromAst).getReturnType(context);
        assertEquals(PyBuiltinCache.getInstance(anchor).getTupleType(), returnType);
      }
    );
  }

  private void doTestUnsupportedTypingNamedTuple(@NotNull PsiElement anchor) {
    final PsiElement member = ReadAction.computeBlocking(() -> PyPsiFacade.getInstance(anchor.getProject()).createClassByQName(PyTypingTypeProvider.NAMEDTUPLE, anchor));
    assertInstanceOf(PyClass.class, member);

    doTestUnsupportedNT(
      (typeFromAst, context) -> {
        assertInstanceOf(PyClassType.class, typeFromAst);
        assertEquals(member, ((PyClassType)typeFromAst).getPyClass());
      }
    );
  }

  private void doTestUnsupportedNT(@NotNull BiConsumer<? super PyType, ? super TypeEvalContext> typeFromAstChecker) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PyFile file = getTestFile();
    ReadAction.runBlocking(() -> {
      final PyTargetExpression attribute = file.findTopLevelAttribute("nt");
      assertNotNull(attribute);

      final PyType typeFromStub = TypeEvalContext.codeInsightFallback(myFixture.getProject()).getType(attribute);
      assertEquals(PyAnyType.getUnknown(), typeFromStub);
      assertNotParsed(file);

      final FileASTNode astNode = file.getNode();
      assertNotNull(astNode);

      final TypeEvalContext context = TypeEvalContext.userInitiated(myFixture.getProject(), file);
      typeFromAstChecker.accept(context.getType(attribute), context);
    });
  }

  private static void doTestNamedTuple(@NotNull String expectedName,
                                       @NotNull List<String> expectedFieldsNames,
                                       @NotNull List<String> expectedFieldsTypes,
                                       @Nullable PyType type) {
    assertInstanceOf(PyNamedTupleType.class, type);

    final PyNamedTupleType namedTupleType = (PyNamedTupleType)type;

    assertEquals(expectedName, namedTupleType.getName());

    final Iterator<String> fieldsNamesIterator = expectedFieldsNames.iterator();
    final Iterator<String> fieldsTypesIterator = expectedFieldsTypes.iterator();

    for (Map.Entry<String, PyNamedTupleType.FieldTypeAndDefaultValue> entry : namedTupleType.getFields().entrySet()) {
      assertTrue(fieldsNamesIterator.hasNext());
      assertTrue(fieldsTypesIterator.hasNext());

      final String fieldName = entry.getKey();
      final PyNamedTupleType.FieldTypeAndDefaultValue fieldTypeAndDefaultValue = entry.getValue();

      assertEquals(fieldsNamesIterator.next(), fieldName);

      final PyType fieldType = fieldTypeAndDefaultValue.getType();
      assertEquals(fieldsTypesIterator.next(), fieldType == null ? null : fieldType.getName());
      assertNull(fieldTypeAndDefaultValue.getDefaultValue());
    }

    assertFalse(fieldsNamesIterator.hasNext());
    assertFalse(fieldsTypesIterator.hasNext());
  }

  // PY-19461
  @Test
  public void testInheritorsWhenSuperClassImportedWithAs() {
    final PyFile file1 = getTestFile("inheritorsWhenSuperClassImportedWithAs/a.py");
    final PyFile file2 = getTestFile("inheritorsWhenSuperClassImportedWithAs/b.py");

    final Project project = py.get().getFixture().getProject();

    final Collection<PyClass> classes =
      ReadAction.computeBlocking(() -> StubIndex.getElements(PySuperClassIndex.KEY, "C", project, ProjectScope.getAllScope(project), PyClass.class));

    assertEquals(1, classes.size());
    assertEquals("D", classes.iterator().next().getName());

    assertNotParsed(file1);
    assertNotParsed(file2);
  }

  // PY-19461
  @Test
  public void testAncestorsWhenSuperClassImportedWithAs() {
    final PyFile file1 = getTestFile("inheritorsWhenSuperClassImportedWithAs/a.py");
    final PyFile file2 = getTestFile("inheritorsWhenSuperClassImportedWithAs/b.py");

    final PyClass pyClass = ReadAction.computeBlocking(() -> file2.findTopLevelClass("D"));
    assertNotNull(pyClass);

    final Map<QualifiedName, QualifiedName> superClasses = pyClass.getStub().getSuperClasses();
    assertEquals(1, superClasses.size());
    assertEquals(QualifiedName.fromComponents("C"), superClasses.get(QualifiedName.fromComponents("C2")));

    assertNotParsed(file1);
    assertNotParsed(file2);
  }

  @Test
  public void testAncestorsWhenSuperClassImportedWithQName() {
    final PyFile file1 = getTestFile("ancestorsWhenSuperClassImportedWithQName/a.py");
    final PyFile file2 = getTestFile("ancestorsWhenSuperClassImportedWithQName/b.py");

    final PyClass pyClass = ReadAction.computeBlocking(() -> file2.findTopLevelClass("B"));
    assertNotNull(pyClass);

    final Map<QualifiedName, QualifiedName> superClasses = pyClass.getStub().getSuperClasses();
    assertEquals(1, superClasses.size());
    assertEquals(QualifiedName.fromDottedString("A.A"), superClasses.get(QualifiedName.fromDottedString("A.A")));

    assertNotParsed(file1);
    assertNotParsed(file2);
  }

  @Test
  public void testVariableAnnotationsInExternalFiles() {
    final PyFile current = getTestFile(py.get().getTestName(true) + "/main.py");
    final PyFile external = getTestFile(py.get().getTestName(true) + "/lib.py");
    final PyTargetExpression attr = ReadAction.computeBlocking(() -> current.findTopLevelAttribute("x"));
    assertNotNull(attr);
    final TypeEvalContext context = TypeEvalContext.codeAnalysis(py.get().getFixture().getProject(), current);
    assertType("int", attr, context);
    assertNotParsed(external);
  }

  // PY-18816
  @Test
  public void testParameterAnnotation() {
    final PyFile file = getTestFile();
    final PyFunction func = ReadAction.computeBlocking(() -> file.findTopLevelFunction("func"));
    final PyNamedParameter param = func.getParameterList().findParameterByName("x");
    final String annotation = param.getAnnotationValue();
    assertEquals("int", annotation);
    assertNotParsed(file);
    final TypeEvalContext context = TypeEvalContext.codeInsightFallback(py.get().getFixture().getProject());
    assertType("int", param, context);
    assertNotParsed(file);
  }

  // PY-18816
  @Test
  public void testFunctionAnnotation() {
    final PyFile file = getTestFile();
    final PyFunction func = ReadAction.computeBlocking(() -> file.findTopLevelFunction("func"));
    final String annotation = func.getAnnotationValue();
    assertEquals("int", annotation);
    assertNotParsed(file);
    assertType("def func() -> int", func, TypeEvalContext.codeInsightFallback(py.get().getFixture().getProject()));
    assertNotParsed(file);
  }

  // PY-18816
  @Test
  public void testVariableAnnotation() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PyFile file = getTestFile();
    final PyTargetExpression assignmentTarget = ReadAction.computeBlocking(() -> file.findTopLevelAttribute("x"));
    final String assignmentAnnotation = assignmentTarget.getAnnotationValue();
    assertEquals("int", assignmentAnnotation);
    assertNotParsed(file);
    assertType("int", assignmentTarget, TypeEvalContext.codeInsightFallback(myFixture.getProject()));
    assertNotParsed(file);

    final PyTargetExpression typeDecTarget = file.findTopLevelAttribute("y");
    final String typeDecAnnotation = typeDecTarget.getAnnotationValue();
    assertEquals("str", typeDecAnnotation);
    assertNotParsed(file);
    assertType("str", typeDecTarget, TypeEvalContext.codeInsightFallback(myFixture.getProject()));
    assertNotParsed(file);
  }

  // PY-18816
  @Test
  public void testAttributeTypeDeclaration() {
    final PyFile file = getTestFile();
    final PyClass pyClass = ReadAction.computeBlocking(() -> file.findTopLevelClass("MyClass"));
    final TypeEvalContext context = TypeEvalContext.codeInsightFallback(py.get().getFixture().getProject());
    final PyTargetExpression classAttr = pyClass.findClassAttribute("foo", false, context);
    assertType("str", classAttr, context);

    final PyTargetExpression instAttr = pyClass.findInstanceAttribute("bar", false);
    assertType("int", instAttr, context);
    assertNotParsed(file);
  }

  // PY-18816
  @Test
  public void testTypeAliasInParameterAnnotation() {
    final PyFile file = getTestFile();
    final PyFunction func = ReadAction.computeBlocking(() -> file.findTopLevelFunction("func"));
    final PyNamedParameter param = func.getParameterList().findParameterByName("x");
    assertType("dict[str, Any]", param, TypeEvalContext.codeInsightFallback(py.get().getFixture().getProject()));
    assertNotParsed(file);
  }

  // PY-18816
  @Test
  public void testTypeAliasStubs() {
    final PyFile file = getTestFile();
    final List<PyTargetExpression> attributes = ReadAction.computeBlocking(() -> file.getTopLevelAttributes());
    for (PyTargetExpression attr : attributes) {
      assertHasTypingAliasStub(attr.getName().endsWith("_ok"), attr);
    }

    final PyTargetExpression referenceAlias = file.findTopLevelAttribute("plain_ref");
    final PyTargetExpressionStub referenceAliasStub = referenceAlias.getStub();
    assertEquals(PyTargetExpressionStub.InitializerType.ReferenceExpression, referenceAliasStub.getInitializerType());
    assertEquals(QualifiedName.fromDottedString("foo.bar.baz"), referenceAliasStub.getInitializer());

    final PyClass pyClass = file.findTopLevelClass("C");
    final TypeEvalContext context = TypeEvalContext.codeInsightFallback(py.get().getFixture().getProject());
    final PyTargetExpression classAttr = pyClass.findClassAttribute("class_attr", false, context);
    assertHasTypingAliasStub(false, classAttr);

    final PyTargetExpression instanceAttr = pyClass.findInstanceAttribute("inst_attr", false);
    assertHasTypingAliasStub(false, instanceAttr);
    assertNotParsed(file);
  }

  @TestFor(issues = "PY-87570")
  @Test
  public void testTypeAliasValueAfterTreeIsLoaded() {
    final PyFile file = getTestFile();
    ReadAction.runBlocking(() -> {
      final PyTargetExpression alias = file.findTopLevelAttribute("Alias");
      final PyExpression valueFromStub = PyTypingAliasStubType.getAssignedValueStubLike(alias);
      assertNotNull(valueFromStub);
      assertNotSame(file, valueFromStub.getContainingFile());
      assertNotParsed(file);

      ReadAction.runBlocking(() -> assertNotNull(file.getNode())); // Load the tree

      assertNull(alias.getStub());
      assertSame(alias.findAssignedValue(), PyTypingAliasStubType.getAssignedValueStubLike(alias));
    });
  }

  // PY-75291
  @Test
  public void testTypeAliasNameIndex() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    getTestFile();
    ReadAction.runBlocking(() -> {
      GlobalSearchScope scope = GlobalSearchScope.allScope(myFixture.getProject());
      assertEquals(1, PyTypeAliasNameIndex.find("PublicType", myFixture.getProject(), scope).size());
      assertEquals(0, PyTypeAliasNameIndex.find("_PrivateType", myFixture.getProject(), scope).size());
    });
  }

  // PY-18866
  @Test
  public void testUnresolvedTypingSymbol() {
    final PyFile file = getTestFile();
    final PyFunction func = ReadAction.computeBlocking(() -> file.findTopLevelFunction("func"));
    assertType("def func() -> Unknown", func, TypeEvalContext.codeInsightFallback(file.getProject()));
    assertNotParsed(file);
  }

  @Nullable
  private static PyTypingAliasStub getAliasStub(@NotNull PyTargetExpression targetExpression) {
    final PyTargetExpressionStub stub = targetExpression.getStub();
    return stub != null ? stub.getCustomStub(PyTypingAliasStub.class) : null;
  }

  private static void assertHasTypingAliasStub(boolean has, @NotNull PyTargetExpression expression) {
    final String message = "Target '" + expression.getName() + "' should " + (has ? "" : "not ") + "have typing alias stub";
    final PyTypingAliasStub stub = getAliasStub(expression);
    if (has) {
      assertNotNull(stub, message);
    }
    else {
      assertNull(stub, message);
    }
  }

  // PY-25655
  @Test
  public void testBaseClassText() {
    final PyFile file = getTestFile();
    final PyClass pyClass = ReadAction.computeBlocking(() -> file.findTopLevelClass("Class"));
    final PyClassStub stub = pyClass.getStub();
    assertNotNull(stub);
    final List<String> genericBases = stub.getSuperClassesText();
    assertThat(genericBases).containsSubsequence("Generic[T, V]", "BaseClass1", "SomeModule.SomeClass");
    assertNotParsed(file);
  }

  // PY-18816
  @Test
  public void testComplexGenericType() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(true), "");
    final PsiManager manager = PsiManager.getInstance(myFixture.getProject());
    final PyFile originFile = EdtTestUtil.runInEdtAndGet(() -> (PyFile)manager.findFile(myFixture.findFileInTempDir("a.py")));
    final PyFile libFile = EdtTestUtil.runInEdtAndGet(() -> (PyFile)manager.findFile(myFixture.findFileInTempDir("mod.py")));

    final PyTargetExpression instance = ReadAction.computeBlocking(() -> originFile.findTopLevelAttribute("expr"));
    assertType("tuple[int, None, str]", instance, TypeEvalContext.codeAnalysis(myFixture.getProject(), originFile));
    assertNotParsed(libFile);
  }

  // PY-24969
  @Test
  public void testFunctionStubDoesNotContainLocalVariableAnnotation() {
    final PyFile file = getTestFile();
    final PyFunction func = ReadAction.computeBlocking(() -> file.findTopLevelFunction("func"));
    final PyFunctionStub funcStub = func.getStub();
    assertNull(funcStub.findChildStubByElementType(PyElementTypes.ANNOTATION));
  }

  // PY-26163
  @Test
  public void testClassAttributeTypeDeclaration() {
    final PyFile file = getTestFile();
    ReadAction.runBlocking(() -> {
      final PyClass pyClass = file.findTopLevelClass("MyClass");
      final TypeEvalContext context = TypeEvalContext.codeAnalysis(file.getProject(), file);

      assertNotNull(pyClass.findClassAttribute("foo", false, context));
      assertNotParsed(file);

      //noinspection ResultOfMethodCallIgnored
      pyClass.getText();
      assertNotNull(pyClass.findClassAttribute("foo", false, context));
    });
  }

  // PY-27398
  @Test
  public void testDataclassField() {
    final PyFile file1 = getTestFile("dataclassField/a.py");
    final PyFile file3 = getTestFile("dataclassField/b.py");

    final DataclassFieldChecker checker = ReadAction.computeBlocking(() -> new DataclassFieldChecker(file1.findTopLevelClass("A")));
    checker.check("a", true, false, true);
    checker.check("b", false, true, true);
    checker.check("c", false, false, false);
    checker.check("d", false, false, true);
    checker.check("e", false, false, true); // fallback `init` value
    checker.check("f", false, false, true); // fallback `init` value
    checker.check("g", false, false, true); // fallback `init` value
    checker.check("h", false, false, true);
    checker.check("i", false, false, true);

    assertNotParsed(file1);
    assertNotParsed(file3);
  }

  // PY-26354
  @Test
  public void testAttrsField() {
    final PyFile file = getTestFile();
    ReadAction.runBlocking(() -> {
      DataclassFieldChecker checker = new DataclassFieldChecker(file.findTopLevelClass("A"));
      checker.check("a", true, false, true);
      checker.check("b", false, true, true);
      checker.check("c", false, false, true);
      checker.check("d", false, false, false);
      checker.check("e", false, false, false);
      checker.check("f", false, false, false);
      checker.check("g", false, false, true);
      checker.check("h", false, true, true);
      checker.check("i", false, false, true);

      checker = new DataclassFieldChecker(file.findTopLevelClass("B"));
      checker.check("a", true, false, true);
      checker.check("b", false, true, true);
      checker.check("c", false, false, true);
      checker.check("d", false, false, false);
      checker.check("e", false, false, false);
      checker.check("f", false, false, false);
      checker.check("g", false, false, true);
      checker.check("h", false, true, true);
      checker.check("i", false, false, true);

      assertNotParsed(file);
    });
  }

  // PY-34374
  @Test
  public void testAttrsKwOnlyOnClass() {
    final PyFile file = getTestFile();

    ReadAction.runBlocking(() -> assertTrue(file.findTopLevelClass("Foo1").getStub().getCustomStub(PyDataclassStub.class).kwOnly()));
    assertFalse(file.findTopLevelClass("Foo2").getStub().getCustomStub(PyDataclassStub.class).kwOnly());
    assertNull(file.findTopLevelClass("Foo3").getStub().getCustomStub(PyDataclassStub.class).kwOnly());

    assertNotParsed(file);
  }

  // PY-33189
  @Test
  public void testAttrsKwOnlyOnField() {
    final PyFile file = getTestFile();
    final PyClass cls = ReadAction.computeBlocking(() -> file.findTopLevelClass("Foo"));

    assertNull(cls.findClassAttribute("bar1", false, null).getStub().getCustomStub(PyDataclassFieldStub.class).kwOnly());
    assertTrue(cls.findClassAttribute("bar2", false, null).getStub().getCustomStub(PyDataclassFieldStub.class).kwOnly());
    assertFalse(cls.findClassAttribute("bar3", false, null).getStub().getCustomStub(PyDataclassFieldStub.class).kwOnly());

    assertNotParsed(file);
  }

  // PY-27398
  @Test
  public void testTypingNewType() {
    final PyFile file = getTestFile("typingNewType/new_type.py");
    ReadAction.runBlocking(() -> {
      final PyTargetExpression type = file.findTopLevelAttribute("UserId");
      final PyTypingNewTypeStub stub = type.getStub().getCustomStub(PyTypingNewTypeStub.class);

      assertNotNull(stub);
      assertEquals("UserId", stub.getName());
      assertEquals("int", stub.getClassType());

      final TypeEvalContext context = TypeEvalContext.codeInsightFallback(py.get().getFixture().getProject());
      final PyType typeDef = context.getType(type);

      assertInstanceOf(PyTypingNewTypeFactoryType.class, typeDef);
      assertNotParsed(file);
    });
  }

  // PY-28879
  @Test
  public void testVariableTypeCommentWithTupleType() {
    final PyFile file = getTestFile();
    ReadAction.runBlocking(() -> {
      final PyTargetExpression target = file.findTopLevelAttribute("var");
      final TypeEvalContext context = TypeEvalContext.codeInsightFallback(target.getProject());
      context.getType(target);
      assertNotParsed(file);
    });
  }

  // PY-35512
  @Test
  public void testPositionalOnlyParameters() {
    final PyFile file = getTestFile();

    final PyParameter[] parameters = ReadAction.computeBlocking(() -> file.findTopLevelFunction("f").getParameterList().getParameters());
    assertEquals(5, parameters.length);
    assertInstanceOf(PyNamedParameter.class, parameters[0]);
    assertInstanceOf(PySlashParameter.class, parameters[1]);
    assertInstanceOf(PyNamedParameter.class, parameters[2]);
    assertInstanceOf(PySingleStarParameter.class, parameters[3]);
    assertInstanceOf(PyNamedParameter.class, parameters[4]);

    assertNotParsed(file);
  }

  // PY-33886
  @Test
  public void testAssignmentExpressionInComprehension() {
    final PyFile file = getTestFile();
    ReadAction.runBlocking(() -> assertNotNull(file.findTopLevelAttribute("total")));
    assertNotParsed(file);
  }

  // PY-36008
  @Test
  public void testFullyQualifiedTypedDict() {
    doTestTypingTypedDict(
      QualifiedName.fromDottedString("typing.TypedDict")
    );
  }

  // PY-36008
  @Test
  public void testFullyQualifiedTypedDictWithAs() {
    doTestTypingTypedDict(
      QualifiedName.fromDottedString("T.TypedDict")
    );
  }

  // PY-36008
  @Test
  public void testImportedTypedDict() {
    doTestTypingTypedDict(
      QualifiedName.fromComponents("TypedDict")
    );
  }

  // PY-36008
  @Test
  public void testImportedTypedDictWithAs() {
    doTestTypingTypedDict(
      QualifiedName.fromComponents("TD")
    );
  }

  // PY-36008
  @Test
  public void testTypedDictNameReference() {
    doTestTypingTypedDictArguments();
  }

  // PY-41305
  @Test
  public void testDecoratorQualifiedNames() {
    final PyFile file = getTestFile();
    final PyFunction func = ReadAction.computeBlocking(() -> file.findTopLevelFunction("func"));
    assertNotNull(func);

    PyDecoratorList decorators = func.getDecoratorList();
    assertNotNull(decorators);
    List<@Nullable String> names = ContainerUtil.map(decorators.getDecorators(),
                                                     d -> ObjectUtils.doIfNotNull(d.getQualifiedName(), QualifiedName::toString));

    assertEquals(names, Arrays.asList(null, "foo", "foo", "foo.bar", "foo.bar", null, null, null));
    assertNotParsed(file);
  }

  // PY-49946
  @Test
  public void testDataclassKwOnlyOnClass() {
    final PyFile file = getTestFile();

    ReadAction.runBlocking(() -> assertTrue(file.findTopLevelClass("Foo1").getStub().getCustomStub(PyDataclassStub.class).kwOnly()));
    assertFalse(file.findTopLevelClass("Foo2").getStub().getCustomStub(PyDataclassStub.class).kwOnly());
    assertNull(file.findTopLevelClass("Foo3").getStub().getCustomStub(PyDataclassStub.class).kwOnly());

    assertNotParsed(file);
  }

  // PY-49946
  @Test
  public void testDataclassKwOnlyOnField() {
    final PyFile file = getTestFile();
    final PyClass cls = ReadAction.computeBlocking(() -> file.findTopLevelClass("Foo"));

    assertNull(cls.findClassAttribute("bar1", false, null).getStub().getCustomStub(PyDataclassFieldStub.class).kwOnly());
    assertTrue(cls.findClassAttribute("bar2", false, null).getStub().getCustomStub(PyDataclassFieldStub.class).kwOnly());
    assertFalse(cls.findClassAttribute("bar3", false, null).getStub().getCustomStub(PyDataclassFieldStub.class).kwOnly());

    assertNotParsed(file);
  }

  // PY-76811
  @Test
  public void testDataclassSlotsOnClass() {
    final PyFile file = getTestFile();

    ReadAction.runBlocking(() -> assertTrue(file.findTopLevelClass("Foo1").getStub().getCustomStub(PyDataclassStub.class).slotsValue()));
    assertFalse(file.findTopLevelClass("Foo2").getStub().getCustomStub(PyDataclassStub.class).slotsValue());
    assertNull(file.findTopLevelClass("Foo3").getStub().getCustomStub(PyDataclassStub.class).slotsValue());

    assertNotParsed(file);
  }

  @Test
  public void testDataclassStubKinds() {
    final PyFile file = getTestFile();

    final PyDataclassStub stdlib = ReadAction.computeBlocking(() -> file.findTopLevelClass("StdlibModel").getStub().getCustomStub(PyDataclassStub.class));
    assertNotNull(stdlib);
    assertEquals("STD", stdlib.getType());

    final PyDataclassStub attrs = file.findTopLevelClass("AttrsModel").getStub().getCustomStub(PyDataclassStub.class);
    assertNotNull(attrs);
    assertEquals("ATTRS", attrs.getType());

    final PyDataclassStub transform = file.findTopLevelClass("TransformModel").getStub().getCustomStub(PyDataclassStub.class);
    assertNotNull(transform);
    assertNotEquals("PYDANTIC", transform.getType());
    assertEquals("DATACLASS_TRANSFORM", transform.getType());

    assertNotParsed(file);
  }

  // PY-62608
  @Test
  public void testTypeParameterListInFunctionDeclaration() {
    PyFile file = getTestFile();
    PyFunction function = ReadAction.computeBlocking(() -> file.findTopLevelFunction("foo"));
    assertNotNull(function);
    doTestTypeParameterStub(function, file);
  }

  // PY-62608
  @Test
  public void testTypeParameterListInClassDeclaration() {
    PyFile file = getTestFile();
    PyClass cls = ReadAction.computeBlocking(() -> file.findTopLevelClass("Clazz"));
    assertNotNull(cls);
    doTestTypeParameterStub(cls, file);
  }

  // PY-61651 Deprecation highlighting with PEP 702 @deprecated decorator
  @Test
  public void testDeprecationMessageInClass() {
    PyFile file = getTestFile();
    PyClass cls = ReadAction.computeBlocking(() -> file.findTopLevelClass("Ham"));
    assertNotNull(cls);
    assertEquals("Use Spam instead", cls.getDeprecationMessage());
  }

  // PY-62608
  @Test
  public void testTypeAliasStatement() {
    PyFile file = getTestFile();
    PyTypeAliasStatement typeAliasStatement = ReadAction.computeBlocking(() -> file.findTypeAliasStatement("myType"));
    assertNotNull(typeAliasStatement);
    doTestTypeParameterStub(typeAliasStatement, file);
  }
  
  // PY-54560
  @Test
  public void testDataclassTransformDecoratorStub() {
    PyFile file = getTestFile();
    PyFunction decoratedFunction = ReadAction.computeBlocking(() -> file.findTopLevelFunction("func"));
    assertNotNull(decoratedFunction);
    PyDecorator decorator = assertThat(decoratedFunction.getDecoratorList().getDecorators()).singleElement().actual();
    PyDataclassTransformDecoratorStub customStub = decorator.getStub().getCustomStub(PyDataclassTransformDecoratorStub.class);
    assertNotNull(customStub);
    assertFalse(customStub.getEqDefault());
    assertTrue(customStub.getOrderDefault());
    assertFalse(customStub.getKwOnlyDefault());
    assertEquals(
      List.of(
        QualifiedName.fromDottedString("field1"),
        QualifiedName.fromDottedString("mod2.field2"),
        QualifiedName.fromDottedString("field3")
      ),
      customStub.getFieldSpecifiers());
    assertNotParsed(file);
  }

  // PY-54560
  @Test
  public void testDataclassFieldSpecifierStub() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PyFile file = getTestFile();
    @Nullable PyClass dataclass = ReadAction.computeBlocking(() -> file.findTopLevelClass("Customer"));
    assertNotNull(dataclass);
    @Nullable PyTargetExpression attribute = dataclass.findClassAttribute("attr", false, TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile()));
    assertNotNull(attribute);
    PyDataclassFieldStub dataclassFieldStub = attribute.getStub().getCustomStub(PyDataclassFieldStub.class);
    assertNotNull(dataclassFieldStub);
    assertFalse(dataclassFieldStub.hasDefault());
    assertTrue(dataclassFieldStub.hasDefaultFactory());
    assertFalse(dataclassFieldStub.initValue());
    assertFalse(dataclassFieldStub.kwOnly());
    assertEquals(dataclassFieldStub.getAlias(), "alias");
    assertNotParsed(file);
  }

  // PY-54560
  @Test
  public void testDataclassStubForClassDecoratedWithDataclassTransformFactoryFunction() {
    PyFile file = getTestFile();
    PyClass modelClass = ReadAction.computeBlocking(() -> file.findTopLevelClass("CustomerModel"));
    assertNotNull(modelClass);
    PyDataclassStub customStub = modelClass.getStub().getCustomStub(PyDataclassStub.class);
    assertNotNull(customStub);
    assertEquals("DATACLASS_TRANSFORM", customStub.getType());
    assertNull(customStub.initValue());
    assertNull(customStub.reprValue());
    assertNull(customStub.eqValue());
    assertNull(customStub.orderValue());
    assertNull(customStub.unsafeHashValue());
    assertTrue(customStub.frozenValue());
    assertFalse(customStub.kwOnly());
    assertNotParsed(file);
  }

  // PY-85421
  @Test
  public void testTypedDictExtraItemsAndClosed() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PyFile file = getTestFile();
    ReadAction.runBlocking(() -> {
      final PyTargetExpression attribute = file.findTopLevelAttribute("td");
      assertNotNull(attribute);

      final PyTypedDictStub stub = attribute.getStub().getCustomStub(PyTypedDictStub.class);
      assertNotNull(stub);
      assertTrue(stub.isClosed());
      assertEquals("bool", stub.getExtraItemsType());

      final TypeEvalContext stubContext = TypeEvalContext.codeInsightFallback(myFixture.getProject());
      final PyType typeFromStub = stubContext.getType(attribute);
      assertInstanceOf(PyTypedDictType.class, typeFromStub);
      final PyTypedDictType typedDictFromStub = (PyTypedDictType)typeFromStub;
      assertTrue(typedDictFromStub.isClosed());
      final PyType stubExtraItemsType = typedDictFromStub.extraItemsType(stubContext);
      assertNotNull(stubExtraItemsType);
      assertEquals("bool", stubExtraItemsType.getName());
      assertNotParsed(file);

      final FileASTNode astNode = file.getNode();
      assertNotNull(astNode);

      final TypeEvalContext astContext = TypeEvalContext.userInitiated(myFixture.getProject(), file);
      final PyType typeFromAst = astContext.getType(attribute);
      assertInstanceOf(PyTypedDictType.class, typeFromAst);
      final PyTypedDictType typedDictFromAst = (PyTypedDictType)typeFromAst;
      assertTrue(typedDictFromAst.isClosed());
      final PyType astExtraItemsType = typedDictFromAst.extraItemsType(astContext);
      assertNotNull(astExtraItemsType);
      assertEquals("bool", astExtraItemsType.getName());
    });
  }

  // PY-85421
  @Test
  public void testTypedDictClassFormExtraItemsAndClosed() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PyFile file = getTestFile();
    ReadAction.runBlocking(() -> {
      final PyClass cls = file.findTopLevelClass("ClosedDict");
      assertNotNull(cls);

      final TypeEvalContext stubContext = TypeEvalContext.codeInsightFallback(myFixture.getProject());
      final PyTypedDictType typeFromStub = PyTypedDictTypeProvider.Helper.INSTANCE.getTypedDictTypeForResolvedElement(cls, stubContext);
      assertInstanceOf(PyTypedDictType.class, typeFromStub);
      assertTrue(typeFromStub.isClosed());
      final PyType stubExtraItemsType = typeFromStub.extraItemsType(stubContext);
      assertNotNull(stubExtraItemsType);
      assertEquals("bool", stubExtraItemsType.getName());
      assertNotParsed(file);

      final FileASTNode astNode = file.getNode();
      assertNotNull(astNode);

      final TypeEvalContext astContext = TypeEvalContext.userInitiated(myFixture.getProject(), file);
      final PyTypedDictType typeFromAst = PyTypedDictTypeProvider.Helper.INSTANCE.getTypedDictTypeForResolvedElement(cls, astContext);
      assertInstanceOf(PyTypedDictType.class, typeFromAst);
      assertTrue(typeFromAst.isClosed());
      final PyType astExtraItemsType = typeFromAst.extraItemsType(astContext);
      assertNotNull(astExtraItemsType);
      assertEquals("bool", astExtraItemsType.getName());
    });
  }

  // PY-54560
  @Test
  public void testDataclassStubForClassExtendingDataclassTransformFactoryBase() {
    PyFile file = getTestFile();
    PyClass modelClass = ReadAction.computeBlocking(() -> file.findTopLevelClass("CustomerModel"));
    assertNotNull(modelClass);
    PyDataclassStub customStub = modelClass.getStub().getCustomStub(PyDataclassStub.class);
    assertNotNull(customStub);
    assertEquals("DATACLASS_TRANSFORM", customStub.getType());
    assertFalse(customStub.initValue());
    assertNull(customStub.reprValue());
    assertFalse(customStub.eqValue());
    assertFalse(customStub.orderValue());
    assertNull(customStub.unsafeHashValue());
    assertTrue(customStub.frozenValue());
    assertNull(customStub.kwOnly());
    assertNotParsed(file);
  }

  private void doTestTypingTypedDictArguments() {
    doTestTypedDict("name", Arrays.asList("x", "y"), Arrays.asList("str", "int"), QualifiedName.fromComponents("TypedDict"));
  }

  private void doTestTypingTypedDict(@NotNull QualifiedName expectedCalleeName) {
    doTestTypedDict("name", Collections.singletonList("field"), Collections.singletonList("str"), expectedCalleeName);
  }

  private void doTestTypedDict(@NotNull String expectedName,
                               @NotNull List<String> expectedFieldsNames,
                               @NotNull List<String> expectedFieldsTypes,
                               @NotNull QualifiedName expectedCalleeName) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PyFile file = getTestFile();

    ReadAction.runBlocking(() -> {
      final PyTargetExpression attribute = file.findTopLevelAttribute("td");
      assertNotNull(attribute);

      final PyTypedDictStub stub = attribute.getStub().getCustomStub(PyTypedDictStub.class);
      assertNotNull(stub);
      assertEquals(expectedCalleeName, stub.getCalleeName());

      final TypeEvalContext stubContext = TypeEvalContext.codeInsightFallback(myFixture.getProject());
      final PyType typeFromStub = stubContext.getType(attribute);
      doTestTypedDict(expectedName, expectedFieldsNames, expectedFieldsTypes, typeFromStub, stubContext);
      assertNotParsed(file);

      final FileASTNode astNode = file.getNode();
      assertNotNull(astNode);

      final TypeEvalContext astContext = TypeEvalContext.userInitiated(myFixture.getProject(), file);
      final PyType typeFromAst = astContext.getType(attribute);
      doTestTypedDict(expectedName, expectedFieldsNames, expectedFieldsTypes, typeFromAst, astContext);
    });
  }

  private static void doTestTypedDict(@NotNull String expectedName,
                                      @NotNull List<String> expectedFieldsNames,
                                      @NotNull List<String> expectedFieldsTypes,
                                      @Nullable PyType type,
                                      @NotNull TypeEvalContext context) {
    assertInstanceOf(PyTypedDictType.class, type);
    final PyTypedDictType typedDictType = (PyTypedDictType)type;

    assertEquals(expectedName, typedDictType.getName());

    final Iterator<String> fieldsNamesIterator = expectedFieldsNames.iterator();
    final Iterator<String> fieldsTypesIterator = expectedFieldsTypes.iterator();

    for (Map.Entry<String, PyTypedDictType.FieldTypeAndTotality> entry : typedDictType.fields(context).entrySet()) {
      assertTrue(fieldsNamesIterator.hasNext());
      assertTrue(fieldsTypesIterator.hasNext());

      final String fieldName = entry.getKey();
      final PyTypedDictType.FieldTypeAndTotality fieldTypeAndTotality = entry.getValue();

      assertEquals(fieldsNamesIterator.next(), fieldName);

      final PyType fieldType = fieldTypeAndTotality.getType();
      assertEquals(fieldsTypesIterator.next(), fieldType == null ? null : fieldType.getName());
      assertFalse(fieldTypeAndTotality.getQualifiers().isRequired());
      assertFalse(fieldTypeAndTotality.getQualifiers().isReadOnly());
    }

    assertFalse(fieldsNamesIterator.hasNext());
    assertFalse(fieldsTypesIterator.hasNext());
  }

  private static void doTestTypeParameterStub(@NotNull PyTypeParameterListOwner parameterListOwner, @NotNull PyFile file) {
    PyTypeParameter firstTypeParameter = parameterListOwner.getTypeParameterList().getTypeParameters().get(0);
    PyTypeParameter secondTypeParameter = parameterListOwner.getTypeParameterList().getTypeParameters().get(1);
    PyTypeParameter thirdTypeParameter = parameterListOwner.getTypeParameterList().getTypeParameters().get(2);
    PyTypeParameter fourthTypeParameter = parameterListOwner.getTypeParameterList().getTypeParameters().get(3);
    PyTypeParameter typeVarTupleTypeParameter = parameterListOwner.getTypeParameterList().getTypeParameters().get(4);
    PyTypeParameter paramSpecTypeParameter = parameterListOwner.getTypeParameterList().getTypeParameters().get(5);

    assertNotNull(firstTypeParameter);
    assertNotNull(secondTypeParameter);
    assertNotNull(thirdTypeParameter);
    assertNotNull(fourthTypeParameter);
    assertNotNull(typeVarTupleTypeParameter);
    assertNotNull(paramSpecTypeParameter);

    assertEquals("T", firstTypeParameter.getName());
    assertEquals(PyTypeParameter.Kind.TypeVar, firstTypeParameter.getKind());
    assertEquals("U", secondTypeParameter.getName());
    assertEquals(PyTypeParameter.Kind.TypeVar, secondTypeParameter.getKind());
    assertEquals("M", thirdTypeParameter.getName());
    assertEquals(PyTypeParameter.Kind.TypeVar, thirdTypeParameter.getKind());
    assertEquals("N", fourthTypeParameter.getName());
    assertEquals(PyTypeParameter.Kind.TypeVar, fourthTypeParameter.getKind());
    assertEquals("Ts", typeVarTupleTypeParameter.getName());
    assertEquals(PyTypeParameter.Kind.TypeVarTuple, typeVarTupleTypeParameter.getKind());
    assertEquals("P", paramSpecTypeParameter.getName());
    assertEquals(PyTypeParameter.Kind.ParamSpec, paramSpecTypeParameter.getKind());

    assertNull(firstTypeParameter.getBoundExpressionText());
    assertEquals("str", secondTypeParameter.getBoundExpressionText());
    assertEquals("int", thirdTypeParameter.getDefaultExpressionText());
    assertEquals("list", fourthTypeParameter.getDefaultExpressionText());
    assertEquals("float", fourthTypeParameter.getBoundExpressionText());

    assertNotParsed(file);
  }

  private static final class DataclassFieldChecker {

    @NotNull
    private final PyClass myClass;

    private DataclassFieldChecker(@NotNull PyClass cls) {
      myClass = cls;
    }

    private void check(@NotNull String name, boolean hasDefault, boolean hasDefaultFactory, boolean initValue) {
      final TypeEvalContext context = TypeEvalContext.codeInsightFallback(myClass.getProject());
      final PyTargetExpression field = myClass.findClassAttribute(name, false, context);

      final PyDataclassFieldStub fieldStub = field.getStub().getCustomStub(PyDataclassFieldStub.class);
      assertNotNull(fieldStub);

      assertEquals(hasDefault, fieldStub.hasDefault());
      assertEquals(hasDefaultFactory, fieldStub.hasDefaultFactory());
      assertEquals(initValue, fieldStub.initValue());
    }
  }

  private static <T extends StubElement<?>> @NotNull StubElementValidator element(@NotNull Class<T> clazz) {
    return stub -> assertInstanceOf(clazz, stub);
  }

  private static <T extends PyVersionSpecificStub> @NotNull StubElementValidator element(@NotNull Class<T> clazz,
                                                                                         @NotNull RangeSet<Version> versions) {
    return stub -> {
      assertInstanceOf(clazz, stub);
      assertEquals(versions, clazz.cast(stub).getVersions());
    };
  }

  private static @NotNull RangeSet<Version> versionLessThan(@NotNull String version) {
    return ImmutableRangeSet.of(Range.lessThan(Version.parseVersion(version)));
  }

  private static @NotNull RangeSet<Version> versionAtMost(@NotNull String version) {
    return ImmutableRangeSet.of(Range.atMost(Version.parseVersion(version)));
  }

  private static @NotNull RangeSet<Version> versionRange(@NotNull String lowInclusive, @NotNull String highExclusive) {
    return ImmutableRangeSet.of(Range.closedOpen(Version.parseVersion(lowInclusive), Version.parseVersion(highExclusive)));
  }

  private interface StubElementValidator {
    void test(@NotNull StubElement<?> stub);

    default @NotNull StubElementValidator withChildren(StubElementValidator @NotNull ... children) {
      return stub -> {
        test(stub);
        List<StubElement<?>> childrenStubs = stub.getChildrenStubs();
        assertEquals(children.length, childrenStubs.size());
        for (int i = 0; i != children.length; i++) {
          children[i].test(childrenStubs.get(i));
        }
      };
    }
  }
}
