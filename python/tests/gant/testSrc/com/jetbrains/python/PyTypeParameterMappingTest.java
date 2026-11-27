// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Couple;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider;
import com.jetbrains.python.documentation.PythonDocumentationProvider;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.types.PyCallableParameter;
import com.jetbrains.python.psi.types.PyCallableParameterImpl;
import com.jetbrains.python.psi.types.PyCallableParameterMapping;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyFunctionType;
import com.jetbrains.python.psi.types.PyTupleType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.PyTypeParameterMapping;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static com.jetbrains.python.psi.types.PyTypeParameterMapping.Option.MAP_UNMATCHED_EXPECTED_TYPES_TO_ANY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public final class PyTypeParameterMappingTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  private static final Pattern TYPE_VAR_NAME = Pattern.compile("(?<!\\*)[A-Z_][A-Z0-9_]*\\b");
  private static final Pattern TYPE_VAR_TUPLE_NAME = Pattern.compile("(?<!\\*)\\*[A-Z_][A-Z0-9_]*s\\b");
  private static final Pattern PARAM_SPEC_NAME = Pattern.compile("\\*\\*[A-Z_][A-Z0-9_]*\\b");

  @Test
  public void testCompleteMatchOfNonVariadicTypes() {
    doTestShapeMapping("int, T", "T2, str",
                       """
                         int -> T2
                         T -> str
                         """);
  }

  @Test
  public void testMatchingNoTypesToSomeTypes() {
    doNegativeShapeMappingTest("", "int");
  }

  @Test
  public void testMatchingSomeTypesToNoTypes() {
    doNegativeShapeMappingTest("int", "");
  }

  @Test
  public void testMatchingTypeVarTupleAtTheBeginning() {
    doTestShapeMapping("*Ts, T", "int, T2, str", """
      *Ts -> *tuple[int, T2]
      T -> str
      """);
  }

  @Test
  public void testMatchingTypeVarTupleAtTheEnd() {
    doTestShapeMapping("T, *Ts", "int, T2, str", """
      T -> int
      *Ts -> *tuple[T2, str]
      """);
  }

  @Test
  public void testMatchingTypeVarTupleInTheMiddle() {
    doTestShapeMapping("T, *Ts, int", "int, T2, str, int", """
      T -> int
      *Ts -> *tuple[T2, str]
      int -> int
      """);
  }

  @Test
  public void testExtractingElementsFromUnboundTupleType() {
    doTestShapeMapping("T1, T2, str", "*tuple[int, ...], str", """
      T1 -> int
      T2 -> int
      str -> str
      """);
  }

  @Test
  public void testFlatteningActualTypes() {
    doTestShapeMapping("T1, T2, T3", "*tuple[int, *tuple[str, *tuple[bool]]]", """
      T1 -> int
      T2 -> str
      T3 -> bool
      """);
  }

  @Test
  public void testFlatteningExpectedTypes() {
    doTestShapeMapping("T1, T2, T3", "*tuple[int, *tuple[str, *tuple[bool]]]", """
      T1 -> int
      T2 -> str
      T3 -> bool
      """);
  }

  @Test
  public void testSplittingTypeVarTupleIntoNonVariadicTypes() {
    doNegativeShapeMappingTest("T1, T2", "*Ts", MAP_UNMATCHED_EXPECTED_TYPES_TO_ANY);
  }

  @Test
  public void testSplittingTypeVarTupleIntoNonVariadicAndVariadicTypes() {
    doNegativeShapeMappingTest("T1, *Es", "*Ts", MAP_UNMATCHED_EXPECTED_TYPES_TO_ANY);
  }

  @Test
  public void testActualTypeVarTupleMatchedToNothing() {
    doTestShapeMapping("T1, T2", "int, *Ts, str", """
      T1 -> int
      T2 -> str
      """);
  }

  @Test
  public void testActualUnboundUnpackedTupleMatchedToNothing() {
    doTestShapeMapping("T1, T2", "int, *tuple[int, ...], str", """
      T1 -> int
      T2 -> str
      """);
  }

  @Test
  public void testMultipleExpectedTypeVarTuples() {
    doNegativeShapeMappingTest("int, *T1s, *T2s", "int, str, str");
  }

  @Test
  public void testMultipleExpectedUnboundUnpackedTuples() {
    doNegativeShapeMappingTest("*tuple[int, ...], *tuple[str, ...]", "int, str");
  }

  @Test
  public void testBothTypeVarTupleAndUnboundUnpackedTupleExpected() {
    doNegativeShapeMappingTest("*T1s, *tuple[int, ...]", "str, int");
  }

  @Test
  public void testExpectedTypeVarTupleMappedToAnotherTypeVarTuple() {
    doTestShapeMapping("T1, *Ts, T2", "int, *Vs, str", """
      T1 -> int
      *Ts -> *Vs
      T2 -> str
      """);
  }

  @Test
  public void testExpectedTypeVarTupleMappedToUnpackedTuple() {
    doTestShapeMapping("T1, *Ts, T2", "int, *tuple[bool, ...], str", """
      T1 -> int
      *Ts -> *tuple[bool, ...]
      T2 -> str
      """);
  }

  @Test
  public void testExpectedTypeVarTupleMappedToSingleRemainingType() {
    doTestShapeMapping("T1, *Ts, T2", "int, bool, str", """
      T1 -> int
      *Ts -> *tuple[bool]
      T2 -> str
      """);
  }

  @Test
  public void testExpectedTypeVarTupleMappedToEmptyUnpackedTuple() {
    doTestShapeMapping("T1, *Ts, T2", "int, str", """
      T1 -> int
      *Ts -> *tuple[]
      T2 -> str
      """);
  }

  @Test
  public void testExpectedUnboundUnpackedTupleMappedToEmptyUnpackedTuple() {
    doTestShapeMapping("T1, *tuple[bool, ...], T2", "int, str", """
      T1 -> int
      *tuple[bool, ...] -> *tuple[]
      T2 -> str
      """);
  }

  @Test
  public void testSingleUnmatchedExpectedTypeIsMappedToAny() {
    doTestShapeMapping("int, T", "int", """
      int -> int
      T -> Unknown
      """, MAP_UNMATCHED_EXPECTED_TYPES_TO_ANY);
  }

  @Test
  public void testTwoUnmatchedExpectedTypeAreMappedToAny() {
    doTestShapeMapping("int, T1, T2", "int", """
      int -> int
      T1 -> Unknown
      T2 -> Unknown
      """, MAP_UNMATCHED_EXPECTED_TYPES_TO_ANY);
  }

  @Test
  public void testExtractingElementsFromUnboundTupleTypeFollowedByExpectedVariadic() {
    doTestShapeMapping("T, *Ts", "*tuple[float, ...]", """
      T -> float | int
      *Ts -> *tuple[float | int, ...]
      """);
  }

  @Test
  public void testNonTrivialVariadicMatch() {
    doTestShapeMapping("int, T, *Ts, T1", "int, *tuple[float, ...], int, str", """
      int -> int
      T -> float | int
      *Ts -> *tuple[*tuple[float | int, ...], int]
      T1 -> str
      """);
  }

  @Test
  public void testMappingNonVariadicTypesToSameNumberOfPositionalParameters() {
    doTestParameterListMapping("int, T", "x: int, y: str", """
      int -> int
      T -> str
      """);
  }

  @Test
  public void testMappingNonVariadicTypesToMoreRequiredPositionalParameters() {
    doNegativeParameterListMappingTest("int, T", "x: int, y: str, z: bool");
  }

  @Test
  public void testMappingNonVariadicTypesToFewerPossiblePositionalParameters() {
    doNegativeParameterListMappingTest("int, T", "x: int");
  }

  @Test
  public void testMappingNonVariadicTypesToNoPositionalParameters() {
    doNegativeParameterListMappingTest("int, T", "");
  }

  @Test
  public void testMappingNoTypesToSomeRequiredPositionalParameters() {
    doNegativeParameterListMappingTest("", "x: int, y: str");
  }

  @Test
  public void testMappingNonVariadicTypesIgnoringExtraDefaultParameter() {
    doTestParameterListMapping("int, T", "x: int, y: str, z: bool = True", """
      int -> int
      T -> str
      """);
  }

  @Test
  public void testMappingNonVariadicTypesIgnoringPositionalVarargParameter() {
    doTestParameterListMapping("int, T", "x: int, y: str, *args: str", """
      int -> int
      T -> str
      """);
  }

  @Test
  public void testMappingNonVariadicTypesIgnoringExtraKeywordOnlyParameters() {
    doTestParameterListMapping("int, T", "x: int, y: str, *, z: bool = True", """
      int -> int
      T -> str
      """);
  }

  @Test
  public void testMappingNonVariadicTypesIgnoringKeywordVarargsParameter() {
    doTestParameterListMapping("int, T", "x: int, y: str, **kwargs: str", """
      int -> int
      T -> str
      """);
  }

  @Test
  public void testMappingNonVariadicTypesWithPaddingFromPositionalVarargsParameter() {
    doTestParameterListMapping("int, T, str", "x: int, *args: str", """
      int -> int
      T -> str
      str -> str
      """);
  }

  @Test
  public void testMappingVariadicTypeToOnePositionalParameter() {
    doTestParameterListMapping("int, *Ts, str", "x: int, y: str, z: bool", """
      int -> int
      *Ts -> *tuple[str]
      str -> bool
      """);
  }

  @Test
  public void testMappingVariadicTypeToNoPositionalParameters() {
    doTestParameterListMapping("int, *Ts, str", "x: int, z: bool", """
      int -> int
      *Ts -> *tuple[]
      str -> bool
      """);
  }

  @Test
  public void testMappingVariadicTypeToEmptyParameters() {
    doTestParameterListMapping("*Ts", "", """
      *Ts -> *tuple[]
      """);
  }

  @Test
  public void testMappingVariadicTypeToFewPositionalParameters() {
    doTestParameterListMapping("int, *Ts", "x: int, y: str, z: bool", """
      int -> int
      *Ts -> *tuple[str, bool]
      """);
  }

  @Test
  public void testMappingTypeListToRequiredKeywordParameter() {
    doNegativeParameterListMappingTest("int, *Ts", "x: int, *, y: str");
  }

  @Test
  public void testMappingVariadicTypeToPositionalVarargParameter() {
    doTestParameterListMapping("int, *Ts", "x: int, y: str = 'a', *args: bool, z: int = 42", """
      int -> int
      *Ts -> *tuple[str, *tuple[bool, ...]]
      """);
  }

  @Test
  public void testNonVariadicTypesToFixedSizePositionalVararg() {
    doTestParameterListMapping("int, str, bool", "x: int, *args: *tuple[str, bool]", """
      int -> int
      str -> str
      bool -> bool
      """);
  }

  @Test
  public void testVariadicTypesToFixedSizePositionalVarargPrecededWithDefaults() {
    doTestParameterListMapping("int, *Ts, bool", "x: int, y: str = 'a', *args: *tuple[str, bool]", """
      int -> int
      *Ts -> *tuple[str, str]
      bool -> bool
      """);
  }

  @Test
  public void testTypeVarDefault() {
    doTestShapeMappingWithDefaults("T1, T2=str", "int", """
      T1 -> int
      T2 -> str
      """);
  }

  @Test
  public void testTypeVarTupleDefault() {
    doTestShapeMappingWithDefaults("T1, *Ts=Unpack[tuple[int, str]]", "int", """
      T1 -> int
      *Ts -> *tuple[int, str]
      """);
  }

  @Test
  public void testParamSpecDefault() {
    doTestShapeMappingWithDefaults("T1, **P=[int, str]", "int", """
      T1 -> int
      **P -> [int, str]
      """);
  }

  @Test
  public void testMappingParamSpecWithIncompatibleTypes() {
    doNegativeShapeMappingTest("int", "**P");

    doNegativeShapeMappingTest("**P", "*Ts");
    doNegativeShapeMappingTest("*Ts", "**P");

    doNegativeShapeMappingTest("**P", "*tuple[int, ...]");
    doNegativeShapeMappingTest("*tuple[int, ...]", "**P");
  }

  @Test
  public void testCallableParameterListWithIncompatibleTypes() {
    doNegativeShapeMappingTest("[int, str]", "int");
    doNegativeShapeMappingTest("int", "[int, str]");

    doNegativeShapeMappingTest("[int, str]", "*Ts");
    doNegativeShapeMappingTest("*Ts", "[int, str]");

    doNegativeShapeMappingTest("[int, str]", "*tuple[int, ...]");
    doNegativeShapeMappingTest("*tuple[int, ...]", "[int, str]");
  }

  @Test
  public void testParamSpecAfterTypeVarTuple() {
    doTestShapeMappingWithDefaults("*Ts, **P", "int, str, [bool]", """
      *Ts -> *tuple[int, str]
      **P -> [bool]
      """);
  }

  @Test
  public void testSingleParamSpec() {
    doTestShapeMappingWithDefaults("**P", "int", """
      **P -> [int]
      """);
    doTestShapeMappingWithDefaults("**P", "[int]", """
      **P -> [int]
      """);
  }

  @Test
  public void testParamSpecFollowingTypeVar() {
    doNegativeShapeMappingTest("T, T1, **P", "int, str, bool");

    doTestShapeMappingWithDefaults("T, T1, **P", "int, str, [bool]", """
      T -> int
      T1 -> str
      **P -> [bool]
      """);
  }

  @Test
  public void testParamSpecWithDefaultAfterTypeVarTupleWithoutDefault() {
    doTestShapeMappingWithDefaults("*Ts, **P=[float, bool]", "int, str", """
      *Ts -> *tuple[int, str]
      **P -> [float | int, bool]
      """);

    doTestShapeMappingWithDefaults("*Ts, **P=[float, bool]", "int, str, [bytes]", """
      *Ts -> *tuple[int, str]
      **P -> [bytes]
      """);
  }

  @Test
  public void testAllTypeParameterDefaults() {
    doTestShapeMappingWithDefaults("T=int, *Ts=Unpack[tuple[str, ...]], **P=[bool]", "", """
      T -> int
      *Ts -> *tuple[str, ...]
      **P -> [bool]
      """);
  }

  private void doTestShapeMappingWithDefaults(@NotNull String genericTypeParameters,
                                              @NotNull String actualTypeArguments,
                                              @NotNull String expectedMapping) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    String testData = "from typing import Unpack\n" +
                      "class Expected[" + genericTypeParameters + "]: ...\n" +
                      "actual: tuple[Sentinel, " + actualTypeArguments.replace("**", "") + "] = ...";

    TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
    myFixture.configureByText("a.py", testData);
    ReadAction.runBlocking(() -> {
      PyClass pyClass = myFixture.findElementByText("Expected", PyClass.class);
      PyClassType expectedGenericClassType =
        assertInstanceOf(PyClassType.class, new PyTypingTypeProvider().getGenericType(pyClass, context));

      PyTargetExpression actualTuple = myFixture.findElementByText("actual", PyTargetExpression.class);
      PyTupleType actualTupleType = assertInstanceOf(PyTupleType.class, context.getType(actualTuple));

      PyTypeParameterMapping mapping = PyTypeParameterMapping.mapByShape(
        expectedGenericClassType.getTypeArguments(),
        ContainerUtil.subList(actualTupleType.getElementTypes(), 1),
        PyTypeParameterMapping.Option.USE_DEFAULTS
      );

      assertTypeMapping(expectedMapping, mapping, context);
    });
  }

  private void doTestParameterListMapping(@NotNull String expectedTypeList,
                                          @NotNull String functionParameterList,
                                          @NotNull String expectedMapping) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    String testData = "def f[" + extractTypeParamList(expectedTypeList, functionParameterList) + "]():\n" +
                      "    expected: tuple[Sentinel, " + expectedTypeList.replace("**", "") + "] = ...\n" +
                      "    def actual(" + functionParameterList + "): ...\n";

    TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
    myFixture.configureByText("a.py", testData);
    ReadAction.runBlocking(() -> {
      PyTargetExpression expectedTuple = myFixture.findElementByText("expected", PyTargetExpression.class);
      PyTupleType expectedTupleType = assertInstanceOf(PyTupleType.class, context.getType(expectedTuple));

      PyFunction actualFunction = myFixture.findElementByText("actual", PyFunction.class);
      PyFunctionType actualFunctionType = assertInstanceOf(PyFunctionType.class, context.getType(actualFunction));

      List<PyCallableParameter> expectedParameters = ContainerUtil.map(ContainerUtil.subList(expectedTupleType.getElementTypes(), 1),
                                                                       type -> PyCallableParameterImpl.nonPsi(type));

      PyTypeParameterMapping mapping =
        PyCallableParameterMapping.mapCallableParameters(expectedParameters, actualFunctionType.getParameters(context), context);

      assertTypeMapping(expectedMapping, mapping, context);
    });
  }

  private void doNegativeParameterListMappingTest(@NotNull String expectedTypeList,
                                                  @NotNull String functionParameterList) {
    doTestParameterListMapping(expectedTypeList, functionParameterList, "");
  }

  private void doTestShapeMapping(@NotNull String expectedTypeList,
                                  @NotNull String actualTypeList,
                                  @NotNull String expectedMapping,
                                  PyTypeParameterMapping.Option @NotNull ... options) {
    CodeInsightTestFixture myFixture = py.get().getFixture();

    String testData = "def f[" + extractTypeParamList(expectedTypeList, actualTypeList) + "]():\n" +
                      // Add an artificial first type to handle empty parameter list cases
                      "    expected: tuple[Sentinel, " + expectedTypeList.replace("**", "") + "] = ...\n" +
                      "    actual: tuple[Sentinel, " + actualTypeList.replace("**", "") + "] = ...\n";

    TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
    myFixture.configureByText("a.py", testData);
    ReadAction.runBlocking(() -> {
      PyTargetExpression expectedTuple = myFixture.findElementByText("expected", PyTargetExpression.class);
      PyTupleType expectedTupleType = assertInstanceOf(PyTupleType.class, context.getType(expectedTuple));

      PyTargetExpression actualTuple = myFixture.findElementByText("actual", PyTargetExpression.class);
      PyTupleType actualTupleType = assertInstanceOf(PyTupleType.class, context.getType(actualTuple));

      PyTypeParameterMapping mapping = PyTypeParameterMapping.mapByShape(ContainerUtil.subList(expectedTupleType.getElementTypes(), 1),
                                                                         ContainerUtil.subList(actualTupleType.getElementTypes(), 1),
                                                                         options);
      assertTypeMapping(expectedMapping, mapping, context);
    });
  }

  static void assertTypeMapping(@NotNull String expectedMappingDump,
                                        @Nullable PyTypeParameterMapping actualMapping,
                                        @NotNull TypeEvalContext context) {
    if (expectedMappingDump.isEmpty()) {
      assertNull(actualMapping);
    }
    else {
      assertNotNull(actualMapping, "Expected a successful match, got no match");
      StringBuilder actualMappingDump = new StringBuilder();
      for (Couple<PyType> typePair : actualMapping.getMappedTypes()) {
        actualMappingDump.append(PythonDocumentationProvider.getTypeName(typePair.getFirst(), context));
        actualMappingDump.append(" -> ");
        actualMappingDump.append(PythonDocumentationProvider.getTypeName(typePair.getSecond(), context));
        actualMappingDump.append("\n");
      }
      assertEquals(StringUtil.convertLineSeparators(expectedMappingDump.trim()), StringUtil.convertLineSeparators(actualMappingDump.toString().trim()));
    }
  }

  private static @NotNull String extractTypeParamList(@NotNull String expectedTypeList, @NotNull String actualTypeList) {
    Set<String> allTypeVarNames = new LinkedHashSet<>();
    allTypeVarNames.addAll(StringUtil.findMatches(expectedTypeList, TYPE_VAR_NAME, 0));
    allTypeVarNames.addAll(StringUtil.findMatches(actualTypeList, TYPE_VAR_NAME, 0));

    Set<String> allTypeVarTupleNames = new LinkedHashSet<>();
    allTypeVarTupleNames.addAll(StringUtil.findMatches(expectedTypeList, TYPE_VAR_TUPLE_NAME, 0));
    allTypeVarTupleNames.addAll(StringUtil.findMatches(actualTypeList, TYPE_VAR_TUPLE_NAME, 0));

    Set<String> allParamSpecNames = new LinkedHashSet<>();
    allTypeVarTupleNames.addAll(StringUtil.findMatches(expectedTypeList, PARAM_SPEC_NAME, 0));
    allTypeVarTupleNames.addAll(StringUtil.findMatches(actualTypeList, PARAM_SPEC_NAME, 0));

    return StringUtil.join(ContainerUtil.concat(allTypeVarNames, allTypeVarTupleNames, allParamSpecNames), ", ");
  }

  public void doNegativeShapeMappingTest(@NotNull String expectedTypeList,
                                         @NotNull String actualTypeList,
                                         PyTypeParameterMapping.Option @NotNull ... options) {
    doTestShapeMapping(expectedTypeList, actualTypeList, "", options);
  }
}
