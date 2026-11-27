/*
 * Copyright 2000-2015 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.jetbrains.python;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.search.PsiElementProcessor;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.documentation.docstrings.DocStringFormat;
import com.jetbrains.python.documentation.docstrings.DocStringParser;
import com.jetbrains.python.documentation.docstrings.GoogleCodeStyleDocString;
import com.jetbrains.python.documentation.docstrings.NumpyDocString;
import com.jetbrains.python.documentation.docstrings.SectionBasedDocString;
import com.jetbrains.python.documentation.docstrings.SectionBasedDocString.Section;
import com.jetbrains.python.documentation.docstrings.SectionBasedDocString.SectionField;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.PyStringLiteralExpression;
import com.jetbrains.python.toolbox.Substring;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Mikhail Golubev
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/docstrings")
@Subsystems.QuickDocumentation
@Layers.Functional
public class PySectionBasedDocStringTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/docstrings");

  @Test
  public void testSimpleGoogleDocString() {
    checkSimpleDocstringStructure(findAndParseGoogleStyleDocString());
  }

  @Test
  public void testSimpleNumpyDocstring() {
    checkSimpleDocstringStructure(findAndParseNumpyStyleDocString());
  }

  private static void checkSimpleDocstringStructure(@NotNull SectionBasedDocString docString) {
    assertEquals("Summary", docString.getSummary());
    final List<Section> sections = docString.getSections();
    assertEquals(3, sections.size());

    assertEquals("parameters", sections.get(0).getNormalizedTitle());
    final List<SectionField> paramFields = sections.get(0).getFields();
    assertEquals(2, paramFields.size());
    final SectionField param1 = paramFields.get(0);
    assertEquals("x", param1.getName());
    assertEquals("int", param1.getType());
    assertEquals("first parameter", param1.getDescription());

    final SectionField param2 = paramFields.get(1);
    assertEquals("y", param2.getName());
    assertThat(param2.getType()).isNullOrEmpty();
    assertEquals("second parameter\n" +
                 "with longer description", param2.getDescription());

    assertEquals("raises", sections.get(1).getNormalizedTitle());
    final List<SectionField> exceptionFields = sections.get(1).getFields();
    assertEquals(1, exceptionFields.size());
    final SectionField exception1 = exceptionFields.get(0);
    assertThat(exception1.getName()).isNullOrEmpty();
    assertEquals("Exception", exception1.getType());
    assertEquals("if anything bad happens", exception1.getDescription());

    assertEquals("returns", sections.get(2).getNormalizedTitle());
    final List<SectionField> returnFields = sections.get(2).getFields();
    assertEquals(1, returnFields.size());
    final SectionField return1 = returnFields.get(0);
    assertThat(return1.getName()).isNullOrEmpty();
    assertEquals("None", return1.getType());
    assertEquals("always", return1.getDescription());
  }

  @NotNull
  private Substring findAndParseDocString() {
    py.get().getFixture().configureByFile(py.get().getTestName(true) + ".py");
    final String docStringText = findFirstDocString();

    assertNotNull(docStringText);
    return new Substring(docStringText);
  }

  @NotNull
  private GoogleCodeStyleDocString findAndParseGoogleStyleDocString() {
    return new GoogleCodeStyleDocString(findAndParseDocString());
  }

  @NotNull
  private NumpyDocString findAndParseNumpyStyleDocString() {
    return new NumpyDocString(findAndParseDocString());
  }

  @Nullable
  private String findFirstDocString() {
    final PsiElementProcessor.FindElement<PsiElement> processor = new PsiElementProcessor.FindElement<>() {
      @Override
      public boolean execute(@NotNull PsiElement element) {
        if (element instanceof PyStringLiteralExpression && element.getFirstChild().getNode().getElementType() == PyTokenTypes.DOCSTRING) {
          return setFound(element);
        }
        return true;
      }
    };
    PsiTreeUtil.processElements(py.get().getFixture().getFile(), processor);
    if (!processor.isFound()) {
      return null;
    }
    final PsiElement foundElement = processor.getFoundElement();
    assertNotNull(foundElement);
    return ReadAction.computeBlocking(() -> ((PyStringLiteralExpression)foundElement).getStringValue());
  }

  @Test
  public void testSectionStartAfterQuotes() {
    final GoogleCodeStyleDocString docString = findAndParseGoogleStyleDocString();
    assertThat(docString.getSummary()).isNullOrEmpty();

    assertEquals(2, docString.getSections().size());

    final Section examplesSection = docString.getSections().get(0);
    assertEquals("examples", examplesSection.getNormalizedTitle());
    assertEquals(1, examplesSection.getFields().size());
    final SectionField example1 = examplesSection.getFields().get(0);
    assertThat(example1.getName()).isNullOrEmpty();
    assertThat(example1.getType()).isNullOrEmpty();
    assertEquals("Useless call\n" +
                 "func() == func()", example1.getDescription());

    final Section notesSection = docString.getSections().get(1);
    assertEquals("notes", notesSection.getNormalizedTitle());
    assertEquals(1, notesSection.getFields().size());
    final SectionField note1 = notesSection.getFields().get(0);
    assertThat(note1.getName()).isNullOrEmpty();
    assertThat(note1.getType()).isNullOrEmpty();
    assertEquals("some\n" +
                 "notes", note1.getDescription());
  }

  @Test
  public void testTypeReferences() {
    final GoogleCodeStyleDocString docString = findAndParseGoogleStyleDocString();
    assertThat(docString.getSummary()).isNullOrEmpty();
    assertEquals(2, docString.getSections().size());

    final Section paramSection = docString.getSections().get(0);
    assertEquals(1, paramSection.getFields().size());
    final SectionField param1 = paramSection.getFields().get(0);
    assertEquals("a1", param1.getName());
    assertEquals(":class:`MyClass`", param1.getType());
    assertEquals("used to call :def:`my_function` and access :attr:`my_attr`", param1.getDescription());

    final Section raisesSection = docString.getSections().get(1);
    assertEquals(1, raisesSection.getFields().size());
    final SectionField exception1 = raisesSection.getFields().get(0);
    assertThat(exception1.getName()).isNullOrEmpty();
    assertEquals(":class:`MyException`", exception1.getType());
    assertEquals("thrown in case of any error", exception1.getDescription());
  }

  @Test
  public void testNestedIndentation() {
    final GoogleCodeStyleDocString docString = findAndParseGoogleStyleDocString();
    assertEquals(1, docString.getSections().size());
    final Section section1 = docString.getSections().get(0);
    assertEquals("parameters", section1.getNormalizedTitle());
    assertEquals(1, section1.getFields().size());
    final SectionField param1 = section1.getFields().get(0);
    assertEquals("x", param1.getName());
    assertEquals("int", param1.getType());
    assertEquals("""
                   first line of the description
                   second line
                     third line

                   Example::

                       assert func(42) is None""", param1.getDescription());
  }

  @Test
  public void testMultilineSummary() {
    final GoogleCodeStyleDocString docString = findAndParseGoogleStyleDocString();
    assertEquals("""
                   First line
                   Second line
                   Third line""", docString.getSummary());
  }

  @Test
  public void testNumpyNamedReturnsAndYields() {
    final NumpyDocString docString = findAndParseNumpyStyleDocString();
    assertThat(docString.getSummary()).isNullOrEmpty();
    assertEquals(2, docString.getSections().size());

    final Section returnSection = docString.getSections().get(0);
    assertEquals(2, returnSection.getFields().size());

    final SectionField return1 = returnSection.getFields().get(0);
    assertEquals("status_code", return1.getName());
    assertEquals("int", return1.getType());
    assertEquals("HTTP status code", return1.getDescription());

    final SectionField return2 = returnSection.getFields().get(1);
    assertEquals("template", return2.getName());
    assertEquals("str", return2.getType());
    assertEquals("path to template in template roots", return2.getDescription());

    final Section yieldSection = docString.getSections().get(1);
    assertEquals(1, yieldSection.getFields().size());
    final SectionField yield1 = yieldSection.getFields().get(0);
    assertEquals("progress", yield1.getName());
    assertEquals("float", yield1.getType());
    assertEquals("floating point value in range [0, 1) indicating progress\n" +
                 "of the task", yield1.getDescription());
  }

  @Test
  public void testNumpySignature() {
    final NumpyDocString docString = findAndParseNumpyStyleDocString();
    assertEquals("a.diagonal(offset=0, axis1=0, axis2=1)", docString.getSignature());
    assertEquals("Return specified diagonals.", docString.getSummary());
  }

  @Test
  public void testNumpySectionBlockBreaksOnDoubleEmptyLine() {
    final NumpyDocString docString = findAndParseNumpyStyleDocString();
    assertEquals(1, docString.getSections().size());
    final Section paramSection = docString.getSections().get(0);
    assertEquals("parameters", paramSection.getNormalizedTitle());
    assertEquals(1, paramSection.getFields().size());
    final SectionField param1 = paramSection.getFields().get(0);
    assertEquals("x", param1.getName());
    assertThat(param1.getType()).isNullOrEmpty();
    assertEquals("""
                   First line
                   Second line

                   Line after single break""", param1.getDescription());
  }

  // PY-21883
  @Test
  public void testNumpyCombinesParamsAndOtherParamsSections() {
    final NumpyDocString docString = findAndParseNumpyStyleDocString();
    final List<String> parameters = docString.getParameters();
    assertEquals(List.of("x", "y", "z"), parameters);
  }

  @Test
  public void testGoogleEmptyParamTypeInParenthesis() {
    final GoogleCodeStyleDocString docString = findAndParseGoogleStyleDocString();
    assertEquals(1, docString.getSections().size());
    final Section paramSection = docString.getSections().get(0);
    assertEquals("parameters", paramSection.getNormalizedTitle());
    assertEquals(1, paramSection.getFields().size());
    final SectionField param1 = paramSection.getFields().get(0);
    assertEquals("x", param1.getName());
    assertThat(param1.getDescription()).isNullOrEmpty();
    assertThat(param1.getType()).isNullOrEmpty();
    assertNotNull(param1.getTypeAsSubstring());
    assertEquals(26, param1.getTypeAsSubstring().getStartOffset());
    assertEquals(26, param1.getTypeAsSubstring().getEndOffset());
  }

  @Test
  public void testGoogleReturnTypeNoDescription() {
    final GoogleCodeStyleDocString docString = findAndParseGoogleStyleDocString();
    assertEquals(1, docString.getSections().size());
    final Section returnSection = docString.getSections().get(0);
    assertEquals("returns", returnSection.getNormalizedTitle());
    assertEquals(1, returnSection.getFields().size());
    final SectionField return1 = returnSection.getFields().get(0);
    assertThat(return1.getName()).isNullOrEmpty();
    assertThat(return1.getDescription()).isNullOrEmpty();
    assertEquals("object", return1.getType());
    assertNotNull(return1.getTypeAsSubstring());
    assertEquals(20, return1.getTypeAsSubstring().getStartOffset());
    assertEquals(26, return1.getTypeAsSubstring().getEndOffset());
  }

  @Test
  public void testGoogleNoEmptyLineAfterSummary() {
    final GoogleCodeStyleDocString docString = findAndParseGoogleStyleDocString();
    assertEquals("Summary.", docString.getSummary());
    assertEquals(1, docString.getSections().size());
    assertEquals(1, docString.getSections().get(0).getFields().size());
  }

  @Test
  public void testGoogleParametersSectionWithoutSummary() {
    final GoogleCodeStyleDocString docString = findAndParseGoogleStyleDocString();
    assertThat(docString.getSummary()).isNullOrEmpty();
    assertEquals(1, docString.getSections().size());
    final Section paramSection = docString.getSections().get(0);
    assertEquals("parameters", paramSection.getNormalizedTitle());
    assertEquals(1, paramSection.getFields().size());
  }

  @Test
  public void testGoogleKeywordArgumentsSection() {
    final GoogleCodeStyleDocString docString = findAndParseGoogleStyleDocString();
    assertThat(docString.getSummary()).isNullOrEmpty();
    assertEquals(1, docString.getSections().size());
    assertEquals("keyword arguments", docString.getSections().get(0).getNormalizedTitle());
  }

  // PY-16766
  @Test
  public void testGoogleDocStringContentDetection() {
    assertTrue(DocStringParser.isLikeGoogleDocString(
      """

            My Section:
                some user defined section
           \s
            Parameters:
                param1:\s

            Returns:
        """));
  }

  @Test
  public void testNumpyEmptySectionIndent() {
    final NumpyDocString docString = findAndParseNumpyStyleDocString();
    assertEquals(3, docString.getSections().size());
    final Section paramSection = docString.getSections().get(0);
    assertEquals("parameters", paramSection.getNormalizedTitle());
    assertEquals(2, paramSection.getFields().size());
    final Section exampleSection = docString.getSections().get(1);
    assertEquals(1, exampleSection.getFields().size());
    assertEquals("First sentence.\n" +
                 "Second sentence.", exampleSection.getFields().get(0).getDescription());
    final Section returnSection = docString.getSections().get(2);
    assertEquals(1, returnSection.getFields().size());
    assertEquals("Something", returnSection.getFields().get(0).getType());
  }

  @Test
  public void testGoogleParamNamedLikeSection() {
    final GoogleCodeStyleDocString docString = findAndParseGoogleStyleDocString();
    assertEquals(1, docString.getSections().size());
    final Section paramSection = docString.getSections().get(0);
    assertEquals(2, paramSection.getFields().size());
    assertEquals("x", paramSection.getFields().get(0).getName());
    assertEquals("args", paramSection.getFields().get(1).getName());
  }

  @Test
  public void testGoogleNoColonAfterParameter() {
    final GoogleCodeStyleDocString docString = findAndParseGoogleStyleDocString();
    assertEquals(1, docString.getSections().size());
    final Section paramSection = docString.getSections().get(0);
    assertEquals(2, paramSection.getFields().size());
    final SectionField x = paramSection.getFields().get(0);
    assertEquals("x", x.getName());
    assertThat(x.getType()).isNullOrEmpty();
    assertThat(x.getDescription()).isNullOrEmpty();

    final SectionField y = paramSection.getFields().get(1);
    assertEquals("y", y.getName());
    assertEquals("int", y.getType());
    assertThat(y.getDescription()).isNullOrEmpty();
  }

  @Test
  public void testNumpyMultipleReturns() {
    final NumpyDocString docString = findAndParseNumpyStyleDocString();
    assertEquals(1, docString.getSections().size());
    final Section returnSection = docString.getSections().get(0);
    assertEquals(2, returnSection.getFields().size());
  }

  // PY-16908
  @Test
  public void testNumpyCombinedParamDeclarations() {
    final NumpyDocString docString = findAndParseNumpyStyleDocString();
    assertEquals(1, docString.getSections().size());
    final Section paramSection = docString.getSections().get(0);
    assertEquals(1, paramSection.getFields().size());
    final SectionField firstField = paramSection.getFields().get(0);
    assertThat(firstField.getNames()).containsExactlyInAnyOrder("x", "y", "args", "kwargs");
    assertEquals(firstField.getType(), "Any");
    assertEquals(firstField.getDescription(), "description");
  }

  // PY-16991
  @Test
  public void testGoogleMandatoryIndentationInsideSection() {
    final GoogleCodeStyleDocString docString = findAndParseGoogleStyleDocString();
    assertEquals(3, docString.getSections().size());
    assertThat(docString.getSections().get(0).getFields()).isEmpty();
    assertEquals(1, docString.getSections().get(1).getFields().size());
    final Section thirdSection = docString.getSections().get(2);
    assertEquals(1, thirdSection.getFields().size());
    final SectionField firstExample = thirdSection.getFields().get(0);
    assertThat(firstExample.getName()).isNullOrEmpty();
    assertThat(firstExample.getType()).isNullOrEmpty();
    assertEquals("first line\n" +
                 "second line", firstExample.getDescription());
  }

  // PY-17002
  @Test
  public void testGoogleNoClosingParenthesisAfterParamType() {
    final GoogleCodeStyleDocString docString = findAndParseGoogleStyleDocString();
    assertEquals(1, docString.getSections().size());
    final List<SectionField> params = docString.getSections().get(0).getFields();
    assertEquals(2, params.size());
    assertEquals("Foo", params.get(0).getType());
    assertEquals("Bar", params.get(1).getType());
  }

  // PY-17657, PY-16303
  @Test
  public void testNotGoogleFormatIfDocstringContainTags() {
    assertEquals(DocStringFormat.REST, DocStringParser.guessDocStringFormat("""
                                                                            ""\"
                                                                            :type sub_field: FieldDescriptor | () -> FieldDescriptor
                                                                            :param sub_field: The type of field in this collection
                                                                                Tip: You can pass a ValueObject class here to ...
                                                                                Example:
                                                                                    addresses = field.Collection(AddressObject)
                                                                            ""\""""));

    assertEquals(DocStringFormat.REST, DocStringParser.guessDocStringFormat("""
                                                                            ""\"
                                                                            Args:
                                                                                :param Tuple[int, int] name: Some description
                                                                            ""\""""));
  }

  // PY-31025
  @Test
  public void testGoogleDescriptionOfReturnValueWithoutType() {
    final GoogleCodeStyleDocString docString = findAndParseGoogleStyleDocString();
    assertEquals("return value description", docString.getReturnDescription());
  }

  // PY-31025
  @Test
  public void testGoogleMultilineDescriptionOfReturnValueWithoutType() {
    final GoogleCodeStyleDocString docString = findAndParseGoogleStyleDocString();
    assertEquals("return value description\n" +
                 "with continuation", docString.getReturnDescription());
  }

  // PY-31025
  @Test
  public void testGoogleDescriptionOfReturnValueOnNextLine() {
    final GoogleCodeStyleDocString docString = findAndParseGoogleStyleDocString();
    assertEquals("return value description", docString.getReturnDescription());
  }
}
