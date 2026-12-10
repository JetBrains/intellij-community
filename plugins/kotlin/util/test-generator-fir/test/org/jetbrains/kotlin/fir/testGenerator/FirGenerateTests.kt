// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.fir.testGenerator

import org.jetbrains.fir.uast.test.AbstractFirLegacyUastDeclarationTest
import org.jetbrains.fir.uast.test.AbstractFirLegacyUastIdentifiersTest
import org.jetbrains.fir.uast.test.AbstractFirLegacyUastResolveEverythingTest
import org.jetbrains.fir.uast.test.AbstractFirLegacyUastTypesTest
import org.jetbrains.fir.uast.test.AbstractFirLegacyUastValuesTest
import org.jetbrains.fir.uast.test.AbstractFirUastDeclarationTest
import org.jetbrains.fir.uast.test.AbstractFirUastTypesTest
import org.jetbrains.fir.uast.test.AbstractFirUastValuesTest
import org.jetbrains.kotlin.fir.testGenerator.codeinsight.generateK2CodeInsightTests
import org.jetbrains.kotlin.fir.testGenerator.gradle.generateK2GradleTests
import org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.AbstractIdeKotlinAnnotationsResolverTest
import org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.dependents.AbstractModuleDependentsTest
import org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.file.structure.AbstractDeclarationModificationServiceCallExpressionCalleeResilienceTest
import org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.file.structure.AbstractDeclarationModificationServiceDotQualifiedExpressionReceiverResilienceTest
import org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.file.structure.AbstractDeclarationModificationServiceDotQualifiedExpressionSelectorResilienceTest
import org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.file.structure.AbstractDeclarationModificationServicePropertyDeclarationInitializerResilienceTest
import org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.inheritors.AbstractDirectInheritorsProviderTest
import org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.inheritors.AbstractSealedInheritorsProviderTest
import org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.projectStructure.scopes.AbstractResolutionScopeStructureTest
import org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.sessions.AbstractGlobalSessionInvalidationTest
import org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.sessions.AbstractLocalSessionInvalidationTest
import org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.trackers.AbstractProjectWideSourceKotlinModificationTrackerTest
import org.jetbrains.kotlin.idea.base.fir.projectStructure.scope.AbstractCombinedSourceAndClassRootsScopeContainsTest
import org.jetbrains.kotlin.idea.base.fir.projectStructure.scope.AbstractCombinedSourceAndClassRootsScopeStructureTest
import org.jetbrains.kotlin.idea.coverage.AbstractKotlinCoverageOutputFilesTest
import org.jetbrains.kotlin.idea.fir.AbstractK2JsBasicCompletionLegacyStdlibTest
import org.jetbrains.kotlin.idea.fir.actions.AbstractK2AddImportActionTest
import org.jetbrains.kotlin.idea.fir.actions.AbstractK2BytecodeToolWindowTest
import org.jetbrains.kotlin.idea.fir.codeInsight.AbstractK2ErrorDescriptorTest
import org.jetbrains.kotlin.idea.fir.codeInsight.AbstractK2MultiModuleLineMarkerTest
import org.jetbrains.kotlin.idea.fir.completion.AbstractFirDumbCompletionTest
import org.jetbrains.kotlin.idea.fir.completion.AbstractFirKeywordCompletionTest
import org.jetbrains.kotlin.idea.fir.completion.AbstractFirWithLibBasicCompletionTest
import org.jetbrains.kotlin.idea.fir.completion.AbstractFirWithMppStdlibCompletionTest
import org.jetbrains.kotlin.idea.fir.completion.AbstractHighLevelMultiFileJvmBasicCompletionTest
import org.jetbrains.kotlin.idea.fir.completion.AbstractHighLevelMultiFileSmartCompletionTest
import org.jetbrains.kotlin.idea.fir.completion.AbstractK2CompiledKotlinInJavaCompletionTest
import org.jetbrains.kotlin.idea.fir.completion.AbstractK2JvmBasicCompletionFullJdkTest
import org.jetbrains.kotlin.idea.fir.completion.AbstractK2JvmBasicCompletionStdlibDuplicationTest
import org.jetbrains.kotlin.idea.fir.completion.AbstractK2JvmBasicCompletionTest
import org.jetbrains.kotlin.idea.fir.completion.AbstractK2JvmBasicCompletionTestWithResolveExtension
import org.jetbrains.kotlin.idea.fir.completion.AbstractK2KotlinInJavaCompletionTest
import org.jetbrains.kotlin.idea.fir.completion.AbstractK2KotlinSourceInJavaWithMockLibCompletionTest
import org.jetbrains.kotlin.idea.fir.completion.AbstractK2LiveTemplateCompletionTest
import org.jetbrains.kotlin.idea.fir.completion.AbstractK2MultiPlatformCompletionTest
import org.jetbrains.kotlin.idea.fir.completion.AbstractK2SmartCompletionTest
import org.jetbrains.kotlin.idea.fir.completion.AbstractK2TypeCodeFragmentCompletionTest
import org.jetbrains.kotlin.idea.fir.completion.kmpBasic.AbstractKotlinKmpCompletionTest
import org.jetbrains.kotlin.idea.fir.completion.test.handlers.AbstractFirKeywordCompletionHandlerTest
import org.jetbrains.kotlin.idea.fir.completion.test.handlers.AbstractHighLevelBasicCompletionHandlerTest
import org.jetbrains.kotlin.idea.fir.completion.test.handlers.AbstractHighLevelJavaCompletionHandlerTest
import org.jetbrains.kotlin.idea.fir.completion.test.handlers.AbstractHighLevelSmartCompletionHandlerTest
import org.jetbrains.kotlin.idea.fir.completion.test.handlers.AbstractK2CompletionCharFilterTest
import org.jetbrains.kotlin.idea.fir.completion.test.handlers.AbstractK2CompletionIncrementalResolveTest
import org.jetbrains.kotlin.idea.fir.completion.wheigher.AbstractBasicCompletionWeigherTest
import org.jetbrains.kotlin.idea.fir.completion.wheigher.AbstractSmartCompletionWeigherTest
import org.jetbrains.kotlin.idea.fir.copyPaste.AbstractFirKotlinToKotlinMultiDollarStringsCopyPasteTest
import org.jetbrains.kotlin.idea.fir.copyPaste.AbstractFirLiteralKotlinToKotlinCopyPasteTest
import org.jetbrains.kotlin.idea.fir.copyPaste.AbstractFirLiteralTextToKotlinCopyPasteTest
import org.jetbrains.kotlin.idea.fir.documentation.AbstractFirQuickDocMultiplatformTest
import org.jetbrains.kotlin.idea.fir.documentation.AbstractFirQuickDocTest
import org.jetbrains.kotlin.idea.fir.editor.AbstractK2EnterHandlerTest
import org.jetbrains.kotlin.idea.fir.editor.commenter.AbstractK2KotlinCommenterTest
import org.jetbrains.kotlin.idea.fir.editor.editor.backspaceHandler.AbstractK2BackspaceHandlerTest
import org.jetbrains.kotlin.idea.fir.externalAnnotations.AbstractK2ExternalAnnotationTest
import org.jetbrains.kotlin.idea.fir.findUsages.AbstractFindUsagesFirTest
import org.jetbrains.kotlin.idea.fir.findUsages.AbstractFindUsagesMultiModuleFirTest
import org.jetbrains.kotlin.idea.fir.findUsages.AbstractFindUsagesWithDisableComponentSearchFirTest
import org.jetbrains.kotlin.idea.fir.findUsages.AbstractKotlinFindUsagesWithLibraryFirTest
import org.jetbrains.kotlin.idea.fir.findUsages.AbstractKotlinFindUsagesWithStdlibFirTest
import org.jetbrains.kotlin.idea.fir.findUsages.AbstractKotlinGroupUsagesBySimilarityFeaturesFirTest
import org.jetbrains.kotlin.idea.fir.findUsages.AbstractKotlinGroupUsagesBySimilarityFirTest
import org.jetbrains.kotlin.idea.fir.findUsages.AbstractKotlinScriptFindUsagesFirTest
import org.jetbrains.kotlin.idea.fir.folding.AbstractFirFoldingTest
import org.jetbrains.kotlin.idea.fir.formatter.AbstractK2FormatterTest
import org.jetbrains.kotlin.idea.fir.imports.AbstractK2AddImportAliasTest53
import org.jetbrains.kotlin.idea.fir.imports.AbstractK2AddImportTest
import org.jetbrains.kotlin.idea.fir.imports.AbstractK2AutoImportTest
import org.jetbrains.kotlin.idea.fir.imports.AbstractK2FilteringAutoImportTest
import org.jetbrains.kotlin.idea.fir.imports.AbstractK2JsOptimizeImportsTest
import org.jetbrains.kotlin.idea.fir.imports.AbstractK2JvmOptimizeImportsTest
import org.jetbrains.kotlin.idea.fir.kmp.AbstractK2KmpLightFixtureHighlightingTest
import org.jetbrains.kotlin.idea.fir.navigation.AbstractFirGotoDeclarationTest
import org.jetbrains.kotlin.idea.fir.navigation.AbstractFirGotoRelatedSymbolMultiModuleTest
import org.jetbrains.kotlin.idea.fir.navigation.AbstractFirGotoTest
import org.jetbrains.kotlin.idea.fir.navigation.AbstractFirGotoTypeDeclarationTest
import org.jetbrains.kotlin.idea.fir.navigation.AbstractFirMoveToNextMethodTest
import org.jetbrains.kotlin.idea.fir.navigation.AbstractFirNavigateJavaSourceToLibrarySourceTest
import org.jetbrains.kotlin.idea.fir.navigation.AbstractFirNavigateJavaSourceToLibraryTest
import org.jetbrains.kotlin.idea.fir.navigation.AbstractFirNavigateToDecompiledLibraryTest
import org.jetbrains.kotlin.idea.fir.navigation.AbstractFirNavigateToLibrarySourceTest
import org.jetbrains.kotlin.idea.fir.navigation.AbstractFirNavigateToLibrarySourceTestWithJS
import org.jetbrains.kotlin.idea.fir.parameterInfo.AbstractFirMultilineParameterInfoTest
import org.jetbrains.kotlin.idea.fir.parameterInfo.AbstractFirParameterInfoTest
import org.jetbrains.kotlin.idea.fir.projectView.AbstractK2ProjectViewTest
import org.jetbrains.kotlin.idea.fir.resolve.AbstractAdditionalKDocResolutionProviderTest
import org.jetbrains.kotlin.idea.fir.resolve.AbstractFirReferenceResolveInJavaTest
import org.jetbrains.kotlin.idea.fir.resolve.AbstractFirReferenceResolveTest
import org.jetbrains.kotlin.idea.fir.resolve.AbstractFirReferenceResolveWithCompiledLibTest
import org.jetbrains.kotlin.idea.fir.resolve.AbstractFirReferenceResolveWithCompilerPluginsInSourceTest
import org.jetbrains.kotlin.idea.fir.resolve.AbstractFirReferenceResolveWithCompilerPluginsWithCompiledLibTest
import org.jetbrains.kotlin.idea.fir.resolve.AbstractFirReferenceResolveWithCompilerPluginsWithCrossLibTest
import org.jetbrains.kotlin.idea.fir.resolve.AbstractFirReferenceResolveWithCompilerPluginsWithLibTest
import org.jetbrains.kotlin.idea.fir.resolve.AbstractFirReferenceResolveWithCrossLibTest
import org.jetbrains.kotlin.idea.fir.resolve.AbstractFirReferenceResolveWithLibTest
import org.jetbrains.kotlin.idea.fir.resolve.AbstractFirReferenceToCompiledKotlinResolveInJavaTest
import org.jetbrains.kotlin.idea.fir.resolve.AbstractK2MultiModuleHighlightingTest
import org.jetbrains.kotlin.idea.fir.resolve.AbstractK2ReferenceResolveWithResolveExtensionTest
import org.jetbrains.kotlin.idea.fir.resolve.AbstractReferenceResolveInLibrarySourcesFirTest
import org.jetbrains.kotlin.idea.fir.run.AbstractKotlinTestNavigationTest
import org.jetbrains.kotlin.idea.fir.search.AbstractHLImplementationSearcherTest
import org.jetbrains.kotlin.idea.fir.search.AbstractKotlinBuiltInsResolveScopeEnlargerTest
import org.jetbrains.kotlin.idea.fir.search.AbstractScopeEnlargerTest
import org.jetbrains.kotlin.idea.fir.shortenRefs.AbstractFirShortenRefsTest
import org.jetbrains.kotlin.idea.highlighter.AbstractUsageHighlightingTest
import org.jetbrains.kotlin.idea.k2.copyright.AbstractFirUpdateKotlinCopyrightTest
import org.jetbrains.kotlin.idea.k2.refactoring.rename.AbstractFirMultiModuleRenameTest
import org.jetbrains.kotlin.idea.k2.refactoring.rename.AbstractFirRenameTest
import org.jetbrains.kotlin.idea.k2.refactoring.rename.AbstractK2InplaceRenameConflictTest
import org.jetbrains.kotlin.idea.k2.refactoring.rename.AbstractFirRenameOnModPlanTest
import org.jetbrains.kotlin.idea.k2.refactoring.rename.AbstractK2InplaceRenameOnModPlanTest
import org.jetbrains.kotlin.idea.k2.refactoring.rename.AbstractK2ModPlanRenameTest
import org.jetbrains.kotlin.idea.k2.refactoring.rename.AbstractFirMultiModuleRenameOnModPlanTest
import org.jetbrains.kotlin.idea.k2.refactoring.rename.AbstractK2InplaceRenameConflictOnModPlanTest
import org.jetbrains.kotlin.idea.k2.resolve.AbstractLombokReferenceResolveWithCompilerPluginWithoutIdePluginTest
import org.jetbrains.kotlin.idea.maven.AbstractKotlinMavenInspectionTest
import org.jetbrains.kotlin.idea.maven.configuration.AbstractMavenConfigureProjectByChangingFileTest
import org.jetbrains.kotlin.idea.refactoring.rename.AbstractInplaceRenameTest
import org.jetbrains.kotlin.idea.test.kmp.KMPTestPlatform
import org.jetbrains.kotlin.j2k.k2.AbstractK2JavaToKotlinConverterMultiFileTest
import org.jetbrains.kotlin.j2k.k2.AbstractK2JavaToKotlinConverterPartialTest
import org.jetbrains.kotlin.j2k.k2.AbstractK2JavaToKotlinConverterSingleFileFullJDKTest
import org.jetbrains.kotlin.j2k.k2.AbstractK2JavaToKotlinConverterSingleFileTest
import org.jetbrains.kotlin.j2k.k2.AbstractK2JavaToKotlinCopyPasteConversionTest
import org.jetbrains.kotlin.j2k.k2.AbstractK2TextJavaToKotlinCopyPasteConversionTest
import org.jetbrains.kotlin.jps.build.generateKotlinJpsBuilderTests
import org.jetbrains.kotlin.parcelize.ide.test.AbstractParcelizeK2QuickFixTest
import org.jetbrains.kotlin.testGenerator.generator.TestGenerator
import org.jetbrains.kotlin.testGenerator.model.GroupCategory.CODE_INSIGHT
import org.jetbrains.kotlin.testGenerator.model.GroupCategory.COMPLETION
import org.jetbrains.kotlin.testGenerator.model.GroupCategory.FIND_USAGES
import org.jetbrains.kotlin.testGenerator.model.GroupCategory.HIGHLIGHTING
import org.jetbrains.kotlin.testGenerator.model.GroupCategory.J2K
import org.jetbrains.kotlin.testGenerator.model.GroupCategory.NAVIGATION
import org.jetbrains.kotlin.testGenerator.model.GroupCategory.QUICKFIXES
import org.jetbrains.kotlin.testGenerator.model.GroupCategory.RENAME_REFACTORING
import org.jetbrains.kotlin.testGenerator.model.Junit5Suite
import org.jetbrains.kotlin.testGenerator.model.MutableTSuite
import org.jetbrains.kotlin.testGenerator.model.Patterns
import org.jetbrains.kotlin.testGenerator.model.Patterns.DIRECTORY
import org.jetbrains.kotlin.testGenerator.model.Patterns.JAVA
import org.jetbrains.kotlin.testGenerator.model.Patterns.KT
import org.jetbrains.kotlin.testGenerator.model.Patterns.KT_OR_KTS
import org.jetbrains.kotlin.testGenerator.model.Patterns.KT_OR_KTS_WITHOUT_DOTS
import org.jetbrains.kotlin.testGenerator.model.Patterns.KT_WITHOUT_DOTS
import org.jetbrains.kotlin.testGenerator.model.Patterns.KT_WITHOUT_DOT_AND_FIR_PREFIX
import org.jetbrains.kotlin.testGenerator.model.Patterns.KT_WITHOUT_FIR_PREFIX
import org.jetbrains.kotlin.testGenerator.model.Patterns.TEST
import org.jetbrains.kotlin.testGenerator.model.TWorkspace
import org.jetbrains.kotlin.testGenerator.model.model
import org.jetbrains.kotlin.testGenerator.model.or
import org.jetbrains.kotlin.testGenerator.model.testClass
import org.jetbrains.kotlin.testGenerator.model.testGroup
import org.jetbrains.kotlin.testGenerator.model.workspace

