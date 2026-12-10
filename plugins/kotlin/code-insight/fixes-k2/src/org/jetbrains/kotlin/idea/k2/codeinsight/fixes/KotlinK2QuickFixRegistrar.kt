// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.fixes

import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KotlinQuickFixRegistrar
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KotlinQuickFixesList
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KtQuickFixesListBuilder
import org.jetbrains.kotlin.idea.codeinsights.impl.base.quickFix.AddDependencyQuickFixHelper
import org.jetbrains.kotlin.idea.codeinsights.impl.base.quickFix.ChangeVariableMutabilityFix
import org.jetbrains.kotlin.idea.core.overrideImplement.MemberNotImplementedQuickfixFactories
import org.jetbrains.kotlin.idea.inspections.RemoveAnnotationFix
import org.jetbrains.kotlin.idea.k2.codeinsight.fixes.imprt.ExpectedReferenceFoundPackageFixFactory
import org.jetbrains.kotlin.idea.k2.codeinsight.fixes.imprt.ImportQuickFixFactories
import org.jetbrains.kotlin.idea.k2.codeinsight.fixes.replaceWith.DeprecationFixFactory
import org.jetbrains.kotlin.idea.k2.codeinsight.fixes.replaceWith.ReplaceProtectedToPublishedApiCallFixFactory
import org.jetbrains.kotlin.idea.quickfix.AddFunctionBodyFix
import org.jetbrains.kotlin.idea.quickfix.AddIfElseBranchFix
import org.jetbrains.kotlin.idea.quickfix.AddModifierFix
import org.jetbrains.kotlin.idea.quickfix.AddModifierFixMpp
import org.jetbrains.kotlin.idea.quickfix.AddWhenElseBranchFix
import org.jetbrains.kotlin.idea.quickfix.RemoveExclExclCallFix
import org.jetbrains.kotlin.idea.quickfix.RemoveModifierFixBase
import org.jetbrains.kotlin.idea.quickfix.RemoveNullableFix
import org.jetbrains.kotlin.idea.quickfix.RemovePsiElementSimpleFix
import org.jetbrains.kotlin.idea.quickfix.RemoveRedundantSpreadOperatorFix
import org.jetbrains.kotlin.idea.quickfix.RemoveUseSiteTargetFix
import org.jetbrains.kotlin.idea.quickfix.RemoveUselessCastFix
import org.jetbrains.kotlin.idea.quickfix.RemoveUselessElvisFix
import org.jetbrains.kotlin.idea.quickfix.RemoveValVarFromParameterFix
import org.jetbrains.kotlin.idea.quickfix.RemoveWhenBranchFix
import org.jetbrains.kotlin.idea.quickfix.RemoveWrongOptInAnnotationTargetFix
import org.jetbrains.kotlin.idea.quickfix.ReplaceWithArrayCallInAnnotationFix
import org.jetbrains.kotlin.lexer.KtTokens.ACTUAL_KEYWORD
import org.jetbrains.kotlin.lexer.KtTokens.CONST_KEYWORD
import org.jetbrains.kotlin.lexer.KtTokens.FUN_KEYWORD
import org.jetbrains.kotlin.lexer.KtTokens.INLINE_KEYWORD
import org.jetbrains.kotlin.lexer.KtTokens.IN_KEYWORD
import org.jetbrains.kotlin.lexer.KtTokens.LATEINIT_KEYWORD
import org.jetbrains.kotlin.lexer.KtTokens.OPEN_KEYWORD
import org.jetbrains.kotlin.lexer.KtTokens.OPERATOR_KEYWORD
import org.jetbrains.kotlin.lexer.KtTokens.OUT_KEYWORD
import org.jetbrains.kotlin.lexer.KtTokens.OVERRIDE_KEYWORD
import org.jetbrains.kotlin.lexer.KtTokens.PRIVATE_KEYWORD

class KotlinK2QuickFixRegistrar : KotlinQuickFixRegistrar() {
    private val keywords = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerPsiQuickFixes(KaFirDiagnostic.RedundantModifier::class, RemoveModifierFixBase.removeRedundantModifier)
        registerPsiQuickFixes(KaFirDiagnostic.RedundantOpenInInterface::class, RemoveModifierFixBase.createRemoveModifierFromListOwnerPsiBasedFactory(OPEN_KEYWORD, true))
        registerPsiQuickFixes(KaFirDiagnostic.IncompatibleModifiers::class, RemoveModifierFixBase.removeNonRedundantModifier)
        registerPsiQuickFixes(KaFirDiagnostic.RepeatedModifier::class, RemoveModifierFixBase.removeNonRedundantModifier)
        registerPsiQuickFixes(KaFirDiagnostic.DeprecatedModifierPair::class, RemoveModifierFixBase.removeRedundantModifier)
        registerPsiQuickFixes(KaFirDiagnostic.TypeParametersInEnum::class, RemoveModifierFixBase.removeRedundantModifier)
        registerPsiQuickFixes(KaFirDiagnostic.NonAbstractFunctionWithNoBody::class, AddFunctionBodyFix, AddModifierFixMpp.addAbstractModifier)
        registerPsiQuickFixes(KaFirDiagnostic.ConflictingProjection::class, RemoveModifierFixBase.createRemoveProjectionFactory(false))
        registerPsiQuickFixes(KaFirDiagnostic.ProjectionInImmediateArgumentToSupertype::class, RemoveModifierFixBase.createRemoveProjectionFactory(false))
        registerPsiQuickFixes(KaFirDiagnostic.ProjectionOnNonClassTypeArgument::class, RemoveModifierFixBase.createRemoveModifierFromListOwnerPsiBasedFactory(IN_KEYWORD))
        registerPsiQuickFixes(KaFirDiagnostic.ProjectionOnNonClassTypeArgument::class, RemoveModifierFixBase.createRemoveModifierFromListOwnerPsiBasedFactory(OUT_KEYWORD))
        registerPsiQuickFixes(KaFirDiagnostic.RedundantProjection::class, RemoveModifierFixBase.createRemoveProjectionFactory(true))
        registerPsiQuickFixes(KaFirDiagnostic.VarianceOnTypeParameterNotAllowed::class, RemoveModifierFixBase.createRemoveVarianceFactory())
        registerPsiQuickFixes(KaFirDiagnostic.UnnecessaryLateinit::class, RemoveModifierFixBase.createRemoveModifierFromListOwnerPsiBasedFactory(LATEINIT_KEYWORD))
        registerPsiQuickFixes(KaFirDiagnostic.WrongModifierContainingDeclaration::class, RemoveModifierFixBase.removeNonRedundantModifier)
        registerPsiQuickFixes(KaFirDiagnostic.NothingToOverride::class, RemoveModifierFixBase.createRemoveModifierFromListOwnerPsiBasedFactory(OVERRIDE_KEYWORD))
        registerPsiQuickFixes(KaFirDiagnostic.NothingToInline::class, RemoveModifierFixBase.createRemoveModifierFromListOwnerPsiBasedFactory(INLINE_KEYWORD))
        registerPsiQuickFixes(KaFirDiagnostic.ConstValNotTopLevelOrObject::class, RemoveModifierFixBase.createRemoveModifierFromListOwnerPsiBasedFactory(CONST_KEYWORD))
        registerPsiQuickFixes(
            KaFirDiagnostic.PrivateConstInInterface::class,
            RemoveModifierFixBase.createRemoveModifierFromListOwnerPsiBasedFactory(PRIVATE_KEYWORD),
            RemoveModifierFixBase.createRemoveModifierFromListOwnerPsiBasedFactory(CONST_KEYWORD)
        )
        registerPsiQuickFixes(KaFirDiagnostic.FunInterfaceWrongCountOfAbstractMembers::class, RemoveModifierFixBase.createRemoveModifierFromListOwnerPsiBasedFactory(FUN_KEYWORD))
        registerPsiQuickFixes(KaFirDiagnostic.TypeCantBeUsedForConstVal::class, RemoveModifierFixBase.createRemoveModifierFromListOwnerPsiBasedFactory(CONST_KEYWORD))
        registerPsiQuickFixes(KaFirDiagnostic.InapplicableLateinitModifier::class, RemoveModifierFixBase.createRemoveModifierFromListOwnerPsiBasedFactory(LATEINIT_KEYWORD))
        registerPsiQuickFixes(
            KaFirDiagnostic.InapplicableOperatorModifier::class,
            RemoveModifierFixBase.createRemoveModifierFromListOwnerPsiBasedFactory(OPERATOR_KEYWORD),
            CompanionMemberFixFactories.inapplicableOperatorModifierFactory
        )

