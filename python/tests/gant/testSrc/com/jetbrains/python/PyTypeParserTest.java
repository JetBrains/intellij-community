// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.documentation.PythonDocumentationProvider;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.types.PyAnyType;
import com.jetbrains.python.psi.types.PyCallableParameter;
import com.jetbrains.python.psi.types.PyCallableType;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyLegacyDocstringTypeParser;
import com.jetbrains.python.psi.types.PyTupleType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.PyTypeParser;
import com.jetbrains.python.psi.types.PyTypeVarType;
import com.jetbrains.python.psi.types.PyUnionType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static com.jetbrains.python.psi.types.PyNoneTypeKt.isNoneType;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public class PyTypeParserTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testClassType() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final PyType type = ReadAction.computeBlocking(() -> PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "MyObject"));
    assertClassType(type, "MyObject");
  }

  private static void assertClassType(PyType type, final String name) {
    assertNotNull(type);
    ReadAction.runBlocking(() -> assertEquals(name, ((PyClassType)type).getPyClass().getName()));
  }

  @Test
  public void testTupleType() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final PyTupleType type = ReadAction.computeBlocking(() -> (PyTupleType)PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "(str, MyObject)"));
    assertEquals(2, type.getElementCount());
    assertClassType(type.getElementType(0), "str");
    assertClassType(type.getElementType(1), "MyObject");
  }

  @Test
  public void testListType() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    ReadAction.runBlocking(() -> {
      final PyClassType type = (PyClassType) PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "list of MyObject");
      assertNotNull(type);
      assertClassType(type, "list");
      assertClassType(type.getIteratedItemType(), "MyObject");
    });
  }

  @Test
  public void testDictType() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final PyClassType type = ReadAction.computeBlocking(() -> (PyClassType) PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "dict from str to MyObject"));
    assertNotNull(type);
    assertClassType(type, "dict");
    final List<PyType> elementTypes = type.getTypeArguments();
    assertClassType(elementTypes.get(0), "str");
    assertClassType(elementTypes.get(1), "MyObject");
  }

  private TypeEvalContext getTypeEvalContext() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    return TypeEvalContext.userInitiated(myFixture.getProject(), myFixture.getFile());
  }

  @Test
  public void testUnionType() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final PyUnionType type = ReadAction.computeBlocking(() -> (PyUnionType)PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "MyObject or str"));
    assertNotNull(type);
    final Collection<PyType> members = type.getMembers();
    assertEquals(2, members.size());
    final List<PyType> list = new ArrayList<>(members);
    assertClassType(list.get(0), "MyObject");
    assertClassType(list.get(1), "str");
  }

  @Test
  public void testNoneType() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final PyType type = ReadAction.computeBlocking(() -> PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "None"));
    assertNotNull(type);
    ReadAction.runBlocking(() -> assertTrue(isNoneType(type)));
  }

  @Test
  public void testIntegerType() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final PyType type = ReadAction.computeBlocking(() -> PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "integer"));
    assertClassType(type, "int");
  }

  @Test
  public void testStringType() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final PyType type = ReadAction.computeBlocking(() -> PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "string"));
    assertClassType(type, "str");
  }

  @Test
  public void testBooleanType() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final PyType type = ReadAction.computeBlocking(() -> PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "boolean"));
    assertClassType(type, "bool");
  }

  @Test
  public void testDictionaryType() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final PyType type = ReadAction.computeBlocking(() -> PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "dictionary"));
    assertClassType(type, "dict");
  }

  @Test
  public void testQualifiedNotImportedType() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final PyTypeParser.ParseResult result = ReadAction.computeBlocking(() -> PyLegacyDocstringTypeParser.parse(myFixture.getFile(), "collections.abc.Iterable"));
    final PyType type = result.getType();
    assertClassType(type, "Iterable");
    assertEquals(3, result.getTypes().size());
  }

  @Test
  public void testTypeSubparts() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final String s = "list of (MyObject, collections.abc.Iterable of MyObject, int) or None";
    PyTypeParser.ParseResult result = ReadAction.computeBlocking(() -> PyLegacyDocstringTypeParser.parse(myFixture.getFile(), s));
    assertEquals(8, result.getTypes().size());
  }

  @Test
  public void testGenericType() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final PyType type = PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "T");
    assertNotNull(type);
    assertInstanceOf(PyTypeVarType.class, type);
    assertEquals("T", type.getName());
  }

  // PY-4223
  @Test
  public void testSphinxFormattedType() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final String s = "(MyObject, :class:`MyObject`, :py:class:`MyObject`, :class:`!MyObject`, :py:class:`~MyObject`)";
    final PyTupleType type = ReadAction.computeBlocking(() -> (PyTupleType)PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), s));
    assertNotNull(type);
    final int n = type.getElementCount();
    assertEquals(5, n);
    for (int i = 0; i < n; i++) {
      assertClassType(type.getElementType(i), "MyObject");
    }
  }

  // PY-7950
  @Test
  public void testUnionWithUnresolved() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final PyType type = ReadAction.computeBlocking(() -> PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "Unresolved or int"));
    assertNotNull(type);
    assertInstanceOf(PyUnionType.class, type);
    final List<PyType> members = new ArrayList<>(((PyUnionType)type).getMembers());
    assertEquals(2, members.size());
    assertEquals(PyAnyType.getUnknown(), members.get(0));
    assertClassType(members.get(1), "int");
  }

  @Test
  public void testUnionParamPriority() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final PyType t1 = ReadAction.computeBlocking(() -> PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "list of int or list of str"));
    assertInstanceOf(PyUnionType.class, t1);
    final PyType t2 = PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "list of str or int");
    assertInstanceOf(PyUnionType.class, t2);
  }

  @Test
  public void testParenthesesPriority() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    ReadAction.runBlocking(() -> {
      final PyType type = PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "list of (str or int)");
      assertInstanceOf(PyClassType.class, type);
      final PyClassType pyClassType = (PyClassType)type;
      assertNotNull(pyClassType);
      assertEquals("list", pyClassType.getName());
      assertInstanceOf(PyUnionType.class, pyClassType.getIteratedItemType());
    });
  }

  @Test
  public void testBoundedGeneric() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> {
      myFixture.configureByFile("typeParser/typeParser.py");
      final PyType type = ReadAction.computeBlocking(() -> PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "T <= str or unicode"));
      assertNotNull(type);
      assertInstanceOf(PyTypeVarType.class, type);
      final PyTypeVarType genericType = (PyTypeVarType)type;
      final PyType bound = genericType.getBound();
      assertInstanceOf(PyUnionType.class, bound);
    });
  }

  @Test
  public void testBracketSingleParam() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    ReadAction.runBlocking(() -> {
      final PyType type = PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "list[int]");
      assertInstanceOf(PyClassType.class, type);
      final PyClassType pyClassType = (PyClassType)type;
      assertNotNull(pyClassType);
      assertEquals("list", pyClassType.getName());
      assertEquals("int", pyClassType.getIteratedItemType().getName());
    });
  }

  @Test
  public void testBracketMultipleParams() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final PyType type = ReadAction.computeBlocking(() -> PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "dict[str, int]"));
    assertInstanceOf(PyClassType.class, type);
    final PyClassType pyClassType = (PyClassType)type;
    assertNotNull(pyClassType);
    assertEquals("dict", pyClassType.getName());
    final List<PyType> elementTypes = pyClassType.getTypeArguments();
    assertEquals(2, elementTypes.size());
    final PyType first = elementTypes.get(0);
    assertNotNull(first);
    assertEquals("str", first.getName());
    final PyType second = elementTypes.get(1);
    assertNotNull(second);
    assertEquals("int", second.getName());
  }

  @Test
  public void testUnionOrOperator() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final PyUnionType type = ReadAction.computeBlocking(() -> (PyUnionType)PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "MyObject | str | bytes"));
    assertNotNull(type);
    final Collection<PyType> members = type.getMembers();
    assertEquals(3, members.size());
    final List<PyType> list = new ArrayList<>(members);
    assertClassType(list.get(0), "MyObject");
    assertClassType(list.get(1), "str");
    assertClassType(list.get(2), "bytes");
  }

  @Test
  public void testUnionOfUnion() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final PyUnionType type = ReadAction.computeBlocking(() -> (PyUnionType)PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "(int or bytes) or (str or bytes)"));
    assertNotNull(type);
    final Collection<PyType> members = type.getMembers();
    assertEquals(3, members.size());
    final List<PyType> list = new ArrayList<>(members);
    assertClassType(list.get(0), "int");
    assertClassType(list.get(1), "bytes");
    assertClassType(list.get(2), "str");
  }

  @Test
  public void testCallableType() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final PyType type = ReadAction.computeBlocking(() -> PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "(int, T) -> T"));
    assertInstanceOf(PyCallableType.class, type);
    final PyCallableType callableType = (PyCallableType)type;
    assertNotNull(callableType);
    final TypeEvalContext context = getTypeEvalContext();
    final PyType returnType = callableType.getReturnType(context);
    assertInstanceOf(PyTypeVarType.class, returnType);
    final List<PyCallableParameter> parameterTypes = callableType.getParameters(context);
    assertNotNull(parameterTypes);
    assertEquals(2, parameterTypes.size());
    final PyType type0 = parameterTypes.get(0).getType(context);
    assertNotNull(type0);
    assertEquals("int", type0.getName());
    final PyType type1 = parameterTypes.get(1).getType(context);
    assertNotNull(type1);
    assertEquals("T", type1.getName());
  }

  @Test
  public void testCallableWithoutArgs() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final PyType type = ReadAction.computeBlocking(() -> PyLegacyDocstringTypeParser.getTypeByName(myFixture.getFile(), "() -> int"));
    assertInstanceOf(PyCallableType.class, type);
    final PyCallableType callableType = (PyCallableType)type;
    assertNotNull(callableType);
    final PyType returnType = callableType.getReturnType(getTypeEvalContext());
    assertNotNull(returnType);
    assertEquals("int", returnType.getName());
    final List<PyCallableParameter> parameterTypes = callableType.getParameters(getTypeEvalContext());
    assertNotNull(parameterTypes);
    assertEquals(0, parameterTypes.size());
  }

  @Test
  public void testQualifiedUserSkeletonsClass() {
    doTest("Iterator[int]", "collections.abc.Iterator[int]");
  }

  private void doTest(final String expectedType, final String text) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("typeParser/typeParser.py");
    final PsiFile file = myFixture.getFile();
    final PyType type = ReadAction.computeBlocking(() -> PyLegacyDocstringTypeParser.getTypeByName(file, text));
    TypeEvalContext context = TypeEvalContext.userInitiated(file.getProject(), file).withTracing();
    final String actualType = PythonDocumentationProvider.getTypeName(type, context);
    assertEquals(expectedType, actualType);
  }
}
