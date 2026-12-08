// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.fir.testGenerator.codeinsight

import org.jetbrains.kotlin.checkers.AbstractJavaAgainstKotlinSourceCheckerTest
import org.jetbrains.kotlin.idea.codeInsight.codevision.AbstractKotlinCodeVisionProviderTest
import org.jetbrains.kotlin.idea.k2.AbstractK2ExpressionTypeTest
import org.jetbrains.kotlin.idea.k2.AbstractKotlinFirBreadcrumbsTest
import org.jetbrains.kotlin.idea.k2.AbstractKotlinFirJoinLinesTest
import org.jetbrains.kotlin.idea.k2.AbstractKotlinFirPairMatcherTest
import org.jetbrains.kotlin.idea.k2.AbstractScriptGotoDeclarationMultifileTest
import org.jetbrains.kotlin.idea.k2.copyPaste.AbstractK2InsertImportOnPasteTest
import org.jetbrains.kotlin.idea.k2.copyPaste.AbstractK2PlainTextImportsCopyPastePostProcessorTest
import org.jetbrains.kotlin.idea.k2.generate.AbstractFirGenerateHashCodeAndEqualsActionTest
import org.jetbrains.kotlin.idea.k2.generate.AbstractFirGenerateSecondaryConstructorActionTest
import org.jetbrains.kotlin.idea.k2.generate.AbstractFirGenerateTestSupportMethodActionTest
import org.jetbrains.kotlin.idea.k2.generate.AbstractFirGenerateToStringActionTest
import org.jetbrains.kotlin.idea.k2.hierarchy.AbstractFirHierarchyTest
import org.jetbrains.kotlin.idea.k2.hierarchy.AbstractFirHierarchyWithLibTest
import org.jetbrains.kotlin.idea.k2.hierarchy.AbstractHierarchyMultiplatformTest
import org.jetbrains.kotlin.idea.k2.hints.AbstractKtCallChainHintsProviderTest
import org.jetbrains.kotlin.idea.k2.hints.AbstractKtDefaultParameterInlayHintsProviderTest
import org.jetbrains.kotlin.idea.k2.hints.AbstractKtLambdasHintsProviderTest
import org.jetbrains.kotlin.idea.k2.hints.AbstractKtParameterHintsProviderTest
import org.jetbrains.kotlin.idea.k2.hints.AbstractKtReferenceTypeHintsProviderTest
import org.jetbrains.kotlin.idea.k2.hints.AbstractKtValuesHintsProviderTest
import org.jetbrains.kotlin.idea.k2.hints.compilerPlugins.AbstractCompilerPluginDeclarationHighlighterTest
import org.jetbrains.kotlin.idea.k2.hints.compilerPlugins.AbstractKtBundledCompilerDeclarationsHintProviderTest
import org.jetbrains.kotlin.idea.k2.hints.compilerPlugins.AbstractKtBundledCompilerPluginModalityHintProviderTest
import org.jetbrains.kotlin.idea.k2.hints.compilerPlugins.AbstractKtBundledCompilerSupertypesHintProviderTest
import org.jetbrains.kotlin.idea.k2.hints.compilerPlugins.AbstractKtThirdPartyCompilerDeclarationsHintProviderTest
import org.jetbrains.kotlin.idea.k2.hints.compilerPlugins.AbstractKtThirdPartyCompilerPluginModalityHintProviderTest
import org.jetbrains.kotlin.idea.k2.hints.compilerPlugins.AbstractKtThirdPartyCompilerSupertypesHintProviderTest
import org.jetbrains.kotlin.idea.k2.moveUpDown.AbstractFirMoveLeftRightTest
import org.jetbrains.kotlin.idea.k2.moveUpDown.AbstractKotlinFirMoveStatementTest
import org.jetbrains.kotlin.idea.k2.quickDoc.AbstractFirRenderingKDocTest
import org.jetbrains.kotlin.idea.k2.selection.AbstractK2ExpressionSelectionTest
import org.jetbrains.kotlin.idea.k2.selection.AbstractK2SmartSelectionTest
import org.jetbrains.kotlin.idea.k2.selection.AbstractK2WordSelectionTest
import org.jetbrains.kotlin.idea.k2.slicer.AbstractFirSlicerLeafGroupingTest
import org.jetbrains.kotlin.idea.k2.slicer.AbstractFirSlicerMultiplatformTest
import org.jetbrains.kotlin.idea.k2.slicer.AbstractFirSlicerNullnessGroupingTest
import org.jetbrains.kotlin.idea.k2.slicer.AbstractFirSlicerTreeTest
import org.jetbrains.kotlin.idea.k2.structureView.AbstractKotlinGoToSuperDeclarationsHandlerTest
import org.jetbrains.kotlin.idea.k2.structureView.AbstractKotlinGotoSuperMultiModuleTest
import org.jetbrains.kotlin.idea.k2.surroundWith.AbstractKotlinFirSurroundWithTest
import org.jetbrains.kotlin.idea.k2.unwrap.AbstractKotlinFirUnwrapRemoveTest
import org.jetbrains.kotlin.idea.navigation.AbstractKotlinGotoImplementationMultiModuleTest
import org.jetbrains.kotlin.idea.navigation.AbstractKotlinGotoImplementationMultifileTest
import org.jetbrains.kotlin.idea.navigation.AbstractKotlinGotoImplementationTest
import org.jetbrains.kotlin.idea.navigationToolbar.AbstractKotlinNavBarTest
import org.jetbrains.kotlin.idea.refactoring.AbstractNameSuggestionProviderTest
import org.jetbrains.kotlin.testGenerator.model.GroupCategory.CODE_INSIGHT
import org.jetbrains.kotlin.testGenerator.model.Junit5Suite
import org.jetbrains.kotlin.testGenerator.model.MutableTWorkspace
import org.jetbrains.kotlin.testGenerator.model.Patterns.DIRECTORY
import org.jetbrains.kotlin.testGenerator.model.Patterns.KT
import org.jetbrains.kotlin.testGenerator.model.Patterns.KT_OR_KTS
import org.jetbrains.kotlin.testGenerator.model.Patterns.KT_WITHOUT_DOTS
import org.jetbrains.kotlin.testGenerator.model.Patterns.TEST
import org.jetbrains.kotlin.testGenerator.model.Patterns.forRegex
import org.jetbrains.kotlin.testGenerator.model.model
import org.jetbrains.kotlin.testGenerator.model.or
import org.jetbrains.kotlin.testGenerator.model.testClass
import org.jetbrains.kotlin.testGenerator.model.testGroup

