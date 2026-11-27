// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.codeInsight.mlcompletion

import com.intellij.codeInsight.completion.ml.MLFeatureValue
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyMlCompletionFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/codeInsight/mlcompletion")
@Subsystems.CodeInsight
@Layers.Functional
class PyMlCompletionFeaturesTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val ml by pyMlCompletionFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/codeInsight/mlcompletion")

  // Context features

  @Test
  fun testIsInConditionSimpleIf(): Unit = ml.doContextFeaturesTest(Pair("is_in_condition", MLFeatureValue.binary(true)))
  @Test
  fun testIsInConditionSimpleElif(): Unit = ml.doContextFeaturesTest(Pair("is_in_condition", MLFeatureValue.binary(true)))
  @Test
  fun testIsInConditionIfBody(): Unit = ml.doContextFeaturesTest(Pair("is_in_condition", MLFeatureValue.binary(false)))
  @Test
  fun testIsInConditionIfBodyNonZeroPrefix(): Unit = ml.doContextFeaturesTest(Pair("is_in_condition", MLFeatureValue.binary(false)))
  @Test
  fun testIsInConditionArgumentContextOfCall(): Unit = ml.doContextFeaturesTest(Pair("is_in_condition", MLFeatureValue.binary(false)))
  @Test
  fun testIsInConditionWhileConditionStatement(): Unit = ml.doContextFeaturesTest(Pair("is_in_condition", MLFeatureValue.binary(true)))

  @Test
  fun testIsInForSimple(): Unit = ml.doContextFeaturesTest(Pair("is_in_for_statement", MLFeatureValue.binary(true)))
  @Test
  fun testIsInForOneLetterPrefix(): Unit = ml.doContextFeaturesTest(Pair("is_in_for_statement", MLFeatureValue.binary(true)))
  @Test
  fun testIsInForAfterIn(): Unit = ml.doContextFeaturesTest(Pair("is_in_for_statement", MLFeatureValue.binary(true)))
  @Test
  fun testIsInForAfterInOneLetterPrefix(): Unit = ml.doContextFeaturesTest(Pair("is_in_for_statement", MLFeatureValue.binary(true)))
  @Test
  fun testIsInForBody(): Unit = ml.doContextFeaturesTest(Pair("is_in_for_statement", MLFeatureValue.binary(false)))

  @Test
  fun testIsAfterIfWithoutElseSimple(): Unit = ml.doContextFeaturesTest(Pair("is_after_if_statement_without_else_branch", MLFeatureValue.binary(true)))
  @Test
  fun testIsAfterIfWithoutElseAfterElse(): Unit = ml.doContextFeaturesTest(Pair("is_after_if_statement_without_else_branch", MLFeatureValue.binary(false)))
  @Test
  fun testIsAfterIfWithoutElseAfterSameLevelLine(): Unit = ml.doContextFeaturesTest(Pair("is_after_if_statement_without_else_branch", MLFeatureValue.binary(false)))
  @Test
  fun testIsAfterIfWithoutElseAfterElifOneLetterPrefix(): Unit = ml.doContextFeaturesTest(Pair("is_after_if_statement_without_else_branch", MLFeatureValue.binary(true)))
  @Test
  fun testIsAfterIfWithoutElseNestedIfAfterElse(): Unit = ml.doContextFeaturesTest(Pair("is_after_if_statement_without_else_branch", MLFeatureValue.binary(false)))
  @Test
  fun testIsAfterIfWithoutElseNestedIfOneLetterPrefix(): Unit = ml.doContextFeaturesTest(Pair("is_after_if_statement_without_else_branch", MLFeatureValue.binary(true)))

  @Test
  fun testIsDirectlyInArgumentsContextSimple(): Unit = ml.doContextFeaturesTest(Pair("is_directly_in_arguments_context", MLFeatureValue.binary(true)))
  @Test
  fun testIsDirectlyInArgumentsContextSecondArgumentWithPrefix(): Unit = ml.doContextFeaturesTest(Pair("is_directly_in_arguments_context", MLFeatureValue.binary(true)))
  @Test
  fun testIsDirectlyInArgumentsContextAfterNamedParameter(): Unit = ml.doContextFeaturesTest(Pair("is_directly_in_arguments_context", MLFeatureValue.binary(false)))
  @Test
  fun testIsDirectlyInArgumentsContextInNestedCall(): Unit = ml.doContextFeaturesTest(Pair("is_directly_in_arguments_context", MLFeatureValue.binary(true)))

  @Test
  fun testArgumentFeaturesFirstArg(): Unit = ml.doContextFeaturesTest(Pair("is_in_arguments", MLFeatureValue.binary(true)),
                                                             Pair("is_directly_in_arguments_context", MLFeatureValue.binary(true)),
                                                             Pair("is_into_keyword_arg", MLFeatureValue.binary(false)),
                                                             Pair("have_named_arg_left", MLFeatureValue.binary(false)),
                                                             Pair("have_named_arg_right", MLFeatureValue.binary(false)),
                                                             Pair("argument_index", MLFeatureValue.numerical(0)),
                                                             Pair("number_of_arguments_already", MLFeatureValue.numerical(1)))

  @Test
  fun testArgumentFeaturesThirdArg(): Unit = ml.doContextFeaturesTest(Pair("is_in_arguments", MLFeatureValue.binary(true)),
                                                             Pair("is_directly_in_arguments_context", MLFeatureValue.binary(true)),
                                                             Pair("is_into_keyword_arg", MLFeatureValue.binary(false)),
                                                             Pair("have_named_arg_left", MLFeatureValue.binary(true)),
                                                             Pair("have_named_arg_right", MLFeatureValue.binary(true)),
                                                             Pair("argument_index", MLFeatureValue.numerical(2)),
                                                             Pair("number_of_arguments_already", MLFeatureValue.numerical(4)))

  @Test
  fun testArgumentFeaturesInNamedArg(): Unit = ml.doContextFeaturesTest(Pair("is_in_arguments", MLFeatureValue.binary(true)),
                                                             Pair("is_directly_in_arguments_context", MLFeatureValue.binary(false)),
                                                             Pair("is_into_keyword_arg", MLFeatureValue.binary(true)),
                                                             Pair("have_named_arg_left", MLFeatureValue.binary(true)),
                                                             Pair("have_named_arg_right", MLFeatureValue.binary(true)),
                                                             Pair("argument_index", MLFeatureValue.numerical(2)),
                                                             Pair("number_of_arguments_already", MLFeatureValue.numerical(4)))

  @Test
  fun testPrevNeighbourKeywordsIfSomethingIn(): Unit = ml.doContextFeaturesTest(arrayListOf(Pair("prev_neighbour_keyword_1", MLFeatureValue.numerical(ml.kwId("in")))),
                                                                       arrayListOf("prev_neighbour_keyword_2"))
  @Test
  fun testPrevNeighbourKeywordsNotIn(): Unit = ml.doContextFeaturesTest(Pair("prev_neighbour_keyword_1", MLFeatureValue.numerical(ml.kwId("in"))),
                                                               Pair("prev_neighbour_keyword_2", MLFeatureValue.numerical(ml.kwId("not"))))

  @Test
  fun testSameLineKeywordsIfSomethingIn(): Unit = ml.doContextFeaturesTest(Pair("prev_same_line_keyword_1", MLFeatureValue.numerical(ml.kwId("in"))),
                                                                  Pair("prev_same_line_keyword_2", MLFeatureValue.numerical(ml.kwId("if"))))
  @Test
  fun testSameLineKeywordsIfSomethingInWithPrevLine(): Unit = ml.doContextFeaturesTest(Pair("prev_same_line_keyword_1", MLFeatureValue.numerical(ml.kwId("in"))),
                                                                              Pair("prev_same_line_keyword_2", MLFeatureValue.numerical(ml.kwId("if"))))

  @Test
  fun testSameColumnKeywordsIfElif(): Unit = ml.doContextFeaturesTest(Pair("prev_same_column_keyword_1", MLFeatureValue.numerical(ml.kwId("elif"))),
                                                             Pair("prev_same_column_keyword_2", MLFeatureValue.numerical(ml.kwId("if"))))
  @Test
  fun testSameColumnKeywordsIfSeparateLineIf(): Unit = ml.doContextFeaturesTest(arrayListOf(Pair("prev_same_column_keyword_1", MLFeatureValue.numerical(ml.kwId("if")))),
                                                                       arrayListOf("prev_same_column_keyword_2"))
  @Test
  fun testSameColumnKeywordsDefDef(): Unit = ml.doContextFeaturesTest(Pair("prev_same_column_keyword_1", MLFeatureValue.numerical(ml.kwId("def"))),
                                                             Pair("prev_same_column_keyword_2", MLFeatureValue.numerical(ml.kwId("def"))))
  @Test
  fun testSameColumnKeywordsDefDefIntoCalss(): Unit = ml.doContextFeaturesTest(Pair("prev_same_column_keyword_1", MLFeatureValue.numerical(ml.kwId("def"))),
                                                                      Pair("prev_same_column_keyword_2", MLFeatureValue.numerical(ml.kwId("def"))))
  @Test
  fun testSameColumnKeywordsIfFor(): Unit = ml.doContextFeaturesTest(Pair("prev_same_column_keyword_1", MLFeatureValue.numerical(ml.kwId("if"))),
                                                            Pair("prev_same_column_keyword_2", MLFeatureValue.numerical(ml.kwId("for"))))
  @Test
  fun testSameColumnKeywordsForSeparateLineIf(): Unit = ml.doContextFeaturesTest(arrayListOf(Pair("prev_same_column_keyword_1", MLFeatureValue.numerical(ml.kwId("if")))),
                                                                        arrayListOf("prev_same_column_keyword_2"))

  @Test
  fun testHaveOpeningRoundBracket(): Unit = ml.doContextFeaturesTest(Pair("have_opening_round_bracket", MLFeatureValue.binary(true)))

  @Test
  fun testHaveOpeningSquareBracket(): Unit = ml.doContextFeaturesTest(
    Pair("have_opening_square_bracket", MLFeatureValue.binary(true)),
    Pair("have_opening_round_bracket", MLFeatureValue.binary(false)))

  @Test
  fun testHaveOpeningBrace(): Unit = ml.doContextFeaturesTest(Pair("have_opening_brace", MLFeatureValue.binary(true)))

  @Test
  fun testInsideClassConstructorPlace(): Unit = ml.doContextFeaturesTest(Pair("containing_class_have_constructor", MLFeatureValue.binary(false)),
                                                                Pair("diff_lines_with_class_def", MLFeatureValue.numerical(1)))

  @Test
  fun testInsideClassAfterConstructor(): Unit = ml.doContextFeaturesTest(Pair("containing_class_have_constructor", MLFeatureValue.binary(true)),
                                                                Pair("diff_lines_with_class_def", MLFeatureValue.numerical(4)))

  @Test
  fun testNumOfPrevQualifiersIs3(): Unit = ml.doContextFeaturesTest(Pair("num_of_prev_qualifiers", MLFeatureValue.numerical(3)))

  @Test
  fun testNumOfPrevQualifiersIs4(): Unit = ml.doContextFeaturesTest(Pair("num_of_prev_qualifiers", MLFeatureValue.numerical(4)))

  @Test
  fun testNumOfPrevQualifiersIs1(): Unit = ml.doContextFeaturesTest(Pair("num_of_prev_qualifiers", MLFeatureValue.numerical(1)))

  // Element features

  @Test
  fun testDictKey(): Unit = ml.doElementFeaturesTest("\"dict_key\"",
                                            Pair("is_dict_key", MLFeatureValue.binary(true)),
                                            Pair("underscore_type", MLFeatureValue.categorical(
                                              PyCompletionFeatures.ElementNameUnderscoreType.NO_UNDERSCORE)))

  @Test
  fun testIsTakesParameterSelf(): Unit = ml.doElementFeaturesTest(listOf(
    Pair("foo", listOf(Pair("is_takes_parameter_self", MLFeatureValue.binary(true)))),
    Pair("__init__", listOf(Pair("is_takes_parameter_self", MLFeatureValue.binary(true)))),
    Pair("bar", listOf(Pair("is_takes_parameter_self", MLFeatureValue.binary(false))))))

  @Test
  fun testUnderscoreTypeTwoStartEnd(): Unit = ml.doElementFeaturesTest("__init__",
                                                              Pair("underscore_type", MLFeatureValue.categorical(
                                                                PyCompletionFeatures.ElementNameUnderscoreType.TWO_START_END)))

  @Test
  fun testUnderscoreTypeTwoStart(): Unit = ml.doElementFeaturesTest(listOf(
    Pair("__private_var",
         listOf(Pair("underscore_type", MLFeatureValue.categorical(PyCompletionFeatures.ElementNameUnderscoreType.TWO_START)))),
    Pair("_private_var",
         listOf(Pair("underscore_type", MLFeatureValue.categorical(PyCompletionFeatures.ElementNameUnderscoreType.ONE_START))))))

  @Test
  fun testNumberOfOccurrencesFunction(): Unit = ml.doElementFeaturesTest("min",
                                                                Pair("number_of_occurrences_in_scope", MLFeatureValue.numerical(2)),
                                                                Pair("kind", MLFeatureValue.categorical(PyCompletionMlElementKind.FUNCTION)),
                                                                Pair("is_builtins", MLFeatureValue.binary(true)))

  @Test
  fun testNumberOfOccurrencesClass(): Unit = ml.doElementFeaturesTest("MyClazz",
                                                             Pair("number_of_occurrences_in_scope", MLFeatureValue.numerical(1)),
                                                             Pair("kind", MLFeatureValue.categorical(PyCompletionMlElementKind.TYPE_OR_CLASS)),
                                                             Pair("is_builtins", MLFeatureValue.binary(false)))

  @Test
  fun testNumberOfOccurrencesNamedArgsEmptyPrefix(): Unit = ml.doElementFeaturesTest("file=",
                                                                            Pair("number_of_occurrences_in_scope", MLFeatureValue.numerical(0)),
                                                                            Pair("kind", MLFeatureValue.categorical(PyCompletionMlElementKind.NAMED_ARG)),
                                                                            Pair("is_builtins", MLFeatureValue.binary(false)))

  @Test
  fun testNumberOfOccurrencesPackagesOrModules(): Unit = ml.doElementFeaturesTest("collections",
                                                                         Pair("number_of_occurrences_in_scope", MLFeatureValue.numerical(1)),
                                                                         Pair("kind", MLFeatureValue.categorical(PyCompletionMlElementKind.PACKAGE_OR_MODULE)),
                                                                         Pair("is_builtins", MLFeatureValue.binary(false)))

  @Test
  fun testKindNamedArg(): Unit = ml.doElementFeaturesTest("sep=",
                                                 Pair("kind", MLFeatureValue.categorical(PyCompletionMlElementKind.NAMED_ARG)),
                                                 Pair("number_of_tokens", MLFeatureValue.numerical(1)),
                                                 Pair("is_builtins", MLFeatureValue.binary(false)))

  @Test
  fun testClassBuiltins(): Unit = ml.doElementFeaturesTest("Exception",
                                                  Pair("kind", MLFeatureValue.categorical(PyCompletionMlElementKind.TYPE_OR_CLASS)),
                                                  Pair("number_of_tokens", MLFeatureValue.numerical(1)),
                                                  Pair("is_builtins", MLFeatureValue.binary(true)))

  @Test
  fun testClassNotBuiltins(): Unit = ml.doElementFeaturesTest("MyClazz",
                                                     Pair("kind", MLFeatureValue.categorical(PyCompletionMlElementKind.TYPE_OR_CLASS)),
                                                     Pair("number_of_tokens", MLFeatureValue.numerical(2)),
                                                     Pair("is_builtins", MLFeatureValue.binary(false)))

  @Test
  fun testFunctionBuiltins(): Unit = ml.doElementFeaturesTest("max",
                                                     Pair("kind", MLFeatureValue.categorical(PyCompletionMlElementKind.FUNCTION)),
                                                     Pair("is_builtins", MLFeatureValue.binary(true)))

  @Test
  fun testFunctionNotBuiltins(): Unit = ml.doElementFeaturesTest("my_not_builtins_function",
                                                        Pair("kind", MLFeatureValue.categorical(PyCompletionMlElementKind.FUNCTION)),
                                                        Pair("number_of_tokens", MLFeatureValue.numerical(4)),
                                                        Pair("is_builtins", MLFeatureValue.binary(false)))

  @Test
  fun testKindPackageOrModule(): Unit = ml.doElementFeaturesTest("sys",
                                                        Pair("kind", MLFeatureValue.categorical(PyCompletionMlElementKind.PACKAGE_OR_MODULE)),
                                                        Pair("is_builtins", MLFeatureValue.binary(false)))

  @Test
  fun testKindFromTargetAssignment(): Unit = ml.doElementFeaturesTest("local_variable",
                                                    Pair("kind", MLFeatureValue.categorical(PyCompletionMlElementKind.FROM_TARGET)),
                                                    Pair("is_builtins", MLFeatureValue.binary(false)))

  @Test
  fun testKindFromTargetAs(): Unit = ml.doElementFeaturesTest("as_target",
                                                    Pair("kind", MLFeatureValue.categorical(PyCompletionMlElementKind.FROM_TARGET)),
                                                    Pair("is_builtins", MLFeatureValue.binary(false)))

  @Test
  fun testKindKeyword(): Unit = ml.doElementFeaturesTest("if",
                                                arrayListOf(
                                                  Pair("kind", MLFeatureValue.categorical(PyCompletionMlElementKind.KEYWORD)),
                                                  Pair("keyword_id", MLFeatureValue.numerical(ml.kwId("if"))),
                                                  Pair("is_builtins", MLFeatureValue.binary(false))),
                                                arrayListOf("standard_type"))

  @Test
  fun testScopeMatchesSimple(): Unit = ml.doElementFeaturesTest("abacaba",
                                                          Pair("scope_num_names", MLFeatureValue.numerical(5)),
                                                          Pair("scope_num_different_names", MLFeatureValue.numerical(3)),
                                                          Pair("scope_num_matches", MLFeatureValue.numerical(2)),
                                                          Pair("scope_num_tokens_matches", MLFeatureValue.numerical(2)))

  @Test
  fun testScopeMatchesTokens(): Unit = ml.doElementFeaturesTest("oneFourThreeTwo",
                                                       Pair("scope_num_names", MLFeatureValue.numerical(13)),
                                                       Pair("scope_num_different_names", MLFeatureValue.numerical(10)),
                                                       Pair("scope_num_matches", MLFeatureValue.numerical(1)),
                                                       Pair("scope_num_tokens_matches", MLFeatureValue.numerical(20)))

  @Test
  fun testScopeMatchesNonEmptyPrefix(): Unit = ml.doElementFeaturesTest("someParam1",
                                                       Pair("scope_num_names", MLFeatureValue.numerical(6)),
                                                       Pair("scope_num_different_names", MLFeatureValue.numerical(4)),
                                                       Pair("scope_num_matches", MLFeatureValue.numerical(2)),
                                                       Pair("scope_num_tokens_matches", MLFeatureValue.numerical(6)))

  @Test
  fun testScopeFileDontConsiderFunctionBodies(): Unit = ml.doElementFeaturesTest("SOME_VAR_3",
                                                               Pair("scope_num_names", MLFeatureValue.numerical(6)),
                                                               Pair("scope_num_different_names", MLFeatureValue.numerical(6)),
                                                               Pair("scope_num_matches", MLFeatureValue.numerical(1)),
                                                               Pair("scope_num_tokens_matches", MLFeatureValue.numerical(8)))

  @Test
  fun testScopeClassDontConsiderFunctionBodies(): Unit = ml.doElementFeaturesTest("SOME_VAR_3",
                                                                        Pair("scope_num_names", MLFeatureValue.numerical(7)),
                                                                        Pair("scope_num_different_names", MLFeatureValue.numerical(7)),
                                                                        Pair("scope_num_matches", MLFeatureValue.numerical(1)),
                                                                        Pair("scope_num_tokens_matches", MLFeatureValue.numerical(9)))

  @Test
  fun testSameLineMatchingSimple(): Unit = ml.doElementFeaturesTest("some_param3",
                                                                         Pair("same_line_num_names", MLFeatureValue.numerical(6)),
                                                                         Pair("same_line_num_different_names", MLFeatureValue.numerical(5)),
                                                                         Pair("same_line_num_matches", MLFeatureValue.numerical(0)),
                                                                         Pair("same_line_num_tokens_matches", MLFeatureValue.numerical(5)))

  @Test
  fun testReceiverMatchesSimple(): Unit = ml.doElementFeaturesTest("someParam",
                                                          Pair("receiver_name_matches", MLFeatureValue.binary(true)),
                                                          Pair("receiver_num_matched_tokens", MLFeatureValue.numerical(2)),
                                                          Pair("receiver_tokens_num", MLFeatureValue.numerical(2)))

  @Test
  fun testReceiverMatchesTokens(): Unit = ml.doElementFeaturesTest("someToken2_sets1",
                                                          Pair("receiver_name_matches", MLFeatureValue.binary(false)),
                                                          Pair("receiver_num_matched_tokens", MLFeatureValue.numerical(3)),
                                                          Pair("receiver_tokens_num", MLFeatureValue.numerical(3)))

  @Test
  fun testReceiverMatchesAssignment(): Unit = ml.doElementFeaturesTest("abaCaba",
                                                          Pair("receiver_name_matches", MLFeatureValue.binary(true)),
                                                          Pair("receiver_num_matched_tokens", MLFeatureValue.numerical(2)),
                                                          Pair("receiver_tokens_num", MLFeatureValue.numerical(2)))

  @Test
  fun testReceiverMatchesTokensUpperCase(): Unit = ml.doElementFeaturesTest("SOME_TOKENS_SET",
                                                          Pair("receiver_name_matches", MLFeatureValue.binary(false)),
                                                          Pair("receiver_num_matched_tokens", MLFeatureValue.numerical(3)),
                                                          Pair("receiver_tokens_num", MLFeatureValue.numerical(3)))

  @Test
  fun testMatchesWithEnclosingMethodTheSameName(): Unit = ml.doElementFeaturesTest(
    "_qwer_tyuio_asdf_gh",
    Pair("number_of_tokens", MLFeatureValue.numerical(4)),
    Pair("matches_with_enclosing_method", MLFeatureValue.binary(true)),
    Pair("matched_tokens_with_enclosing_method", MLFeatureValue.numerical(4))
  )

  @Test
  fun testMatchesWithEnclosingMethodAlmostTheSameName(): Unit = ml.doElementFeaturesTest(
    "_qwer_tyuio_asdf_gh",
    listOf(Pair("number_of_tokens", MLFeatureValue.numerical(4)),
    Pair("matched_tokens_with_enclosing_method", MLFeatureValue.numerical(4))),
    listOf("matches_with_enclosing_method")
  )

  @Test
  fun testLocationSameFileAndMethodAndClass(): Unit = ml.doElementFeaturesTest(
    "some_variable",
    Pair("is_the_same_file", MLFeatureValue.binary(true)),
    Pair("is_the_same_class", MLFeatureValue.binary(true)),
    Pair("is_the_same_method", MLFeatureValue.binary(true))
  )

  @Test
  fun testLocationSameFileAndClass(): Unit = ml.doElementFeaturesTest(
    "some_variable",
    listOf(Pair("is_the_same_file", MLFeatureValue.binary(true)), Pair("is_the_same_class", MLFeatureValue.binary(true))),
    listOf("is_the_same_method")
  )

  @Test
  fun testLocationSameFileAndMethod(): Unit = ml.doElementFeaturesTest(
    "some_variable",
    listOf(Pair("is_the_same_file", MLFeatureValue.binary(true)), Pair("is_the_same_method", MLFeatureValue.binary(true))),
    listOf("is_the_same_class")
  )

  @Test
  fun testLocationSameFileOnly(): Unit = ml.doElementFeaturesTest(
    "some_function",
    listOf(Pair("is_the_same_file", MLFeatureValue.binary(true))),
    listOf("is_the_same_class", "is_the_same_method")
  )

  @Test
  fun testLocationDifferentFile(): Unit = ml.doElementFeaturesTest(
    "min",
    emptyList(),
    listOf("is_the_same_file", "is_the_same_class", "is_the_same_method")
  )
}