        registerPsiQuickFixes(
            KaFirDiagnostic.AbstractPropertyInNonAbstractClass::class,
            AddModifierFixMpp.addAbstractToContainingClass,
            RemoveModifierFixBase.removeAbstractModifier
        )
        registerPsiQuickFixes(
            KaFirDiagnostic.AbstractFunctionInNonAbstractClass::class,
            AddModifierFixMpp.addAbstractToContainingClass,
            RemoveModifierFixBase.removeAbstractModifier
        )
        registerPsiQuickFixes(
            KaFirDiagnostic.NonFinalMemberInFinalClass::class,
            AddModifierFixMpp.addOpenToContainingClass,
            RemoveModifierFixBase.removeOpenModifier
        )
        registerPsiQuickFixes(
            KaFirDiagnostic.NonFinalMemberInObject::class,
            RemoveModifierFixBase.removeOpenModifier
        )
        registerPsiQuickFixes(
            KaFirDiagnostic.ValueClassOpen::class,
            RemoveModifierFixBase.removeOpenModifier
        )
        registerPsiQuickFixes(
            KaFirDiagnostic.PrivateSetterForOpenProperty::class,
            AddModifierFixMpp.addFinalToProperty,
            RemoveModifierFixBase.removePrivateModifier
        )
        registerPsiQuickFixes(
            KaFirDiagnostic.PrivateSetterForAbstractProperty::class,
            RemoveModifierFixBase.removePrivateModifier
        )
        registerPsiQuickFixes(
            KaFirDiagnostic.NestedClassNotAllowed::class,
            AddModifierFixMpp.addInnerModifier
        )
        registerPsiQuickFixes(
            KaFirDiagnostic.WrongModifierTarget::class,
            RemoveModifierFixBase.removeNonRedundantModifier,
            ChangeVariableMutabilityFix.CONST_VAL_FACTORY
        )
        registerPsiQuickFixes(
            KaFirDiagnostic.AbstractMemberNotImplemented::class,
            AddModifierFixMpp.addAbstractModifier
        )
        registerPsiQuickFixes(
            KaFirDiagnostic.AbstractClassMemberNotImplemented::class,
            AddModifierFixMpp.addAbstractModifier
        )
        registerPsiQuickFixes(
            KaFirDiagnostic.VirtualMemberHidden::class,
            AddModifierFixMpp.addOverrideModifier
        )
        registerPsiQuickFixes(
            KaFirDiagnostic.NonDataClassJvmRecord::class,
            AddModifierFixMpp.addDataModifier
        )
        registerFactory(AddDataModifierFixFactory.addDataModifierFixFactory)
        registerPsiQuickFixes(
            KaFirDiagnostic.AbstractPropertyInPrimaryConstructorParameters::class,
            RemoveModifierFixBase.removeAbstractModifier
        )
        registerPsiQuickFixes(KaFirDiagnostic.ValOrVarOnLoopParameter::class, RemoveValVarFromParameterFix)
        registerPsiQuickFixes(KaFirDiagnostic.ValOrVarOnFunParameter::class, RemoveValVarFromParameterFix)
        registerPsiQuickFixes(KaFirDiagnostic.ValOrVarOnCatchParameter::class, RemoveValVarFromParameterFix)
        registerPsiQuickFixes(KaFirDiagnostic.ValOrVarOnSecondaryConstructorParameter::class, RemoveValVarFromParameterFix)
        registerPsiQuickFixes(KaFirDiagnostic.AbstractValueClassConstructorPropertyParameter::class, RemoveValVarFromParameterFix)
        registerPsiQuickFixes(KaFirDiagnostic.SealedValueClassConstructorPropertyParameter::class, RemoveValVarFromParameterFix)
        registerFactory(MakeSuperTypeOpenFixFactory.makeSuperTypeOpenFixFactory)
        registerFactory(MakeSuperTypeOpenFixFactory.makeUpperBoundOpenFixFactory)
        registerFactory(AddFunModifierFixFactory.addFunModifierFixFactory)
        registerFactory(AddSuspendModifierFixFactory.addSuspendModifierFixFactory)
        registerFactory(SpecifyOverrideExplicitlyFixFactory.specifyOverrideExplicitlyFixFactory)
        registerFactory(MakeOverriddenMemberOpenFixFactory.makeOverriddenMemberOpenFixFactory)
        registerFactory(ChangeToStarProjectionFixFactory.uncheckedCastFactory)
        registerFactory(ChangeToStarProjectionFixFactory.cannotCheckForErased)
        registerFactory(AddStarProjectionsFixFactory.addStarProjectionsFixFactory)
        registerFactory(AddTypeAnnotationToValueParameterFixFactory.addTypeAnnotationToValueParameterFixFactory)
        registerFactory(ChangeToFunctionInvocationFixFactory.changeToFunctionInvocationFixFactory)
        registerFactory(TypeOfAnnotationMemberFixFactory.typeOfAnnotationMemberFixFactory)
        registerFactory(TooLongCharLiteralToStringFixFactory.illegalEscapeFactory)
        registerFactory(TooLongCharLiteralToStringFixFactory.tooManyCharactersInCharacterLiteralFactory)
        registerFactory(ConvertCollectionLiteralToIntArrayOfFixFactory.convertCollectionLiteralToIntArrayOfErrorFixFactory)
        registerFactory(ConvertCollectionLiteralToIntArrayOfFixFactory.convertCollectionLiteralToIntArrayOfWarningFixFactory)
        registerFactory(AddReturnExpressionFixFactory.addReturnExpressionFixFactory)
        registerFactory(RemoveArgumentFixFactory.removeArgumentFixFactory)
        registerFactory(RemoveReturnLabelFixFactory.removeReturnLabelFixFactory)
        registerFactory(RemoveRedundantReturnFixFactory.removeRedundantReturnFixFactory)
        registerFactory(AddJvmInlineAnnotationFixFactory.addJvmInlineAnnotationFixFactory)
        registerFactory(AddInlineModifierToValueClassFixFactories.inlineValueClassWithoutExplicitInlineErrorFactory)
        registerFactory(AddInlineModifierToValueClassFixFactories.inlineValueClassWithoutExplicitInlineWarningFactory)
        registerFactory(RemoveRedundantJvmInlineAnnotationFixFactory.redundantJvmInline)
        registerFactory(RemoveNoConstructorFixFactory.removeNoConstructorFixFactory)
        registerFactory(ArgumentTypeMismatchFactory.addArrayOfTypeFixFactory)
        registerFactory(ArgumentTypeMismatchFactory.wrapWithArrayLiteralFixFactory)
        registerFactory(ConvertLateinitPropertyToNotNullDelegateFixFactory.convertLateinitPropertyToNotNullDelegateFixFactory)
        registerFactory(AddReifiedToTypeParameterOfFunctionFixFactory.addReifiedToTypeParameterOfFunctionFixFactory)
        registerFactory(ChangeObjectToClassFixFactory.changeObjectToClassFixFactory)
        registerFactory(RemoveDefaultParameterValueFixFactory.removeDefaultParameterValueFixFactory)
        registerFactory(AddIsToWhenConditionFixFactory.addIsToWhenConditionFixFactory)
        registerFactory(SmartCastImpossibleInIfThenFactory.smartcastImpossible)
        registerFactory(MissingConstructorKeywordFixFactory.missingConstructorFix)
        registerPsiQuickFixes(KaFirDiagnostic.InvalidIfAsExpression::class, AddIfElseBranchFix)
        registerFactory(RemoveSupertypeFixFactory.removeSupertypeFixFactory)
        registerFactory(RemoveSupertypeFixFactory.valueClassCannotExtendIdentityClassesFixFactory)
        registerFactory(AddTypedEqualsFixFactory.inefficientEqualsOverridingInValueClassFixFactory)
        registerFactory(IdentityOperationOnValueClassFixFactories.forbiddenIdentityEqualsFactory)
        registerFactory(IdentityOperationOnValueClassFixFactories.forbiddenIdentityEqualsWarningFactory)
        registerFactory(IdentityOperationOnValueClassFixFactories.deprecatedIdentityEqualsFactory)
        registerFactory(IdentityOperationOnValueClassFixFactories.implicitBoxingInIdentityEqualsFactory)
        registerFactory(IdentityOperationOnValueClassFixFactories.synchronizedBlockOnValueClassOrPrimitiveErrorFactory)
        registerFactory(IdentityOperationOnValueClassFixFactories.synchronizedBlockOnValueClassOrPrimitiveWarningFactory)
        registerFactory(IdentityOperationOnValueClassFixFactories.identitySensitiveOperationsWithValueTypeFactory)
        registerFactory(WillBecomeValueFixFactories.identityBasedMemberFactory)
        registerFactory(WillBecomeValueFixFactories.cannotExtendIdentityClassesFactory)
        registerFactory(NumberConversionFixFactory.numberConversionFixFactory)
        registerFactory(ChangeToUseSpreadOperatorFixFactory.changeToUseSpreadOperatorFixFactory)
        registerFactory(ReplacePrimitiveCastWithNumberConversionFixFactory.replaceIncompatibleNumberCastWithNumberConversionFixFactory)
        registerFactory(ReplacePrimitiveCastWithNumberConversionFixFactory.replaceRedundantNumberCastWithNumberConversionFixFactory)
        registerFactory(ChangeAccessorTypeFixFactory.wrongGetterReturnTypeFactory)
        registerFactory(ChangeAccessorTypeFixFactory.wrongSetterParameterTypeFactory)
        registerFactory(LiftAssignmentOutOfTryFixFactory.liftAssignmentOutOfTryFix)
        registerFactory(KaFirDiagnostic.UnresolvedLabel::class, CreateLabelFixFactories.unresolvedLabelFactory)
        registerFactory(KaFirDiagnostic.NotALoopLabel::class, CreateLabelFixFactories.notALoopLabelFactory)
        registerFactory(AddDefaultConstructorFixFactory.addDefaultConstructorFixFactory)
        registerFactory(MakeClassAnAnnotationClassFixFactory.makeClassAnAnnotationClassFixFactory)
        registerFactory(WrongLongSuffixFixFactory.changeToCorrectLongSuffix)
        registerFactory(ElseMisplacedInWhenFixFactory.moveWhenElseBranch)
        registerFactory(TypeVarianceConflictErrorFixFactory.removeTypeVariance)
        registerFactory(FinalUpperBoundFixFactory.removeFinalUpperBound)
        registerFactory(WrongAnnotationTargetWithUseSiteTargetFixFactory.moveReceiverAnnotation)
        registerFactory(IllegalEscapeFixFactory.convertToUnicodeEscape)
        registerFactory(IsEnumEntryFixFactory.factory)
        registerFactory(NoReturnInFunctionWithBlockBodyFixFactory.addReturnToLastExpression)
        registerFactory(InlineClassDeprecatedFixFactory.replaceWithValue)
        registerFactory(InlineClassDeprecatedFixFactory.replaceWithValueError)
        registerFactory(MisplacedTypeParameterConstraintsFixFactory.moveConstraintToWhereClause)
        registerFactory(RemoveFunctionBodyFixFactory.removeFunctionBody)
        registerFactory(RemoveFunctionBodyFixFactory.removeExpectedFunctionBody)
        registerFactory(SenselessNullInWhenFixFactory.removeCondition)
        registerFactory(SubclassCantCallCompanionProtectedNonStaticFixFactory.addJvmStaticAnnotation)
        registerFactory(AnonymousFunctionWithNameFixFactories.removeNameFromFunctionExpressionFixFactory)
        registerFactory(ExtensionPropertyWithBackingFieldFixFactories.convertToGetterFixFactory)
        registerFactory(OverrideDeprecationFixFactories.copyDeprecatedAnnotationFixFactory)
        registerFactory(TypeVarianceConflictErrorFixFactories.addUnsafeVarianceAnnotationFixFactory)
        registerFactory(ValReassignmentFixFactories.assignToPropertyFixFactory)
        registerFactory(CallFromPublicInlineFixFactories.nonPublicCallFromPublicInlineFixFactory)
        registerFactory(CallFromPublicInlineFixFactories.protectedCallFromPublicInlineErrorFixFactory)
        registerFactory(CallFromPublicInlineFixFactories.superCallFromPublicInlineFixFactory)
        registerFactory(ConfusingBranchConditionErrorFixFactories.wrapExpressionInParenthesesFixFactory)
        registerFactory(ModifierFormForNonBuiltInSuspendFixFactories.addEmptyArgumentListFixFactory)
        registerFactory(ModifierFormForNonBuiltInSuspendFixFactories.wrapWithParenthesesFixFactory)
        registerFactory(ModifierFormForNonBuiltInSuspendFixFactories.wrapFunWithParenthesesFixFactory)
        registerFactory(DeclarationCantBeInlinedFixFactories.fixFactory)
        registerFactory(WrongAnnotationTargetFixFactories.addAnnotationUseSiteTargetFixFactory)
        registerFactory(WrongAnnotationTargetFixFactories.addAnnotationUseSiteTargetForConstructorParameterFixFactory)
        registerFactory(WrongAnnotationTargetFixFactories.enableFutureAnnotationTargetModeFactory)
        registerFactory(FinalUpperBoundFixFactories.inlineTypeParameterFixFactory)
        registerFactory(PropertyInitializerInInterfaceFixFactories.convertPropertyInitializerToGetterFixFactory)
        registerFactory(AddGenericUpperBoundFixFactories.upperBoundViolatedFixFactory)
        registerFactory(AddGenericUpperBoundFixFactories.upperBoundViolatedBasedOnJavaAnnotationsFixFactory)
        registerFactory(DeprecatedTypeParameterSyntaxFixFactories.migrateTypeParameterListFixFactory)
        registerFactory(UnresolvedReferenceFixFactories.makeConstructorParameterPropertyFix)
        registerFactory(PositionedValueArgumentForJavaAnnotationFixFactories.replaceWithNamedArgumentsFixFactory)
        registerFactory(PositionedValueArgumentForJavaAnnotationFixFactories.replaceWithNamedArgumentsWarningFixFactory)
        registerFactory(RestrictedRetentionForExpressionAnnotationFactories.quickFixFactory)
        registerFactory(ModifierRequiredFixFactories.addInfixModifierFixFactory)
        registerFactory(ModifierRequiredFixFactories.addOperatorModifierFixFactory)
        registerFactory(AddSemicolonBeforeLambdaExpressionFixFactory.addSemicolonBeforeLambdaExpressionFixFactory)
        registerFactory(AbstractSuperCallFixFactories.errorFixFactory)
        registerFactory(JavaClassOnCompanionFixFactories.factory)
        registerFactory(ChangeTypeQuickFixFactories.implicitNothingReturnTypeFixFactory)
        registerFactory(ChangeTypeQuickFixFactories.implicitNothingPropertyTypeFixFactory)
        registerFactory(InapplicableJvmFieldFixFactories.removeAnnotationFixFactory)
        registerPsiQuickFixes(
            KaFirDiagnostic.OfOverloadsInBlockAndObject::class,
            CompanionMemberFixFactories.ofOverloadsInBlockAndObjectFactory
        )
        registerFactory(OverridingIgnorableWithMustUseFixFactories.addIgnorableReturnValueAnnotationFixFactory)
        registerFactory(RemoveUnnamedPropertyFixFactory.unnamedPropertyWithImplicitIgnorableTypeFixFactory)
        registerFactory(AddNewLineAfterAnnotationsFixFactory.addNewLineAfterAnnotationsFixFactory)
        registerFactory(ConstFixFactories.addConstModifierFixFactory)
        registerFactory(ReplaceArrayEqualityOpWithContentEqualsFixFactory.fixFactory)
    }

    private val addAbstract = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerPsiQuickFixes(KaFirDiagnostic.MustBeInitializedOrBeAbstract::class, AddModifierFixMpp.addAbstractModifier)
        registerPsiQuickFixes(KaFirDiagnostic.MustBeInitializedOrBeAbstractWarning::class, AddModifierFixMpp.addAbstractModifier)
        registerPsiQuickFixes(KaFirDiagnostic.MustBeInitializedOrFinalOrAbstract::class, AddModifierFixMpp.addAbstractModifier)
        registerPsiQuickFixes(KaFirDiagnostic.MustBeInitializedOrFinalOrAbstractWarning::class, AddModifierFixMpp.addAbstractModifier)
    }

    private val addFinal = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerPsiQuickFixes(KaFirDiagnostic.MustBeInitializedOrBeFinal::class, AddModifierFixMpp.addFinalToProperty)
        registerPsiQuickFixes(KaFirDiagnostic.MustBeInitializedOrBeFinalWarning::class, AddModifierFixMpp.addFinalToProperty)
        registerPsiQuickFixes(KaFirDiagnostic.MustBeInitializedOrFinalOrAbstract::class, AddModifierFixMpp.addFinalToProperty)
        registerPsiQuickFixes(KaFirDiagnostic.MustBeInitializedOrFinalOrAbstractWarning::class, AddModifierFixMpp.addFinalToProperty)
    }

    private val addInline = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(AddInlineModifierFixFactories.usageIsNotInlinableFactory)
        registerFactory(AddInlineModifierFixFactories.nonLocalReturnNotAllowed)
        registerFactory(AddInlineModifierFixFactories.inlineSuspendFunctionTypeUnsupported)
        registerFactory(MakeTypeParameterReifiedAndFunctionInlineFixFactory.cannotCheckForErasedFactory)
        registerFactory(AddInlineToFunctionFixFactories.illegalInlineParameterModifierFactory)
        registerPsiQuickFixes(KaFirDiagnostic.ReifiedTypeParameterNoInline::class, AddModifierFixMpp.addInlineToFunctionWithReified)
    }

    private val addValVarToConstructorParameter = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(AddValVarToConstructorParameterFixFactory.dataClassNotPropertyParameterFactory)
        registerFactory(AddValVarToConstructorParameterFixFactory.missingValOnAnnotationParameterFactory)
        registerFactory(AddValVarToConstructorParameterFixFactory.valueClassConstructorNotFinalReadOnlyParameterFactory)
    }

    private val changeToMutableCollection = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(ChangeToMutableCollectionFixFactories.noSetMethod)
    }

    private val changeToLabeledReturn = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(ChangeToLabeledReturnFixFactory.nullForNonnullType)
        registerFactory(ChangeToLabeledReturnFixFactory.returnNotAllowed)
        registerFactory(ChangeToLabeledReturnFixFactory.returnTypeMismatch)
    }

    private val conflictingDeclarations = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(ConflictingDeclarationsFactories.conflictingOverloads)
        registerFactory(ConflictingDeclarationsFactories.redeclaration)
        registerFactory(ConflictingDeclarationsFactories.classifierRedeclaration)
    }

    private val convertStringToCharLiteral = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(ConvertStringToCharLiteralFixFactory.argumentTypeMismatchFactory)
        registerFactory(ConvertStringToCharLiteralFixFactory.assignmentTypeMismatchFactory)
        registerFactory(ConvertStringToCharLiteralFixFactory.equalityNotApplicableFactory)
        registerFactory(ConvertStringToCharLiteralFixFactory.incompatibleTypesFactory)
        registerFactory(ConvertStringToCharLiteralFixFactory.initializerTypeMismatchFactory)
        registerFactory(ConvertStringToCharLiteralFixFactory.returnTypeMismatchFactory)
    }

    private val insertDelegationCall = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(InsertDelegationCallFixFactory.primaryConstructorDelegationCallExpected)
        registerFactory(InsertDelegationCallFixFactory.explicitDelegationCallRequiredSuper)
        registerFactory(InsertDelegationCallFixFactory.explicitDelegationCallRequiredThis)
    }

    private val propertyInitialization = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(InitializePropertyQuickFixFactories.mustBeInitialized)
        registerFactory(InitializePropertyQuickFixFactories.mustBeInitializedWarning)
        registerFactory(InitializePropertyQuickFixFactories.mustBeInitializedOrBeFinal)
        registerFactory(InitializePropertyQuickFixFactories.mustBeInitializedOrBeFinalWarning)
        registerFactory(InitializePropertyQuickFixFactories.mustBeInitializedOrBeAbstract)
        registerFactory(InitializePropertyQuickFixFactories.mustBeInitializedOrBeAbstractWarning)
        registerFactory(InitializePropertyQuickFixFactories.mustBeInitializedOrFinalOrAbstract)
        registerFactory(InitializePropertyQuickFixFactories.mustBeInitializedOrFinalOrAbstractWarning)
        registerFactory(AddLateInitFactory.addLateInitFactory)
        registerFactory(AddAccessorsFactories.addAccessorsToUninitializedProperty)
        registerFactory(AddAccessorsFactories.addAccessorsToUninitializedOrAbstractProperty)

        registerPsiQuickFixes(KaFirDiagnostic.LocalVariableWithTypeParameters::class, RemovePsiElementSimpleFix.RemoveTypeParametersFactory)
        registerPsiQuickFixes(
            KaFirDiagnostic.LocalVariableWithTypeParametersWarning::class,
            RemovePsiElementSimpleFix.RemoveTypeParametersFactory
        )
    }

    private val overrides = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(ChangeTypeQuickFixFactories.changeFunctionReturnTypeOnOverride)
        registerFactory(ChangeTypeQuickFixFactories.changePropertyReturnTypeOnOverride)
        registerFactory(ChangeTypeQuickFixFactories.changeVariableReturnTypeOnOverride)
        registerFactory(MemberNotImplementedQuickfixFactories.abstractMemberNotImplemented)
        registerFactory(MemberNotImplementedQuickfixFactories.abstractClassMemberNotImplemented)
        registerFactory(MemberNotImplementedQuickfixFactories.manyInterfacesMemberNotImplemented)
        registerFactory(MemberNotImplementedQuickfixFactories.manyImplMemberNotImplemented)
        registerFactory(MemberNotImplementedQuickfixFactories.abstractMemberNotImplementedByEnumEntry)
        registerFactory(ChangeSuperTypeListEntryTypeArgumentFixFactory.changeSuperTypeListEntryTypeArgumentPropertyTypeFixFactory)
        registerFactory(ChangeSuperTypeListEntryTypeArgumentFixFactory.changeSuperTypeListEntryTypeArgumentReturnTypeFixFactory)
        registerFactory(AddMemberToSupertypeFixFactory.addMemberToSupertypeFixFactory)
        registerFactory(RenameParameterToMatchOverriddenMethodFixFactory.renameParameterToMatchOverriddenMethod)
        registerFactory(ChangeSuspendInHierarchyFixFactory.suspendOverriddenByNonSuspend)
        registerFactory(ChangeSuspendInHierarchyFixFactory.nonSuspendOverriddenBySuspend)
    }

    /**
     * Note: This section is for diagnostics reported on import statements.
     * For the auto-import fixes, see [lazyImports] and [importOnTheFlyList] sections.
     */
    private val imports = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerPsiQuickFixes(KaFirDiagnostic.ConflictingImport::class, RemovePsiElementSimpleFix.RemoveImportFactory)
        registerPsiQuickFixes(KaFirDiagnostic.UnresolvedImport::class, AddDependencyQuickFixHelper)
    }

    private val lazyImports = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(ImportQuickFixFactories.unresolvedReferenceFactory)
        registerFactory(ImportQuickFixFactories.unresolvedReferenceWrongReceiverFactory)
        registerFactory(ImportQuickFixFactories.invisibleReferenceFactory)

        registerFactory(ImportQuickFixFactories.tooManyArgumentsFactory)
        registerFactory(ImportQuickFixFactories.noValueForParameterFactory)
        registerFactory(ImportQuickFixFactories.notAnAnnotationClassFactory)
        registerFactory(ImportQuickFixFactories.argumentTypeMismatchFactory)
        registerFactory(ImportQuickFixFactories.namedParameterNotFoundFactory)
        registerFactory(ImportQuickFixFactories.noneApplicableFactory)
        registerFactory(ImportQuickFixFactories.wrongNumberOfTypeArgumentsFactory)
        registerFactory(ImportQuickFixFactories.newInferenceNoInformationForParameterFactory)

        registerFactory(ImportQuickFixFactories.noGetMethodFactory)
        registerFactory(ImportQuickFixFactories.noSetMethodFactory)

        registerFactory(ImportQuickFixFactories.componentFunctionMissingFactory)
        registerFactory(ImportQuickFixFactories.componentFunctionAmbiguityFactory)

        registerFactory(ImportQuickFixFactories.iteratorMissingFactory)
        registerFactory(ImportQuickFixFactories.iteratorAmbiguityFactory)
        registerFactory(ImportQuickFixFactories.hasNextMissingFactory)
        registerFactory(ImportQuickFixFactories.hasNextFunctionNoneApplicableFactory)
        registerFactory(ImportQuickFixFactories.nextMissingFactory)
        registerFactory(ImportQuickFixFactories.nextNoneApplicableFactory)

        registerFactory(ImportQuickFixFactories.delegateSpecialFunctionMissingFactory)
        registerFactory(ImportQuickFixFactories.delegateSpecialFunctionNoneApplicableFactory)

        registerFactory(ImportQuickFixFactories.functionExpectedFactory)
    }

    private val mutability = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerPsiQuickFixes(KaFirDiagnostic.VarOverriddenByVal::class, ChangeVariableMutabilityFix.VAR_OVERRIDDEN_BY_VAL_FACTORY)
        registerPsiQuickFixes(KaFirDiagnostic.VarAnnotationParameter::class, ChangeVariableMutabilityFix.VAR_ANNOTATION_PARAMETER_FACTORY)
        registerPsiQuickFixes(KaFirDiagnostic.InapplicableLateinitModifier::class, ChangeVariableMutabilityFix.LATEINIT_VAL_FACTORY)
        registerPsiQuickFixes(KaFirDiagnostic.ValWithSetter::class, ChangeVariableMutabilityFix.VAL_WITH_SETTER_FACTORY)
        registerFactory(ChangeVariableMutabilityFix.VAL_REASSIGNMENT)
        registerPsiQuickFixes(KaFirDiagnostic.MustBeInitialized::class, ChangeVariableMutabilityFix.MUST_BE_INITIALIZED_FACTORY)
        registerPsiQuickFixes(KaFirDiagnostic.MustBeInitializedWarning::class, ChangeVariableMutabilityFix.MUST_BE_INITIALIZED_FACTORY)
        registerPsiQuickFixes(KaFirDiagnostic.MustBeInitializedOrBeFinal::class, ChangeVariableMutabilityFix.MUST_BE_INITIALIZED_FACTORY)
        registerPsiQuickFixes(
            KaFirDiagnostic.MustBeInitializedOrBeFinalWarning::class,
            ChangeVariableMutabilityFix.MUST_BE_INITIALIZED_FACTORY
        )
        registerPsiQuickFixes(KaFirDiagnostic.MustBeInitializedOrBeAbstract::class, ChangeVariableMutabilityFix.MUST_BE_INITIALIZED_FACTORY)
        registerPsiQuickFixes(
            KaFirDiagnostic.MustBeInitializedOrBeAbstractWarning::class,
            ChangeVariableMutabilityFix.MUST_BE_INITIALIZED_FACTORY
        )
        registerPsiQuickFixes(
            KaFirDiagnostic.MustBeInitializedOrFinalOrAbstract::class,
            ChangeVariableMutabilityFix.MUST_BE_INITIALIZED_FACTORY
        )
        registerPsiQuickFixes(
            KaFirDiagnostic.MustBeInitializedOrFinalOrAbstractWarning::class,
            ChangeVariableMutabilityFix.MUST_BE_INITIALIZED_FACTORY
        )
        registerPsiQuickFixes(KaFirDiagnostic.VolatileOnValue::class, ChangeVariableMutabilityFix.VOLATILE_ON_VALUE_FACTORY)
        registerPsiQuickFixes(
            KaFirDiagnostic.ValueClassConstructorNotFinalReadOnlyParameter::class,
            ChangeVariableMutabilityFix.VALUE_CLASS_CONSTRUCTOR_NOT_FINAL_READ_ONLY_PARAMETER_FACTORY
        )
    }

    private val expressions = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(ReplaceWithDotCallFixFactory.replaceWithDotCallFactory)
        registerPsiQuickFixes(KaFirDiagnostic.UnnecessaryNotNullAssertion::class, RemoveExclExclCallFix)
        registerPsiQuickFixes(KaFirDiagnostic.UselessElvis::class, RemoveUselessElvisFix)
        registerPsiQuickFixes(KaFirDiagnostic.UselessElvisLeftIsNull::class, RemoveUselessElvisFix.replaceWithRightFactory)
        registerPsiQuickFixes(KaFirDiagnostic.UselessElvisRightIsNull::class, RemoveUselessElvisFix)
        registerPsiQuickFixes(KaFirDiagnostic.UselessCast::class, RemoveUselessCastFix)
        registerFactory(UselessIsCheckFactories.uselessIsCheckFactory)
        registerFactory(UselessIsCheckFactories.impossibleIsCheckWarningFactory)
        registerFactory(UselessIsCheckFactories.impossibleIsCheckErrorFactory)
        registerFactory(UselessIsCheckFactories.impossibleIsCheckDeprecationWarningFactory)
        registerFactory(UselessIsCheckFactories.impossibleIsCheckDeprecationErrorFactory)
        registerFactory(UselessIsCheckFactories.impossibleIsCheckRelyingOnNullWarningFactory)
        registerFactory(UselessIsCheckFactories.impossibleIsCheckRelyingOnNullErrorFactory)
        registerFactory(UselessIsCheckFactories.uselessWhenCheckFactory)
        registerFactory(UselessIsCheckFactories.impossibleWhenCheckWarningFactory)
        registerFactory(UselessIsCheckFactories.impossibleWhenCheckErrorFactory)
        registerFactory(UselessIsCheckFactories.impossibleWhenCheckDeprecationWarningFactory)
        registerFactory(UselessIsCheckFactories.impossibleWhenCheckDeprecationErrorFactory)
        registerFactory(ReplaceCallFixFactories.redundantCallsOfConversionMethods)
        registerFactory(ReplaceCallFixFactories.unsafeCallFactory)
        registerFactory(ReplaceCallFixFactories.unsafeInfixCallFactory)
        registerFactory(ReplaceCallFixFactories.unsafeOperatorCallFactory)
        registerFactory(ReplaceCallFixFactories.unsafeImplicitInvokeCallFactory)
        registerFactory(UnresolvedInvocationQuickFixFactories.functionExpectedChangeToPropertyAccessQuickFixFactory)
        registerFactory(UnresolvedInvocationQuickFixFactories.wrongReceiverChangeToPropertyAccessQuickFixFactory)
        registerFactory(UnresolvedInvocationQuickFixFactories.removeParentInvocationQuickFixFactory)
        registerFactory(UnresolvedInvocationQuickFixFactories.addInterpolationPrefixFixFactory)
        registerFactory(UnresolvedInvocationQuickFixFactories.removeInvocationQuickFixFactory)
        registerFactory(CompanionMemberFixFactories.unresolvedReferenceFactory)
        registerFactory(AddExclExclCallFixFactories.unsafeCallFactory)
        registerFactory(AddExclExclCallFixFactories.unsafeInfixCallFactory)
        registerFactory(AddExclExclCallFixFactories.unsafeOperatorCallFactory)
        registerFactory(AddExclExclCallFixFactories.unsafeCallableReferenceFactory)
        registerFactory(AddExclExclCallFixFactories.iteratorOnNullableFactory)
        registerFactory(AddNameToArgumentFixFactory.addNameToArgumentFixFactory)
        registerFactory(AddNameToArgumentFixFactory.addContextParameterNameToArgumentFixFactory)
        registerFactory(TypeMismatchFactories.argumentTypeMismatchFactory)
        registerFactory(TypeMismatchFactories.returnTypeMismatchFactory)
        registerFactory(TypeMismatchFactories.assignmentTypeMismatch)
        registerFactory(TypeMismatchFactories.initializerTypeMismatch)
        registerFactory(TypeMismatchFactories.smartcastImpossibleFactory)
        registerFactory(TypeMismatchFactories.conditionTypeMismatchFactory)

        registerFactory(WrapWithSafeLetCallFixFactories.forUnsafeCall)
        registerFactory(WrapWithSafeLetCallFixFactories.forUnsafeImplicitInvokeCall)
        registerFactory(WrapWithSafeLetCallFixFactories.forUnsafeInfixCall)
        registerFactory(WrapWithSafeLetCallFixFactories.forUnsafeOperatorCall)
        registerFactory(WrapWithSafeLetCallFixFactories.forArgumentTypeMismatch)

        registerPsiQuickFixes(KaFirDiagnostic.NullableSupertype::class, RemoveNullableFix.removeForSuperType)
        registerPsiQuickFixes(
            KaFirDiagnostic.CompanionExtensionNullableReceiver::class,
            RemoveNullableFix.removeForCompanionExtensionNullableReceiver
        )
        registerPsiQuickFixes(KaFirDiagnostic.InapplicableLateinitModifier::class, RemoveNullableFix.removeForLateInitProperty)
        registerPsiQuickFixes(KaFirDiagnostic.RedundantNullable::class, RemoveNullableFix.removeForRedundant)
        registerPsiQuickFixes(
            KaFirDiagnostic.TypeArgumentsRedundantInSuperQualifier::class,
            RemovePsiElementSimpleFix.RemoveTypeArgumentsFactory
        )
        registerFactory(RemoveCallableReferenceStaticLhsFixFactories.callableReferenceToStaticWarning)
        registerFactory(RemoveCallableReferenceStaticLhsFixFactories.callableReferenceToStaticError)
        registerFactory(RemoveCallableReferenceStaticLhsFixFactories.wrongReceiver)
        registerFactory(RemoveCallableReferenceStaticLhsFixFactories.unsafeCallableReference)

        registerFactory(ConvertToBlockBodyFixFactory.convertToBlockBodyFixFactory)
        registerFactory(SimplifyComparisonFixFactory.simplifyComparisonFixFactory)

        registerFactory(SpecifyRemainingArgumentsByNameFixFactory.noValueForParameter)
        registerFactory(SpecifyRemainingArgumentsByNameFixFactory.noneApplicable)

        registerFactory(AddConstructorParameterFromSuperTypeCallFixFactory.noValueForParameter)

        registerFactory(ConvertToIsArrayOfCallFixFactory.cannotCheckForErased)

        registerFactory(ReplaceProtectedToPublishedApiCallFixFactory.protectedCallFromPublicInlineError)

        registerFactory(AnnotationUsedAsAnnotationArgumentFixFactories.removeAtFromAnnotationArgumentFixFactory)

        registerFactory(NoReturnValueFactory.noReturnValue)
        registerFactory(NoReturnValueFactory.noReturnValueCoercion)
    }

    private val whenStatements = KtQuickFixesListBuilder.registerPsiQuickFix {
        // TODO: NON_EXHAUSTIVE_WHEN[_ON_SEALED_CLASS] will be replaced in future. We need to register the fix for those diagnostics as well
        registerPsiQuickFixes(KaFirDiagnostic.NoElseInWhen::class, AddWhenElseBranchFix)
        registerFactory(AddWhenRemainingBranchFixFactories.noElseInWhen)
        registerFactory(CommaInWhenConditionWithoutArgumentFixFactories.replaceCommaWithOrFixFactory)
        registerPsiQuickFixes(KaFirDiagnostic.SenselessNullInWhen::class, RemoveWhenBranchFix)
        registerPsiQuickFixes(KaFirDiagnostic.RedundantElseInWhen::class, RemoveWhenBranchFix)
        registerPsiQuickFixes(KaFirDiagnostic.DuplicateBranchConditionInWhen::class, RemoveWhenBranchFix)
    }

    private val typeMismatch = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(ChangeTypeQuickFixFactories.componentFunctionReturnTypeMismatch)
        registerFactory(ChangeTypeQuickFixFactories.returnTypeMismatch)
        registerFactory(ChangeTypeQuickFixFactories.returnTypeNullableTypeMismatch)
        registerFactory(ChangeTypeQuickFixFactories.initializerTypeMismatch)
        registerFactory(ChangeTypeQuickFixFactories.assignmentTypeMismatch)
        registerFactory(ChangeTypeQuickFixFactories.parameterTypeMismatch)
        registerFactory(ChangeTypeQuickFixFactories.typeMismatch)
        registerFactory(ChangeTypeQuickFixFactories.unresolvedCollectionLiteral)
        registerFactory(ChangeTypeQuickFixFactories.incompatibleTypes)

        registerFactory(ChangeTypeQuickFixFactories.returnTypeRequired)
        registerFactory(ChangeTypeQuickFixFactories.returnTypeRequiredWarning)
        registerFactory(ChangeTypeQuickFixFactories.returnTypeRequiredWithImplicitType)

        registerFactory(AddToStringFixFactories.typeMismatch)
        registerFactory(AddToStringFixFactories.argumentTypeMismatch)
        registerFactory(AddToStringFixFactories.assignmentTypeMismatch)
        registerFactory(AddToStringFixFactories.returnTypeMismatch)
        registerFactory(AddToStringFixFactories.initializerTypeMismatch)
        registerFactory(AddToStringFixFactories.incompatibleTypes)

        registerFactory(MakeUpperBoundNotNullFixFactories.argumentTypeMismatch)
        registerFactory(MakeUpperBoundNotNullFixFactories.nothingToOverride)

        registerFactory(CastExpressionFixFactories.smartcastImpossible)
        registerFactory(CastExpressionFixFactories.typeMismatch)
        registerFactory(CastExpressionFixFactories.throwableTypeMismatch)
        registerFactory(CastExpressionFixFactories.argumentTypeMismatch)
        registerFactory(CastExpressionFixFactories.assignmentTypeMismatch)
        registerFactory(CastExpressionFixFactories.returnTypeMismatch)
        registerFactory(CastExpressionFixFactories.initializerTypeMismatch)
        registerFactory(CastExpressionFixFactories.javaTypeMismatch)

        registerFactory(ConvertCollectionFixFactory.typeMismatch)
        registerFactory(ConvertCollectionFixFactory.argumentTypeMismatch)
        registerFactory(ConvertCollectionFixFactory.incompatibleTypes)
        registerFactory(ConvertCollectionFixFactory.assignmentTypeMismatch)
        registerFactory(ConvertCollectionFixFactory.returnTypeMismatch)
        registerFactory(ConvertCollectionFixFactory.initializerTypeMismatch)

        registerFactory(WrapWithCollectionLiteralCallFixFactory.typeMismatch)
        registerFactory(WrapWithCollectionLiteralCallFixFactory.argumentTypeMismatch)
        registerFactory(WrapWithCollectionLiteralCallFixFactory.incompatibleTypes)
        registerFactory(WrapWithCollectionLiteralCallFixFactory.assignmentTypeMismatch)
        registerFactory(WrapWithCollectionLiteralCallFixFactory.nullForNonNullType)
        registerFactory(WrapWithCollectionLiteralCallFixFactory.returnTypeMismatch)
        registerFactory(WrapWithCollectionLiteralCallFixFactory.initializerTypeMismatch)

        registerFactory(ConvertClassToKClassFixFactories.argumentTypeMismatchFixFactory)
        registerFactory(ConvertClassToKClassFixFactories.assignmentTypeMismatchFixFactory)
        registerFactory(ConvertClassToKClassFixFactories.initializerTypeMismatchFixFactory)
        registerFactory(ConvertClassToKClassFixFactories.returnTypeMismatchFixFactory)

        registerFactory(ConvertKClassToClassFixFactories.argumentTypeMismatchFixFactory)
        registerFactory(ConvertKClassToClassFixFactories.assignmentTypeMismatchFixFactory)
        registerFactory(ConvertKClassToClassFixFactories.initializerTypeMismatchFixFactory)
        registerFactory(ConvertKClassToClassFixFactories.returnTypeMismatchFixFactory)

        registerFactory(SurroundWithLambdaForTypeMismatchFixFactory.argumentTypeMismatchFixFactory)
        registerFactory(SurroundWithLambdaForTypeMismatchFixFactory.assignmentTypeMismatchFixFactory)
        registerFactory(SurroundWithLambdaForTypeMismatchFixFactory.initializerTypeMismatchFixFactory)
        registerFactory(SurroundWithLambdaForTypeMismatchFixFactory.returnTypeMismatchFixFactory)

        registerFactory(LetImplementInterfaceFixFactories.argumentTypeMismatchFixFactory)
        registerFactory(LetImplementInterfaceFixFactories.assignmentTypeMismatchFixFactory)
        registerFactory(LetImplementInterfaceFixFactories.initializerTypeMismatchFixFactory)
        registerFactory(LetImplementInterfaceFixFactories.returnTypeMismatchFixFactory)

        registerFactory(KotlinTimeToJavaInstantFixFactories.argumentTypeMismatchFixFactory)
        registerFactory(KotlinTimeToJavaInstantFixFactories.returnTypeMismatchFixFactory)
        registerFactory(KotlinTimeToJavaInstantFixFactories.initializerTypeMismatchFixFactory)
        registerFactory(KotlinTimeToJavaInstantFixFactories.assignmentTypeMismatchFixFactory)
    }

    private val needExplicitType = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(SpecifyExplicitTypeFixFactories.ambiguousAnonymousTypeInferred)
        registerFactory(SpecifyExplicitTypeFixFactories.noExplicitReturnTypeInApiMode)
        registerFactory(SpecifyExplicitTypeFixFactories.noExplicitReturnTypeInApiModeWarning)
    }

    private val superKeyword = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(SpecifySuperTypeFixFactory.ambiguousSuper)
    }

    private val superType = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(SuperClassNotInitializedFactories.changeToConstructorCall)
        registerFactory(MoveToSealedMatchingPackageFixFactory.sealedInheritorInDifferentModule)
        registerFactory(MoveToSealedMatchingPackageFixFactory.sealedInheritorInDifferentPackage)
    }

    private val vararg = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerPsiQuickFixes(
            KaFirDiagnostic.AssigningSingleElementToVarargInNamedFormAnnotationError::class,
            ReplaceWithArrayCallInAnnotationFix
        )
        registerPsiQuickFixes(
            KaFirDiagnostic.AssigningSingleElementToVarargInNamedFormAnnotationWarning::class,
            ReplaceWithArrayCallInAnnotationFix
        )
        registerFactory(SurroundWithArrayOfWithSpreadOperatorInFunctionFixFactory.assigningSingleElementToVarargInNamedFormFunction)
        registerFactory(SurroundWithArrayOfWithSpreadOperatorInFunctionFixFactory.assigningSingleElementToVarargInNamedFormFunctionWarning)
        registerPsiQuickFixes(KaFirDiagnostic.RedundantSpreadOperatorInNamedFormInAnnotation::class, ReplaceWithArrayCallInAnnotationFix)
        registerPsiQuickFixes(KaFirDiagnostic.RedundantSpreadOperatorInNamedFormInFunction::class, RemoveRedundantSpreadOperatorFix)
        registerPsiQuickFixes(KaFirDiagnostic.NonVarargSpread::class, RemovePsiElementSimpleFix.RemoveSpreadFactory)
    }

    private val visibility = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(ChangeVisibilityFixFactories.noExplicitVisibilityInApiMode)
        registerFactory(ChangeVisibilityFixFactories.noExplicitVisibilityInApiModeWarning)
        registerFactory(UseInheritedVisibilityFixFactories.cannotChangeAccessPrivilege)
        registerFactory(UseInheritedVisibilityFixFactories.cannotWeakenAccessPrivilege)
        registerFactory(ChangeVisibilityFixFactories.exposedTypealiasExpandedType)
        registerFactory(ChangeVisibilityFixFactories.exposedFunctionReturnType)
        registerFactory(ChangeVisibilityFixFactories.exposedReceiverType)
        registerFactory(ChangeVisibilityFixFactories.exposedPropertyType)
        registerFactory(ChangeVisibilityFixFactories.exposedPropertyTypeInConstructorError)
        registerFactory(ChangeVisibilityFixFactories.exposedParameterType)
        registerFactory(ChangeVisibilityFixFactories.exposedSuperInterface)
        registerFactory(ChangeVisibilityFixFactories.exposedSuperClass)
        registerFactory(ChangeVisibilityFixFactories.exposedTypeParameterBound)
        registerFactory(ChangeVisibilityFixFactories.invisibleReference)
        registerFactory(ChangeVisibilityFixFactories.invisibleSetter)
        registerFactory(ChangeVisibilityFixFactories.superCallFromPublicInline)
        registerFactory(ChangeVisibilityFixFactories.protectedCallFromPublicInlineError)
        registerFactory(ChangeVisibilityFixFactories.nonPublicCallFromPublicInline)
        registerFactory(ChangeVisibilityFixFactories.explicitFieldVisibilityMustBeLessPermissive)
    }

    private val destructuringDeclarations = KtQuickFixesListBuilder.registerPsiQuickFix  {
        registerFactory(DestructuringToFullFormFactory.convertToFullFormOnShortFormNameMismatch)
        registerFactory(DestructuringToFullFormFactory.convertToFullFormOnShortFormUnderscore)
        registerFactory(DestructuringToFullFormFactory.convertToFullFormOnShortUnderscoreWithoutRename)
        registerFactory(DestructuringToPositionalFormFactory.convertToPositionalFormOnShortFormNameMismatch)
        registerFactory(DestructuringToPositionalFormFactory.convertToPositionalFormOnShortFormNonDataClass)
        registerFactory(DestructuringToPositionalFormFactory.convertToPositionalFormOnShortFormUnderscore)
        registerFactory(DestructuringToPositionalFormFactory.convertToPositionalFormOnShortUnderscoreWithoutRename)
        registerFactory(DestructuringToPositionalFormFactory.convertToPositionalFormOnUnresolvedReference)
        registerFactory(DestructuringRenameFactory.renameToMatchParameterName)
    }

    private val other = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerPsiQuickFixes(
            KaFirDiagnostic.InapplicableTargetOnPropertyWarning::class,
            RemoveAnnotationFix.UseSiteGetDoesntHaveAnyEffect,
            RemoveUseSiteTargetFix.UseSiteGetDoesntHaveAnyEffect
        )
        registerPsiQuickFixes(
            KaFirDiagnostic.InapplicableTargetOnProperty::class,
            RemoveAnnotationFix.UseSiteGetDoesntHaveAnyEffect,
            RemoveUseSiteTargetFix.UseSiteGetDoesntHaveAnyEffect
        )

        registerFactory(AddConsistentCopyVisibilityAnnotationFixFactories.errorFixFactory)
        registerFactory(AddConsistentCopyVisibilityAnnotationFixFactories.warningFixFactory)

        registerFactory(ActualWithoutExpectFactory.fixFactory)
        registerPsiQuickFixes(KaFirDiagnostic.ActualWithoutExpect::class, RemoveModifierFixBase.createRemoveModifierFromListOwnerPsiBasedFactory(ACTUAL_KEYWORD))
        registerFactory(NoActualClassMemberForExpectedClassFactory.fixFactory)
        registerPsiQuickFixes(KaFirDiagnostic.ActualMissing::class, AddModifierFix.createFactory(ACTUAL_KEYWORD))

        registerPsiQuickFixes(KaFirDiagnostic.RedundantAnnotation::class, RemoveAnnotationFix)
        registerPsiQuickFixes(KaFirDiagnostic.DataClassConsistentCopyWrongAnnotationTarget::class, RemoveAnnotationFix)
        registerPsiQuickFixes(KaFirDiagnostic.DataClassConsistentCopyAndExposedCopyAreIncompatibleAnnotations::class, RemoveAnnotationFix)

        registerFactory(DeprecationFixFactory.deprecatedError)
        registerFactory(DeprecationFixFactory.deprecatedWarning)

        registerFactory(DeprecationFixFactory.deprecatedAliasError)
        registerFactory(DeprecationFixFactory.deprecatedAliasWarning)

        registerFactory(UnsupportedFeatureFixFactory.unsupportedFeature)
        registerFactory(ExpectedReferenceFoundPackageFixFactory.renameFactory)

        registerFactory(ChangeMemberFunctionSignatureFixFactory.nothingToOverrideFixFactory)
        registerFactory(OverrideAccessorFunctionFixFactory.nothingToOverrideFixFactory)

        registerFactory(ReplaceJvmFieldWithConstFixFactory.inapplicableJvmField)

        registerFactory(ConvertExtensionToFunctionTypeFixFactory.superTypeIsExtensionFunctionType)
        registerFactory(ConvertExtensionFunctionInExternalDeclarationFixFactory.extensionFunctionInExternalDeclarationFactory)

        registerFactory(RenameUnderscoreFixFactory.renameUnderscore)
        registerFactory(ContextParameterWithoutNameFixFactory.addUnderscoreToContextParameter)
        registerFactory(NamedContextParameterInFunctionTypeFixFactory.removeParameterName)
        registerFactory(ReceiverShadowedByContextParameterFactory.addReceiverFactory)

        registerFactory(AddReflectionQuickFixFactory.addReflectionQuickFixFactory)

        registerFactory(ConvertToAnonymousObjectFixFactories.fixFactory)
        registerFactory(MapPlatformClassToKotlinFixFactories.fixFactory)

        registerFactory(RemoveJvmExposeBoxedNameFixFactory.inapplicableWithName)
        registerFactory(RemoveJvmExposeBoxedNameFixFactory.cannotBeTheSameAsJvmName)
        registerFactory(AddJvmExposeBoxedNameFixFactory.requiresName)
        registerFactory(ChangeJvmExposeBoxedNameFixFactory.cannotBeTheSame)
        registerFactory(ChangeJvmExposeBoxedNameFixFactory.cannotBeTheSameAsJvmName)
        registerFactory(ReplaceJvmExposeBoxedWithJvmNameFixFactory.canBeReplacedWithJvmName)
    }

    private val optIn = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerPsiQuickFixes(
            KaFirDiagnostic.OptInMarkerWithWrongRetention::class,
            RemoveAnnotationFix.RemoveForbiddenOptInRetention
        )
        registerPsiQuickFixes(
            KaFirDiagnostic.OptInWithoutArguments::class,
            RemoveAnnotationFix
        )
        registerPsiQuickFixes(
            KaFirDiagnostic.OptInMarkerWithWrongTarget::class,
            RemoveWrongOptInAnnotationTargetFix
        )
        registerPsiQuickFixes(
            KaFirDiagnostic.OptInMarkerOnWrongTarget::class,
            RemoveAnnotationFix
        )

        registerFactory(OptInAnnotationWrongTargetFixFactory.optInAnnotationWrongTargetFixFactory)
        registerFactory(OptInFileLevelFixFactories.optInUsageFactory)
        registerFactory(OptInFileLevelFixFactories.optInUsageErrorFactory)
        registerFactory(OptInFileLevelFixFactories.optInUsageInheritanceFactory)
        registerFactory(OptInFileLevelFixFactories.optInUsageInheritanceErrorFactory)
        registerFactory(OptInFileLevelFixFactories.optInOverrideFactory)
        registerFactory(OptInFileLevelFixFactories.optInOverrideErrorFactory)
        registerFactory(OptInFixFactories.optInUsageFactory)
        registerFactory(OptInFixFactories.optInToInheritanceFactory)
        registerFactory(OptInFixFactories.optInUsageErrorFactory)
        registerFactory(OptInFixFactories.optInToInheritanceErrorFactory)
        registerFactory(OptInFixFactories.optInOverrideFactory)
        registerFactory(OptInFixFactories.optInOverrideErrorFactory)
        registerFactory(MergeRepeatedAnnotationFixFactory.repeatedAnnotation)
    }

    private val multiplatform = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(ActualAnnotationsNotMatchExpectFixFactory.factory)
    }

    private val removePartsFromProperty = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(RemovePartsFromPropertyFixFactory.abstractPropertyWithGetter)
        registerFactory(RemovePartsFromPropertyFixFactory.abstractPropertyWithInitializer)
        registerFactory(RemovePartsFromPropertyFixFactory.abstractPropertyWithSetter)
        registerFactory(RemovePartsFromPropertyFixFactory.inapplicableLateinitModifier)
        registerFactory(RemovePartsFromPropertyFixFactory.propertyInitializerInInterface)
    }

    private val surroundWithNullCheck = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(SurroundWithNullCheckFixFactory.argumentTypeMismatchFactory)
        registerFactory(SurroundWithNullCheckFixFactory.assignmentTypeMismatchFactory)
        registerFactory(SurroundWithNullCheckFixFactory.iteratorOnNullableFactory)
        registerFactory(SurroundWithNullCheckFixFactory.nullabilityMismatchBasedOnJavaAnnotationsFactory)
        registerFactory(SurroundWithNullCheckFixFactory.receiverNullabilityMismatchBasedOnJavaAnnotationsFactory)
        registerFactory(SurroundWithNullCheckFixFactory.unsafeCallFactory)
        registerFactory(SurroundWithNullCheckFixFactory.unsafeImplicitInvokeCallFactory)
        registerFactory(SurroundWithNullCheckFixFactory.unsafeInfixCallFactory)
        registerFactory(SurroundWithNullCheckFixFactory.unsafeOperatorCallFactory)
    }

    private val removeAnnotation = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerPsiQuickFixes(KaFirDiagnostic.OverloadsAbstract::class, RemoveAnnotationFix.JvmOverloads)
        registerPsiQuickFixes(KaFirDiagnostic.OverloadsInterface::class, RemoveAnnotationFix.JvmOverloads)
        registerPsiQuickFixes(KaFirDiagnostic.OverloadsPrivate::class, RemoveAnnotationFix.JvmOverloads)
        registerPsiQuickFixes(KaFirDiagnostic.OverloadsLocal::class, RemoveAnnotationFix.JvmOverloads)
        registerPsiQuickFixes(KaFirDiagnostic.OverloadsWithoutDefaultArguments::class, RemoveAnnotationFix.JvmOverloads)
        registerPsiQuickFixes(KaFirDiagnostic.OverloadsAnnotationClassConstructorError::class, RemoveAnnotationFix.JvmOverloads)

        registerPsiQuickFixes(KaFirDiagnostic.WrongExtensionFunctionType::class, RemoveAnnotationFix.ExtensionFunctionType)

        registerFactory(RemoveJvmExposeBoxedAnnotationFixFactories.uselessJvmExposeBoxed)
        registerFactory(RemoveJvmExposeBoxedAnnotationFixFactories.cannotExposeSuspend)
        registerFactory(RemoveJvmExposeBoxedAnnotationFixFactories.cannotExposeOpenAbstract)
        registerFactory(RemoveJvmExposeBoxedAnnotationFixFactories.cannotExposeSynthetic)
        registerFactory(RemoveJvmExposeBoxedAnnotationFixFactories.cannotExposeLocals)
        registerFactory(RemoveJvmExposeBoxedAnnotationFixFactories.cannotExposeReified)
        registerFactory(RemoveJvmExposeBoxedAnnotationFixFactories.cannotExposePrivate)
        registerFactory(RemoveJvmExposeBoxedAnnotationFixFactories.requiresName)
    }

    private val contextParameters = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(NoContextParameterFixFactory.noContextArgument)
        registerFactory(SpecifyRemainingArgumentsByNameFixFactory.noContextArgument)
        registerFactory(CreateContextParameterFromNamedArgumentFixFactory.namedParameterNotFound)
        registerFactory(AddExplicitContextArgumentFixFactory.overloadResolutionAmbiguity)
    }

    override val list: KotlinQuickFixesList = KotlinQuickFixesList.createCombined(
        keywords,
        addAbstract,
        addFinal,
        addInline,
        addValVarToConstructorParameter,
        changeToMutableCollection,
        changeToLabeledReturn,
        conflictingDeclarations,
        convertStringToCharLiteral,
        insertDelegationCall,
        propertyInitialization,
        overrides,
        imports,
        mutability,
        expressions,
        whenStatements,
        typeMismatch,
        needExplicitType,
        removePartsFromProperty,
        superKeyword,
        surroundWithNullCheck,
        vararg,
        visibility,
        destructuringDeclarations,
        other,
        optIn,
        multiplatform,
        superType,
        removeAnnotation,
        contextParameters,
    )

    override val lazyList: KotlinQuickFixesList = KotlinQuickFixesList.createCombined(
        lazyImports,
    )

    override val importOnTheFlyList: KotlinQuickFixesList = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(ImportQuickFixFactories.unresolvedReferenceFactory)
        registerFactory(ImportQuickFixFactories.unresolvedReferenceWrongReceiverFactory)
        registerFactory(ImportQuickFixFactories.invisibleReferenceFactory)
    }

}