internal fun MutableTWorkspace.generateK2CodeInsightTests() {
    generateK2InspectionTests()
    generateK2FixTests()
    generateK2IntentionTests()
    generateK2StructureViewTests()
    generateK2PostfixTemplateTests()
    generateK2LiveTemplateTests()
    generateK2LineMarkerTests()

    testGroup("code-insight/kotlin.code-insight.k2", category = CODE_INSIGHT) {
        testClass<AbstractKotlinGoToSuperDeclarationsHandlerTest>(junit5 = Junit5Suite()) {
            model("gotoSuperDeclarationsHandler", pattern = KT_WITHOUT_DOTS)
        }

        testClass<AbstractK2ExpressionSelectionTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/expressionSelection", pattern = KT_OR_KTS)
        }

        testClass<AbstractK2SmartSelectionTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/smartSelection", pattern = KT_WITHOUT_DOTS)
        }

        testClass<AbstractK2WordSelectionTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/wordSelection", pattern = DIRECTORY)
        }

        testClass<AbstractKotlinGotoSuperMultiModuleTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/navigation/gotoSuper/multiModule", isRecursive = false, pattern = DIRECTORY)
        }

        testClass<AbstractKotlinGotoImplementationTest>(generatedClassName = "org.jetbrains.kotlin.idea.k2.navigation.KotlinGotoImplementationTestGenerated", junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/navigation/implementations", isRecursive = false)
        }
        testClass<AbstractKotlinGotoImplementationMultifileTest>(generatedClassName = "org.jetbrains.kotlin.idea.k2.navigation.KotlinGotoImplementationMultifileTestGenerated", junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/navigation/implementations/multifile/javaKotlin", testMethodName = "doJavaKotlinTest")
            model("../../../idea/tests/testData/navigation/implementations/multifile/kotlinJava", testMethodName = "doKotlinJavaTest")
        }
        testClass<AbstractKotlinGotoImplementationMultiModuleTest>(generatedClassName = "org.jetbrains.kotlin.idea.k2.navigation.KotlinGotoImplementationMultiModuleTestGenerated", junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/navigation/implementations/multiModule", isRecursive = false, pattern = DIRECTORY)
        }
        testClass<AbstractKotlinNavBarTest>(generatedClassName = "org.jetbrains.kotlin.idea.k2.navigationToolbar.KotlinNavBarTestGenerated", junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/navigationToolbar", isRecursive = false, pattern = KT_OR_KTS)
        }
        testClass<AbstractNameSuggestionProviderTest>(generatedClassName = "org.jetbrains.kotlin.idea.k2.KotlinNameSuggestionProviderTestGenerated", junit5 = Junit5Suite()) {
            model("refactoring/nameSuggestionProvider")
        }
        testClass<AbstractKotlinFirSurroundWithTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/codeInsight/surroundWith/if", testMethodName = "doTestWithIfSurrounder")
            model("../../../idea/tests/testData/codeInsight/surroundWith/ifElse", testMethodName = "doTestWithIfElseSurrounder")
            model("../../../idea/tests/testData/codeInsight/surroundWith/ifElseExpression", testMethodName = "doTestWithIfElseExpressionSurrounder")
            model("../../../idea/tests/testData/codeInsight/surroundWith/ifElseExpressionBraces", testMethodName = "doTestWithIfElseExpressionBracesSurrounder")
            model("../../../idea/tests/testData/codeInsight/surroundWith/not", testMethodName = "doTestWithNotSurrounder")
            model("../../../idea/tests/testData/codeInsight/surroundWith/parentheses", testMethodName = "doTestWithParenthesesSurrounder")
            model("../../../idea/tests/testData/codeInsight/surroundWith/stringTemplate", testMethodName = "doTestWithStringTemplateSurrounder")
            model("../../../idea/tests/testData/codeInsight/surroundWith/when", testMethodName = "doTestWithWhenSurrounder")
            model("../../../idea/tests/testData/codeInsight/surroundWith/tryCatch", testMethodName = "doTestWithTryCatchSurrounder")
            model("../../../idea/tests/testData/codeInsight/surroundWith/tryCatchExpression", testMethodName = "doTestWithTryCatchExpressionSurrounder")
            model("../../../idea/tests/testData/codeInsight/surroundWith/tryCatchFinally", testMethodName = "doTestWithTryCatchFinallySurrounder")
            model("../../../idea/tests/testData/codeInsight/surroundWith/tryCatchFinallyExpression", testMethodName = "doTestWithTryCatchFinallyExpressionSurrounder")
            model("../../../idea/tests/testData/codeInsight/surroundWith/tryFinally", testMethodName = "doTestWithTryFinallySurrounder")
            model("../../../idea/tests/testData/codeInsight/surroundWith/tryFinallyExpression", testMethodName = "doTestWithTryFinallyExpressionSurrounder")
            model("../../../idea/tests/testData/codeInsight/surroundWith/functionLiteral", testMethodName = "doTestWithFunctionLiteralSurrounder")
            model("../../../idea/tests/testData/codeInsight/surroundWith/withIfExpression", testMethodName = "doTestWithSurroundWithIfExpression")
            model("../../../idea/tests/testData/codeInsight/surroundWith/withIfElseExpression", testMethodName = "doTestWithSurroundWithIfElseExpression")
            model("../../../idea/tests/testData/codeInsight/surroundWith/while", testMethodName = "doTestWithWhileSurrounder")
            model("../../../idea/tests/testData/codeInsight/surroundWith/doWhile", testMethodName = "doTestWithDoWhileSurrounder")
            model("../../../idea/tests/testData/codeInsight/surroundWith/for", testMethodName = "doTestWithForSurrounder")
        }
        testClass<AbstractKotlinFirBreadcrumbsTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/codeInsight/breadcrumbs", pattern = KT_OR_KTS)
        }
        testClass<AbstractKotlinFirPairMatcherTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/codeInsight/pairMatcher")
        }
        testClass<AbstractKotlinFirUnwrapRemoveTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/codeInsight/unwrapAndRemove/removeExpression", testMethodName = "doTestExpressionRemover")
            model("../../../idea/tests/testData/codeInsight/unwrapAndRemove/unwrapThen", testMethodName = "doTestThenUnwrapper")
            model("../../../idea/tests/testData/codeInsight/unwrapAndRemove/unwrapElse", testMethodName = "doTestElseUnwrapper")
            model("../../../idea/tests/testData/codeInsight/unwrapAndRemove/removeElse", testMethodName = "doTestElseRemover")
            model("../../../idea/tests/testData/codeInsight/unwrapAndRemove/unwrapLoop", testMethodName = "doTestLoopUnwrapper")
            model("../../../idea/tests/testData/codeInsight/unwrapAndRemove/unwrapTry", testMethodName = "doTestTryUnwrapper")
            model("../../../idea/tests/testData/codeInsight/unwrapAndRemove/unwrapCatch", testMethodName = "doTestCatchUnwrapper")
            model("../../../idea/tests/testData/codeInsight/unwrapAndRemove/removeCatch", testMethodName = "doTestCatchRemover")
            model("../../../idea/tests/testData/codeInsight/unwrapAndRemove/unwrapFinally", testMethodName = "doTestFinallyUnwrapper")
            model("../../../idea/tests/testData/codeInsight/unwrapAndRemove/removeFinally", testMethodName = "doTestFinallyRemover")
            model("../../../idea/tests/testData/codeInsight/unwrapAndRemove/unwrapLambda", testMethodName = "doTestLambdaUnwrapper")
            model("../../../idea/tests/testData/codeInsight/unwrapAndRemove/unwrapFunctionParameter", testMethodName = "doTestFunctionParameterUnwrapper")
        }

        testClass<AbstractFirSlicerTreeTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/slicer", excludedDirectories = listOf("mpp"))
        }

        testClass<AbstractFirSlicerLeafGroupingTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/slicer/inflow", flatten = true)
        }

        testClass<AbstractFirSlicerNullnessGroupingTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/slicer/inflow", flatten = true)
        }

        testClass<AbstractFirSlicerMultiplatformTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/slicer/mpp", isRecursive = false, pattern = DIRECTORY)
        }

        testClass<AbstractK2ExpressionTypeTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/codeInsight/expressionType", pattern = KT or TEST)
        }

        testClass<AbstractKotlinFirMoveStatementTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/codeInsight/moveUpDown/classBodyDeclarations", pattern = KT_OR_KTS, testMethodName = "doTestClassBodyDeclaration")
            model("../../../idea/tests/testData/codeInsight/moveUpDown/closingBraces", testMethodName = "doTestExpression")
            model("../../../idea/tests/testData/codeInsight/moveUpDown/expressions", pattern = KT_OR_KTS, testMethodName = "doTestExpression")
            model("../../../idea/tests/testData/codeInsight/moveUpDown/line", testMethodName = "doTestLine")
            model("../../../idea/tests/testData/codeInsight/moveUpDown/parametersAndArguments", testMethodName = "doTestExpression")
            model("../../../idea/tests/testData/codeInsight/moveUpDown/trailingComma", testMethodName = "doTestExpressionWithTrailingComma")
        }

        testClass<AbstractFirMoveLeftRightTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/codeInsight/moveLeftRight")
        }

        val inlayHintsFileRegexp = forRegex("^([^_]\\w+)\\.kt$")
        testClass<AbstractKtReferenceTypeHintsProviderTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/codeInsight/hints/types", pattern = inlayHintsFileRegexp)
        }
        testClass<AbstractKtLambdasHintsProviderTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/codeInsight/hints/lambda")
        }
        testClass<AbstractKtValuesHintsProviderTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/codeInsight/hints/values")
        }
        testClass<AbstractKtParameterHintsProviderTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/codeInsight/hints/arguments", pattern = inlayHintsFileRegexp)
        }
        testClass<AbstractKtCallChainHintsProviderTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/codeInsight/hints/chainCall", pattern = inlayHintsFileRegexp)
        }
        testClass<AbstractKtDefaultParameterInlayHintsProviderTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/codeInsight/hints/defaultParameters", pattern = inlayHintsFileRegexp)
        }

        testClass<AbstractKtBundledCompilerPluginModalityHintProviderTest>(junit5 = Junit5Suite()) {
            model("hints/compilerPlugins/modality", pattern = inlayHintsFileRegexp)
        }

        testClass<AbstractKtThirdPartyCompilerPluginModalityHintProviderTest>(junit5 = Junit5Suite()) {
            model("hints/compilerPlugins/modality", pattern = inlayHintsFileRegexp)
        }

        testClass<AbstractKtBundledCompilerDeclarationsHintProviderTest>(junit5 = Junit5Suite()) {
            model("hints/compilerPlugins/declarations/serialization", pattern = inlayHintsFileRegexp)
        }

        testClass<AbstractKtThirdPartyCompilerDeclarationsHintProviderTest>(junit5 = Junit5Suite()) {
            model("hints/compilerPlugins/declarations/serialization", pattern = inlayHintsFileRegexp)
        }

        testClass<AbstractCompilerPluginDeclarationHighlighterTest>(junit5 = Junit5Suite()) {
            model("hints/compilerPlugins/highlighger", pattern = inlayHintsFileRegexp)
        }

        testClass<AbstractKtBundledCompilerSupertypesHintProviderTest>(junit5 = Junit5Suite()) {
            model("hints/compilerPlugins/supertypes", pattern = inlayHintsFileRegexp)
        }

        testClass<AbstractKtThirdPartyCompilerSupertypesHintProviderTest>(junit5 = Junit5Suite()) {
            model("hints/compilerPlugins/supertypes", pattern = inlayHintsFileRegexp)
        }

        testClass<AbstractKotlinCodeVisionProviderTest>(generatedClassName = "org.jetbrains.kotlin.idea.k2.codeInsight.codeVision.KotlinCodeVisionProviderTestGenerated", junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/codeInsight/codeVision")
        }

        testClass<AbstractFirRenderingKDocTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/codeInsight/renderingKDoc")
        }

        testClass<AbstractFirHierarchyTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/hierarchy/calls/callers", pattern = DIRECTORY, isRecursive = false, testMethodName = "doCallerHierarchyTest")
            model("../../../idea/tests/testData/hierarchy/calls/callersJava", pattern = DIRECTORY, isRecursive = false, testMethodName = "doCallerJavaHierarchyTest")
            model("../../../idea/tests/testData/hierarchy/calls/calleesJava", pattern = DIRECTORY, isRecursive = false, testMethodName = "doCalleeJavaHierarchyTest")
            model("../../../idea/tests/testData/hierarchy/calls/callees", pattern = DIRECTORY, isRecursive = false, testMethodName = "doCalleeHierarchyTest")
            model("../../../idea/tests/testData/hierarchy/class/type", pattern = DIRECTORY, isRecursive = false, testMethodName = "doTypeClassHierarchyTest")
            model("../../../idea/tests/testData/hierarchy/class/super", pattern = DIRECTORY, isRecursive = false, testMethodName = "doSuperClassHierarchyTest")
            model("../../../idea/tests/testData/hierarchy/class/sub", pattern = DIRECTORY, isRecursive = false, testMethodName = "doSubClassHierarchyTest")
            model("../../../idea/tests/testData/hierarchy/overrides", pattern = DIRECTORY, isRecursive = false, testMethodName = "doOverrideHierarchyTest")
        }


        testClass<AbstractFirHierarchyWithLibTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/hierarchy/withLib", pattern = DIRECTORY, isRecursive = false)
        }

        testClass<AbstractHierarchyMultiplatformTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/hierarchy/kmp/type", testMethodName = "doSubClassHierarchyTest")
            model("../../../idea/tests/testData/hierarchy/kmp/superType", testMethodName = "doSuperClassHierarchyTest")
            model("../../../idea/tests/testData/hierarchy/kmp/method", testMethodName = "doMethodHierarchyTest")
        }

        testClass<AbstractFirGenerateHashCodeAndEqualsActionTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/codeInsight/generate/equalsWithHashCode")
        }

        testClass<AbstractFirGenerateToStringActionTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/codeInsight/generate/toString")
        }

        testClass<AbstractFirGenerateSecondaryConstructorActionTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/codeInsight/generate/secondaryConstructors")
        }

        testClass<AbstractFirGenerateTestSupportMethodActionTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/codeInsight/generate/testFrameworkSupport")
        }

        testClass<AbstractKotlinFirJoinLinesTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/joinLines")
        }
        testClass<AbstractK2InsertImportOnPasteTest>(junit5 = Junit5Suite()) {
            model(
                "../../../idea/tests/testData/copyPaste/imports",
                pattern = KT_WITHOUT_DOTS,
                testMethodName = "doTestCopy",
                testClassName = "Copy",
                isRecursive = true,
            )
            model(
                "../../../idea/tests/testData/copyPaste/imports",
                pattern = KT_WITHOUT_DOTS,
                testMethodName = "doTestCut",
                testClassName = "Cut",
                isRecursive = true,
            )
        }
        testClass<AbstractK2PlainTextImportsCopyPastePostProcessorTest>(junit5 = Junit5Suite()) {
            model("copyPaste/plainTextImports", pattern = TEST)
        }

        testClass<AbstractJavaAgainstKotlinSourceCheckerTest>(generatedClassName = "org.jetbrains.kotlin.idea.k2.K2JavaAgainstKotlinSourceCheckerTestGenerated", junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/kotlinAndJavaChecker/javaAgainstKotlin")
            model("../../../idea/tests/testData/kotlinAndJavaChecker/javaWithKotlin")
        }

        testClass<AbstractScriptGotoDeclarationMultifileTest>(generatedClassName = "org.jetbrains.kotlin.idea.k2.navigation.K2MainKtsGotoDeclarationTestGenerated", junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/mainKts/navigation/gotoDeclaration", pattern = TEST)
        }
    }
}