fun main(@Suppress("UNUSED_PARAMETER", "unused") args: Array<String>) {
    generateK2Tests()
}

fun assembleK2Workspace(): TWorkspace = assembleWorkspace()

fun generateK2Tests(isUpToDateCheck: Boolean = false) {
    System.setProperty("java.awt.headless", "true")
    TestGenerator.write(assembleWorkspace(), isUpToDateCheck)
    generateKotlinJpsBuilderTests(isUpToDateCheck)
}

private fun assembleWorkspace(): TWorkspace = workspace() {
    generateK2CodeInsightTests()
    generateK2NavigationTests()
    generateK2DebuggerTests()
    generateK2DebuggerTestsWithCompilerPlugins()
    generateK2HighlighterTests()
    generateK2GradleBuildScriptHighlighterTests()
    generateK2RefactoringsTests()
    generateK2SearchTests()
    generateK2RefIndexTests()
    generateK2InjectionTests()
    generateProjectStructureTest()
    generateK2GradleTests()

    testGroup("base/fir/analysis-api-platform") {
        testClass<AbstractProjectWideSourceKotlinModificationTrackerTest>(junit5 = Junit5Suite()) {
            model("outOfBlockProjectWide", pattern = KT_WITHOUT_DOTS or JAVA)
        }

        testClass<AbstractLocalSessionInvalidationTest>(junit5 = Junit5Suite()) {
            model("sessionInvalidation", pattern = DIRECTORY, isRecursive = false)
        }

        testClass<AbstractGlobalSessionInvalidationTest>(junit5 = Junit5Suite()) {
            model("sessionInvalidation", pattern = DIRECTORY, isRecursive = false)
        }

        testClass<AbstractIdeKotlinAnnotationsResolverTest>(junit5 = Junit5Suite()) {
            model("annotationsResolver", pattern = KT_WITHOUT_DOTS)
        }

        testClass<AbstractModuleDependentsTest>(junit5 = Junit5Suite()) {
            model("moduleDependents", pattern = DIRECTORY, isRecursive = false)
        }

        testClass<AbstractDirectInheritorsProviderTest>(junit5 = Junit5Suite()) {
            model("directInheritors", pattern = DIRECTORY, isRecursive = false)
        }

        testClass<AbstractSealedInheritorsProviderTest>(junit5 = Junit5Suite()) {
            model("sealedInheritors", pattern = DIRECTORY, isRecursive = false)
        }

        testClass<AbstractResolutionScopeStructureTest>(junit5 = Junit5Suite()) {
            model("resolutionScopes", pattern = DIRECTORY, isRecursive = false)
        }

        testClass<AbstractDeclarationModificationServiceCallExpressionCalleeResilienceTest>(junit5 = Junit5Suite()) {
            model("declarationModificationPsiResilience/callExpression", pattern = KT_WITHOUT_DOTS)
        }

        testClass<AbstractDeclarationModificationServiceDotQualifiedExpressionReceiverResilienceTest>(junit5 = Junit5Suite()) {
            model("declarationModificationPsiResilience/dotQualifiedExpression", pattern = KT_WITHOUT_DOTS)
        }

        testClass<AbstractDeclarationModificationServiceDotQualifiedExpressionSelectorResilienceTest>(junit5 = Junit5Suite()) {
            model("declarationModificationPsiResilience/dotQualifiedExpression", pattern = KT_WITHOUT_DOTS)
        }

        testClass<AbstractDeclarationModificationServicePropertyDeclarationInitializerResilienceTest>(junit5 = Junit5Suite()) {
            model("declarationModificationPsiResilience/propertyDeclaration", pattern = KT_WITHOUT_DOTS)
        }
    }

    testGroup("base/fir/project-structure") {
        testClass<AbstractCombinedSourceAndClassRootsScopeStructureTest>(junit5 = Junit5Suite()) {
            model("combinedSourceAndClassRootsScope", pattern = DIRECTORY, isRecursive = false)
        }

        testClass<AbstractCombinedSourceAndClassRootsScopeContainsTest>(junit5 = Junit5Suite()) {
            model("combinedSourceAndClassRootsScope", pattern = DIRECTORY, isRecursive = false)
        }
    }

    testGroup("compiler-plugins/parcelize/tests/k2", testDataPath = "../testData", category = QUICKFIXES) {
        testClass<AbstractParcelizeK2QuickFixTest>(junit5 = Junit5Suite()) {
            model("quickfix", pattern = Patterns.forRegex("^([\\w\\-_]+)\\.kt$"))
        }
    }

    testGroup("lombok/tests", category = CODE_INSIGHT) {
        testClass<AbstractLombokReferenceResolveWithCompilerPluginWithoutIdePluginTest>(junit5 = Junit5Suite()) {
            model("resolve/referenceWithCompilerPluginsInSource", pattern = DIRECTORY, isRecursive = false)
        }
    }

    testGroup("fir/tests", testDataPath = "../../idea/tests/testData", category = CODE_INSIGHT) {
        testClass<AbstractKotlinTestNavigationTest>(junit5 = Junit5Suite()) {
            model("navigation/navigateToTestFromView", pattern = Patterns.forRegex("^([^.]+)\\.(kt|java)$"))
        }

        testClass<AbstractK2AddImportActionTest>(junit5 = Junit5Suite()) {
            model("idea/actions/kotlinAddImportAction", pattern = KT_WITHOUT_DOTS)
        }

        testClass<AbstractK2AddImportTest>(junit5 = Junit5Suite()) {
            model("addImport", pattern = KT_WITHOUT_DOTS)
        }

        testClass<AbstractK2AddImportAliasTest53>(junit5 = Junit5Suite()) {
            model("addImportAlias", pattern = KT_WITHOUT_DOTS)
        }

        testClass<AbstractFirReferenceResolveTest>(junit5 = Junit5Suite()) {
            model("resolve/references", pattern = KT_WITHOUT_DOTS)
        }

        testClass<AbstractFirReferenceResolveWithLibTest>(junit5 = Junit5Suite()) {
            model("resolve/referenceWithLib", pattern = DIRECTORY, isRecursive = false)
        }

        testClass<AbstractFirReferenceResolveWithCompiledLibTest>(junit5 = Junit5Suite()) {
            model("resolve/referenceWithLib", pattern = DIRECTORY, isRecursive = false)
        }

        testClass<AbstractFirReferenceResolveWithCrossLibTest>(junit5 = Junit5Suite()) {
            model("resolve/referenceWithLib", pattern = DIRECTORY, isRecursive = false)
        }

        testClass<AbstractFirReferenceResolveWithCompilerPluginsWithLibTest>(junit5 = Junit5Suite()) {
            model("resolve/referenceWithCompilerPluginsWithLib", pattern = DIRECTORY, isRecursive = false)
        }

        testClass<AbstractFirReferenceResolveWithCompilerPluginsWithCompiledLibTest>(junit5 = Junit5Suite()) {
            model("resolve/referenceWithCompilerPluginsWithLib", pattern = DIRECTORY, isRecursive = false)
        }

        testClass<AbstractFirReferenceResolveWithCompilerPluginsWithCrossLibTest>(junit5 = Junit5Suite()) {
            model("resolve/referenceWithCompilerPluginsWithLib", pattern = DIRECTORY, isRecursive = false)
        }

        testClass<AbstractFirReferenceResolveWithCompilerPluginsInSourceTest>(junit5 = Junit5Suite()) {
            model("resolve/referenceWithCompilerPluginsInSource", pattern = DIRECTORY, isRecursive = false)
        }

        testClass<AbstractReferenceResolveInLibrarySourcesFirTest>(junit5 = Junit5Suite()) {
            model("resolve/referenceInLib", isRecursive = false)
        }

        testClass<AbstractFirReferenceResolveInJavaTest>(junit5 = Junit5Suite()) {
            model("resolve/referenceInJava/binaryAndSource", pattern = JAVA)
            model("resolve/referenceInJava/sourceOnly", pattern = JAVA)
        }

        testClass<AbstractFirReferenceToCompiledKotlinResolveInJavaTest>(junit5 = Junit5Suite()) {
            model("resolve/referenceInJava/binaryAndSource", pattern = JAVA)
        }

        testClass<AbstractFirLiteralTextToKotlinCopyPasteTest>(junit5 = Junit5Suite()) {
            model("copyPaste/plainTextLiteral", pattern = Patterns.forRegex("""^([^.]+)\.txt$"""))
        }

        testClass<AbstractFirLiteralKotlinToKotlinCopyPasteTest>(junit5 = Junit5Suite()) {
            model("copyPaste/literal", pattern = Patterns.forRegex("""^([^.]+)\.kt$"""))
        }

        testClass<AbstractFirKotlinToKotlinMultiDollarStringsCopyPasteTest>(junit5 = Junit5Suite()) {
            model("copyPaste/multiDollar", pattern = Patterns.forRegex("""^([^.]+)\.kt$"""))
        }

        testClass<AbstractFirShortenRefsTest>(junit5 = Junit5Suite()) {
            model("shortenRefsFir", pattern = KT_WITHOUT_DOTS)
            model("shortenRefs/this", pattern = KT_WITHOUT_DOTS)
            model("shortenRefs/java", pattern = KT_WITHOUT_DOTS)
        }

        testClass<AbstractK2EnterHandlerTest>(junit5 = Junit5Suite()) {
            model(
                "editor/enterHandler",
                pattern = Patterns.forRegex("""^([^.]+)\.after\.kt.*$"""),
                testMethodName = "doNewlineTest",
                testClassName = "DirectSettings"
            )
            model(
                "editor/enterHandler",
                pattern = Patterns.forRegex("""^([^.]+)\.after\.inv\.kt.*$"""),
                testMethodName = "doNewlineTestWithInvert",
                testClassName = "InvertedSettings"
            )
        }

        testClass<AbstractK2BackspaceHandlerTest>(junit5 = Junit5Suite()) {
            model("editor/backspaceHandler")
        }

        testClass<AbstractK2KotlinCommenterTest>(junit5 = Junit5Suite()) {
            model("editor/commenter", pattern = KT_WITHOUT_DOTS)
        }

        testClass<AbstractK2FormatterTest>(junit5 = Junit5Suite()) {
            model("formatter", pattern = Patterns.forRegex("""^([^.]+)\.after\.kt.*$"""))
            model(
                "formatter/trailingComma",
                pattern = Patterns.forRegex("""^([^.]+)\.call\.after\.kt.*$"""),
                testMethodName = "doTestCallSite",
                testClassName = "FormatterCallSite"
            )
            model(
                "formatter",
                pattern = Patterns.forRegex("""^([^.]+)\.after\.inv\.kt.*$"""),
                testMethodName = "doTestInverted",
                testClassName = "FormatterInverted"
            )
            model(
                "formatter/trailingComma",
                pattern = Patterns.forRegex("""^([^.]+)\.call\.after\.inv\.kt.*$"""),
                testMethodName = "doTestInvertedCallSite",
                testClassName = "FormatterInvertedCallSite",
            )
        }

        run {
            fun MutableTSuite.parameterInfoModel() {
                model(
                    "parameterInfo", pattern = Patterns.forRegex("^([\\w\\-_]+)\\.(kt|java)$"), isRecursive = true,
                    excludedDirectories = listOf("withLib1/sharedLib", "withLib2/sharedLib", "withLib3/sharedLib", "withLib4/sharedLib")
                )
            }
            testClass<AbstractFirParameterInfoTest>(junit5 = Junit5Suite()) {
                parameterInfoModel()
            }
            testClass<AbstractFirMultilineParameterInfoTest>(junit5 = Junit5Suite()) {
                parameterInfoModel()
            }
        }


        testClass<AbstractK2AutoImportTest>(junit5 = Junit5Suite()) {
            model(
                "editor/autoImport", testClassName = "WithAutoImport",
                pattern = DIRECTORY, isRecursive = false
            )
        }

        testClass<AbstractK2FilteringAutoImportTest>(junit5 = Junit5Suite()) {
            model(
                "editor/autoImportExtension", testClassName = "WithAutoImport",
                pattern = DIRECTORY, isRecursive = false
            )
        }

        testClass<AbstractK2JvmOptimizeImportsTest>(junit5 = Junit5Suite()) {
            model("editor/optimizeImports/jvm", pattern = KT_WITHOUT_DOTS)
            model("editor/optimizeImports/common", pattern = KT_WITHOUT_DOTS)
        }

        testClass<AbstractK2JsOptimizeImportsTest>(junit5 = Junit5Suite()) {
            model("editor/optimizeImports/js", pattern = KT_WITHOUT_DOTS)
            model("editor/optimizeImports/common", pattern = KT_WITHOUT_DOTS)
        }

        testClass<AbstractK2BytecodeToolWindowTest>(junit5 = Junit5Suite()) {
            model("internal/toolWindow", isRecursive = false, pattern = DIRECTORY)
        }

        testClass<AbstractK2ExternalAnnotationTest>(junit5 = Junit5Suite()) {
            model("externalAnnotations", pattern = KT_WITHOUT_DOTS)
        }
    }

    testGroup("fir/tests", testDataPath = "../../idea/tests/testData", category = NAVIGATION) {
        testClass<AbstractFirGotoTypeDeclarationTest>(junit5 = Junit5Suite()) {
            model("navigation/gotoTypeDeclaration", pattern = TEST)
        }

        testClass<AbstractFirMoveToNextMethodTest>(junit5 = Junit5Suite()) {
            model("navigation/moveToNextMethod", pattern = TEST)
        }

        testClass<AbstractFirGotoTest>(junit5 = Junit5Suite()) {
            model("navigation/gotoClass", testMethodName = "doClassTest")
            model("navigation/gotoSymbol", testMethodName = "doSymbolTest")
        }

        testClass<AbstractFirGotoRelatedSymbolMultiModuleTest>(junit5 = Junit5Suite()) {
            model("navigation/relatedSymbols/multiModule", isRecursive = false, pattern = DIRECTORY)
        }


        testClass<AbstractFirGotoDeclarationTest>(junit5 = Junit5Suite()) {
            model("navigation/gotoDeclaration", pattern = TEST)
        }

        testClass<AbstractFirNavigateToLibrarySourceTest>(junit5 = Junit5Suite()) {
            model("decompiler/navigation/usercode")
        }

        testClass<AbstractFirNavigateJavaSourceToLibraryTest>(junit5 = Junit5Suite()) {
            model("decompiler/navigation/userJavaCode", pattern = Patterns.forRegex("^(.+)\\.java$"))
        }

        testClass<AbstractFirNavigateJavaSourceToLibrarySourceTest>(junit5 = Junit5Suite()) {
            model("navigation/javaSource", pattern = Patterns.forRegex("^(.+)\\.java$"))
        }

        testClass<AbstractFirNavigateToLibrarySourceTestWithJS>(junit5 = Junit5Suite()) {
            model("decompiler/navigation/usercode", testClassName = "UsercodeWithJSModule")
        }

        testClass<AbstractFirNavigateToDecompiledLibraryTest>(junit5 = Junit5Suite()) {
            model("decompiler/navigation/usercode")
        }
    }

    testGroup("fir/tests", testDataPath = "../../completion/testData", category = COMPLETION) {
        testClass<AbstractK2JvmBasicCompletionTest>(junit5 = Junit5Suite()) {
            model("basic/common", pattern = KT_WITHOUT_FIR_PREFIX)
            model("basic/java", pattern = KT_WITHOUT_FIR_PREFIX)
            model("basic/skipRangeTo", pattern = KT_WITHOUT_DOTS)
            model("../../idea-fir/testData/completion/basic/common", testClassName = "CommonFir")
        }

        testClass<AbstractK2TypeCodeFragmentCompletionTest>(junit5 = Junit5Suite()) {
            model("basic/typeFragments", pattern = KT_WITHOUT_FIR_PREFIX)
        }

        testClass<AbstractK2JvmBasicCompletionFullJdkTest>(junit5 = Junit5Suite()) {
            model("basic/fullJdk", pattern = KT_WITHOUT_FIR_PREFIX)
        }

        testClass<AbstractK2JvmBasicCompletionStdlibDuplicationTest>(junit5 = Junit5Suite()) {
            model(
                path = "basic/stdlibDuplication",
                pattern = KT_WITHOUT_FIR_PREFIX,
                isRecursive = false,
            )
        }

        testClass<AbstractKotlinKmpCompletionTest>(
            platforms = listOf(
                KMPTestPlatform.Js,
                KMPTestPlatform.NativeLinux,
                KMPTestPlatform.CommonNativeJvm,
            ),
            junit5 = Junit5Suite(),
        ) {
            model("basic/common", pattern = KT_WITHOUT_FIR_PREFIX)
        }

        testClass<AbstractK2JvmBasicCompletionTest>("org.jetbrains.kotlin.idea.fir.completion.K2KDocCompletionTestGenerated", junit5 = Junit5Suite()) {
            model("kdoc", pattern = KT_WITHOUT_FIR_PREFIX)
        }

        testClass<AbstractK2LiveTemplateCompletionTest>(junit5 = Junit5Suite()) {
            model("liveTemplates", pattern = KT_WITHOUT_FIR_PREFIX)
        }

        testClass<AbstractK2JsBasicCompletionLegacyStdlibTest>(junit5 = Junit5Suite()) {
            model("basic/common", pattern = KT_WITHOUT_FIR_PREFIX)
            model("../../idea-fir/testData/completion/basic/common", testClassName = "CommonFir")
        }

        testClass<AbstractHighLevelBasicCompletionHandlerTest>(junit5 = Junit5Suite()) {
            model("handlers/basic", pattern = KT_WITHOUT_DOT_AND_FIR_PREFIX)
            model("handlers/basic/enum", pattern = KT_WITHOUT_DOT_AND_FIR_PREFIX)
            model("handlers", pattern = KT_WITHOUT_DOT_AND_FIR_PREFIX, isRecursive = false)
        }

        testClass<AbstractHighLevelSmartCompletionHandlerTest>(junit5 = Junit5Suite()) {
            model("handlers/smart", pattern = KT_WITHOUT_FIR_PREFIX)
        }

        testClass<AbstractHighLevelJavaCompletionHandlerTest>(junit5 = Junit5Suite()) {
            model("handlers/injava", pattern = JAVA)
        }

        testClass<AbstractK2CompiledKotlinInJavaCompletionTest>(junit5 = Junit5Suite()) {
            model("inJavaWithMockLib", pattern = JAVA, isRecursive = false)
        }

        testClass<AbstractK2KotlinSourceInJavaWithMockLibCompletionTest>(junit5 = Junit5Suite()) {
            model("inJavaWithMockLib", pattern = JAVA, isRecursive = false)
        }

        testClass<AbstractK2KotlinSourceInJavaWithMockLibCompletionTest>(
            "org.jetbrains.kotlin.idea.fir.completion.K2KotlinSourceInJavaCompletionTestGenerated",
            junit5 = Junit5Suite(),
        ) {
            model("inJavaWithMockLib", pattern = JAVA, isRecursive = false)
        }

        testClass<AbstractK2KotlinInJavaCompletionTest>(junit5 = Junit5Suite()) {
            model("inJava", pattern = JAVA, isRecursive = true)
        }

        testClass<AbstractFirKeywordCompletionHandlerTest>(junit5 = Junit5Suite()) {
            model("handlers/keywords", pattern = KT_WITHOUT_DOT_AND_FIR_PREFIX)
        }

        testClass<AbstractFirDumbCompletionTest>(junit5 = Junit5Suite()) {
            model("dumb")
        }

        testClass<AbstractBasicCompletionWeigherTest>(junit5 = Junit5Suite()) {
            model("weighers/basic", pattern = KT_OR_KTS_WITHOUT_DOTS)
        }

        testClass<AbstractSmartCompletionWeigherTest>(junit5 = Junit5Suite()) {
            model("weighers/smart", pattern = KT_OR_KTS_WITHOUT_DOTS)
        }

        testClass<AbstractHighLevelMultiFileJvmBasicCompletionTest>(junit5 = Junit5Suite()) {
            model("basic/multifile", pattern = DIRECTORY, isRecursive = false)
        }

        testClass<AbstractHighLevelMultiFileSmartCompletionTest>(junit5 = Junit5Suite()) {
            model("smartMultiFile", pattern = DIRECTORY, isRecursive = false)
        }

        testClass<AbstractK2MultiPlatformCompletionTest>(junit5 = Junit5Suite()) {
            model("multiPlatform/actualDeclaration", isRecursive = false, pattern = DIRECTORY)
            model("multiPlatform/classDeclaration", isRecursive = false, pattern = DIRECTORY)
            model("multiPlatform/functionDeclaration", isRecursive = false, pattern = DIRECTORY)
        }

        testClass<AbstractK2CompletionCharFilterTest>(junit5 = Junit5Suite()) {
            model("handlers/charFilter", pattern = KT_WITHOUT_DOT_AND_FIR_PREFIX)
        }

        testClass<AbstractFirKeywordCompletionTest>(junit5 = Junit5Suite()) {
            model("keywords", isRecursive = false, pattern = KT_WITHOUT_FIR_PREFIX)
        }
        testClass<AbstractFirWithLibBasicCompletionTest>(junit5 = Junit5Suite()) {
            model("basic/withLib", isRecursive = false, pattern = KT_WITHOUT_FIR_PREFIX)
        }

        testClass<AbstractFirWithMppStdlibCompletionTest>(junit5 = Junit5Suite()) {
            model("basic/stdlibWithCommon", isRecursive = false, pattern = KT_WITHOUT_FIR_PREFIX)
        }

        testClass<AbstractK2SmartCompletionTest>(junit5 = Junit5Suite()) {
            model("smart", pattern = KT_WITHOUT_FIR_PREFIX)
        }

        // Smart completion does not work in K2, see KTIJ-26166
        testClass<AbstractK2CompletionIncrementalResolveTest>(junit5 = Junit5Suite()) {
            model("incrementalResolve", excludedDirectories = listOf("smart"))
        }
    }

    testGroup("fir/tests", category = HIGHLIGHTING, testDataPath = "../../code-insight/testData") {
        testClass<AbstractK2MultiModuleLineMarkerTest>(junit5 = Junit5Suite()) {
            model("linemarkers", isRecursive = false, pattern = DIRECTORY)
        }
    }

    testGroup("fir/tests", testDataPath = "../../idea/tests/testData", category = CODE_INSIGHT) {
        testClass<AbstractK2ProjectViewTest>(junit5 = Junit5Suite()) {
            model("projectView", pattern = TEST)
        }

        testClass<AbstractFirFoldingTest>(junit5 = Junit5Suite()) {
            model("folding/noCollapse")
            model("folding/checkCollapse", testMethodName = "doSettingsFoldingTest")
        }

        testClass<AbstractUsageHighlightingTest>(generatedClassName = "org.jetbrains.kotlin.idea.fir.highlighter.UsageHighlightingTestGenerated", junit5 = Junit5Suite()) {
            model("usageHighlighter")
        }
    }

    testGroup("refactorings/rename.k2", category = RENAME_REFACTORING) {
        testClass<AbstractFirRenameTest>(junit5 = Junit5Suite()) {
            model("rename", pattern = TEST, flatten = true)
        }
        testClass<AbstractFirRenameOnModPlanTest>(junit5 = Junit5Suite()) {
            model("rename", pattern = TEST, flatten = true)
        }
        testClass<AbstractInplaceRenameTest>(
            generatedClassName = "org.jetbrains.kotlin.idea.k2.refactoring.rename.K2InplaceRenameTestGenerated",
            junit5 = Junit5Suite(),
        ) {
            model("rename/inplace", pattern = Patterns.KT_OR_JAVA, flatten = true)
        }
        testClass<AbstractK2InplaceRenameOnModPlanTest>(junit5 = Junit5Suite()) {
            model("rename/inplace", pattern = Patterns.KT_OR_JAVA, flatten = true)
        }
        testClass<AbstractK2InplaceRenameConflictTest>(junit5 = Junit5Suite()) {
            model("rename/companionConflicts", pattern = Patterns.KT_OR_JAVA, flatten = true)
        }
        testClass<AbstractK2InplaceRenameConflictOnModPlanTest>(junit5 = Junit5Suite()) {
            model("rename/companionConflicts", pattern = Patterns.KT_OR_JAVA, flatten = true)
        }
        testClass<AbstractFirMultiModuleRenameTest>(junit5 = Junit5Suite()) {
            model("renameMultiModule", pattern = TEST, flatten = true)
        }
        testClass<AbstractFirMultiModuleRenameOnModPlanTest>(junit5 = Junit5Suite()) {
            model("renameMultiModule", pattern = TEST, flatten = true)
        }
        testClass<AbstractK2ModPlanRenameTest>(junit5 = Junit5Suite()) {
            model("headlessRename")
        }
    }

    testGroup("coverage/tests") {
        testClass<AbstractKotlinCoverageOutputFilesTest>(junit5 = Junit5Suite()) {
            model("outputFiles")
        }
    }

    testGroup("maven/tests") {
        testClass<AbstractMavenConfigureProjectByChangingFileTest> {
            model("configurator/jvm", pattern = DIRECTORY, isRecursive = false, testMethodName = "doTestWithMaven")
        }

        testClass<AbstractKotlinMavenInspectionTest>(
            junit5 = Junit5Suite(
                constructorParams = "mavenVersion: String, modelVersion: String",
                superConstructorArgs = "mavenVersion, modelVersion",
                classAnnotations = listOf("ParameterizedClass", "ArgumentsSource(MavenVersionArguments::class)"),
                imports = listOf(
                    "com.intellij.maven.testFramework.fixtures.MavenVersionArguments",
                    "org.junit.jupiter.params.ParameterizedClass",
                    "org.junit.jupiter.params.provider.ArgumentsSource",
                ),
            ),
        ) {
            model("maven-inspections", pattern = Patterns.forRegex("^([\\w\\-]+).xml$"), isRecursive = false)
        }
    }

    testGroup("fir/tests", testDataPath = "../../idea/tests/testData/findUsages", category = FIND_USAGES) {
        testClass<AbstractFindUsagesFirTest>(junit5 = Junit5Suite()) {
            model("kotlin", pattern = Patterns.forRegex("""^(.+)\.0\.(kt|kts)$"""))
            model("java", pattern = Patterns.forRegex("""^(.+)\.0\.java$"""))
            model("propertyFiles", pattern = Patterns.forRegex("""^(.+)\.0\.properties$"""))
        }

        testClass<AbstractFindUsagesFirTest>(
            platforms = listOf(
                KMPTestPlatform.Js,
                KMPTestPlatform.NativeLinux,
                //KMPTestPlatform.CommonNativeJvm, TODO should be enabled after KTIJ-29715 is fixed
            ),
            generatedPackagePostfix = "kmpFindUsages",
            junit5 = Junit5Suite(),
        ) {
            model("kotlin", pattern = Patterns.forRegex("""^(.+)\.0\.(kt|kts)$"""))
        }

        testClass<AbstractFindUsagesWithDisableComponentSearchFirTest>(junit5 = Junit5Suite()) {
            model("kotlin/conventions/components", pattern = Patterns.forRegex("""^(.+)\.0\.(kt|kts)$"""))
        }

        testClass<AbstractKotlinFindUsagesWithLibraryFirTest>(junit5 = Junit5Suite()) {
            model("libraryUsages", pattern = Patterns.forRegex("""^(.+)\.0\.(kt|java)$"""))
        }

        testClass<AbstractKotlinFindUsagesWithStdlibFirTest>(junit5 = Junit5Suite()) {
            model("stdlibUsages", pattern = Patterns.forRegex("""^(.+)\.0\.kt$"""))
        }

        testClass<AbstractKotlinGroupUsagesBySimilarityFirTest>(junit5 = Junit5Suite()) {
            model("similarity/grouping", pattern = KT)
        }

        testClass<AbstractKotlinGroupUsagesBySimilarityFeaturesFirTest>(junit5 = Junit5Suite()) {
            model("similarity/features", pattern = KT)
        }

        testClass<AbstractKotlinScriptFindUsagesFirTest>(junit5 = Junit5Suite()) {
            model("kotlinScript", pattern = Patterns.forRegex("""^(.+)\.0\.kts$"""))
        }

        testClass<AbstractFindUsagesMultiModuleFirTest>(junit5 = Junit5Suite()) {
            model("../multiModuleFindUsages", isRecursive = false, pattern = DIRECTORY)
        }
    }

    testGroup("fir/tests", category = CODE_INSIGHT) {
        testClass<AbstractK2ErrorDescriptorTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/editor/errorDescription", pattern = Patterns.forRegex("""^([^_]+)\.(kt|java)$"""))
        }

        testClass<AbstractFirQuickDocTest>(junit5 = Junit5Suite()) {
            model(
                "../../../idea/tests/testData/editor/quickDoc",
                pattern = Patterns.forRegex("""^([^_]+)\.(kt|java)$"""),
                isRecursive = false
            )
            model(
                "../../../idea/tests/testData/editor/quickDoc/misc",
                pattern = Patterns.forRegex("""^([^_]+)\.(kt|java)$"""),
                isRecursive = true,
                excludedDirectories = listOf("dependencies")
            )
        }
        testClass<AbstractFirQuickDocMultiplatformTest>(junit5 = Junit5Suite()) {
            model("../../../idea/tests/testData/editor/quickDoc/multiplatform", pattern = Patterns.forRegex("""^([^_]+)\.(kt|java)$"""))
        }
    }

    testGroup("fir/tests") {
        testClass<AbstractK2ReferenceResolveWithResolveExtensionTest>(junit5 = Junit5Suite()) {
            model("extensions/references", pattern = KT_WITHOUT_DOTS)
        }
        testClass<AbstractAdditionalKDocResolutionProviderTest>(junit5 = Junit5Suite()) {
            model("resolve/additionalKDocReference", pattern = KT_WITHOUT_DOTS)
        }
    }

    testGroup("fir/tests", category = HIGHLIGHTING) {
        testClass<AbstractHLImplementationSearcherTest>(junit5 = Junit5Suite()) {
            model("search/implementations", pattern = KT_WITHOUT_DOTS)
        }

        testClass<AbstractScopeEnlargerTest>(junit5 = Junit5Suite()) {
            model("search/scopeEnlarger", pattern = KT_WITHOUT_DOTS)
        }

        testClass<AbstractKotlinBuiltInsResolveScopeEnlargerTest>(junit5 = Junit5Suite()) {
            model("search/builtInsScopeEnlarger", pattern = KT_WITHOUT_DOTS)
        }

        testClass<AbstractK2MultiModuleHighlightingTest>(junit5 = Junit5Suite()) {
            model("resolve/anchors", isRecursive = false, pattern = Patterns.forRegex("^([^\\._]+)$"))
        }

        testClass<AbstractK2KmpLightFixtureHighlightingTest>(junit5 = Junit5Suite()) {
            model("kmp/highlighting", pattern = KT_WITHOUT_DOTS)
        }
    }

    testGroup("fir/tests", category = COMPLETION) {
        testClass<AbstractK2JvmBasicCompletionTestWithResolveExtension>(junit5 = Junit5Suite()) {
            model("extensions/completion", pattern = KT_WITHOUT_DOTS)
        }
    }

    testGroup("uast/uast-kotlin-fir/tests") {
        testClass<AbstractFirUastDeclarationTest>(junit5 = Junit5Suite()) {
            model("declaration", pattern = KT_OR_KTS)
        }

        testClass<AbstractFirUastTypesTest>(junit5 = Junit5Suite()) {
            model("type")
        }

        testClass<AbstractFirUastValuesTest>(junit5 = Junit5Suite()) {
            model("value")
        }
    }

    testGroup("uast/uast-kotlin-fir/tests", testDataPath = "../../uast-kotlin/tests/testData") {
        testClass<AbstractFirLegacyUastDeclarationTest>(junit5 = Junit5Suite()) {
            model("")
        }

        testClass<AbstractFirLegacyUastIdentifiersTest>(junit5 = Junit5Suite()) {
            model("")
        }

        testClass<AbstractFirLegacyUastResolveEverythingTest>(junit5 = Junit5Suite()) {
            model("")
        }

        testClass<AbstractFirLegacyUastTypesTest>(junit5 = Junit5Suite()) {
            model("")
        }

        testClass<AbstractFirLegacyUastValuesTest>(junit5 = Junit5Suite()) {
            model("")
        }
    }

    testGroup("copyright/fir-tests", testDataPath = "../../copyright/tests/testData", category = CODE_INSIGHT) {
        testClass<AbstractFirUpdateKotlinCopyrightTest>(junit5 = Junit5Suite()) {
            model("update", pattern = KT_OR_KTS)
        }
    }

    testGroup("j2k/k2/tests", testDataPath = "../../shared/tests/testData", category = J2K) {
        testClass<AbstractK2JavaToKotlinConverterSingleFileTest>(junit5 = Junit5Suite()) {
            model("newJ2k", pattern = Patterns.forRegex("""^([^.]+)\.java$"""))
        }

        testClass<AbstractK2JavaToKotlinConverterSingleFileFullJDKTest>(junit5 = Junit5Suite()) {
            model("fullJDK", pattern = Patterns.forRegex("""^([^.]+)\.java$"""))
        }

        testClass<AbstractK2JavaToKotlinConverterPartialTest>(junit5 = Junit5Suite()) {
            model("partialConverter", pattern = Patterns.forRegex("""^([^.]+)\.java$"""))
        }

        testClass<AbstractK2JavaToKotlinConverterMultiFileTest>(commonSuite = false, junit5 = Junit5Suite()) {
            model("multiFile", pattern = DIRECTORY, isRecursive = false)
        }

        testClass<AbstractK2JavaToKotlinCopyPasteConversionTest>(commonSuite = false, junit5 = Junit5Suite()) {
            model("copyPaste", pattern = Patterns.forRegex("""^([^.]+)\.java$"""))
        }

        testClass<AbstractK2TextJavaToKotlinCopyPasteConversionTest>(commonSuite = false, junit5 = Junit5Suite()) {
            model("copyPastePlainText", pattern = Patterns.forRegex("""^([^.]+)\.txt$"""))
        }
    }
}
