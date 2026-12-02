// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.psi

import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
fun classOrObjectVisitor(block: (KtClassOrObject) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitClassOrObject(classOrObject: KtClassOrObject) {
            block(classOrObject)
        }
    }

@ApiStatus.Internal
fun classVisitor(block: (KtClass) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitClass(klass: KtClass) {
            block(klass)
        }
    }

@ApiStatus.Internal
fun expressionVisitor(block: (KtExpression) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitExpression(expression: KtExpression) {
            block(expression)
        }
    }

@ApiStatus.Internal
fun parameterVisitor(block: (KtParameter) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitParameter(parameter: KtParameter) {
            block(parameter)
        }
    }

@ApiStatus.Internal
fun propertyVisitor(block: (KtProperty) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitProperty(property: KtProperty) {
            block(property)
        }
    }

@ApiStatus.Internal
fun ifExpressionVisitor(block: (KtIfExpression) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitIfExpression(ifExpression: KtIfExpression) {
            block(ifExpression)
        }
    }

@ApiStatus.Internal
fun callExpressionVisitor(block: (KtCallExpression) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitCallExpression(callExpression: KtCallExpression) {
            block(callExpression)
        }
    }

@ApiStatus.Internal
fun callExpressionRecursiveVisitor(block: (KtCallExpression) -> Unit): KtTreeVisitorVoid =
    object : KtTreeVisitorVoid() {
        override fun visitCallExpression(callExpression: KtCallExpression) {
            super.visitCallExpression(callExpression)
            block(callExpression)
        }
    }

@ApiStatus.Internal
fun primaryConstructorVisitor(block: (KtPrimaryConstructor) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitPrimaryConstructor(primaryConstructor: KtPrimaryConstructor) {
            block(primaryConstructor)
        }
    }

@ApiStatus.Internal
fun destructuringDeclarationVisitor(block: (KtDestructuringDeclaration) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitDestructuringDeclaration(destructuringDeclaration: KtDestructuringDeclaration) {
            block(destructuringDeclaration)
        }
    }

@ApiStatus.Internal
fun dotQualifiedExpressionVisitor(block: (KtDotQualifiedExpression) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitDotQualifiedExpression(dotQualifiedExpression: KtDotQualifiedExpression) {
            block(dotQualifiedExpression)
        }
    }

@ApiStatus.Internal
fun prefixExpressionVisitor(block: (KtPrefixExpression) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitPrefixExpression(prefixExpression: KtPrefixExpression) {
            block(prefixExpression)
        }
    }

@ApiStatus.Internal
fun namedFunctionVisitor(block: (KtNamedFunction) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitNamedFunction(namedFunction: KtNamedFunction) {
            block(namedFunction)
        }
    }

@ApiStatus.Internal
fun annotationEntryVisitor(block: (KtAnnotationEntry) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitAnnotationEntry(annotationEntry: KtAnnotationEntry) {
            block(annotationEntry)
        }
    }

@ApiStatus.Internal
fun lambdaExpressionVisitor(block: (KtLambdaExpression) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitLambdaExpression(lambdaExpression: KtLambdaExpression) {
            block(lambdaExpression)
        }
    }

@ApiStatus.Internal
fun enumEntryVisitor(block: (KtEnumEntry) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitEnumEntry(enumEntry: KtEnumEntry) {
            block(enumEntry)
        }
    }

@ApiStatus.Internal
fun packageDirectiveVisitor(block: (KtPackageDirective) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitPackageDirective(packageDirective: KtPackageDirective) {
            block(packageDirective)
        }
    }

@ApiStatus.Internal
fun binaryExpressionVisitor(block: (KtBinaryExpression) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitBinaryExpression(binaryExpression: KtBinaryExpression) {
            block(binaryExpression)
        }
    }

@ApiStatus.Internal
fun declarationVisitor(block: (KtDeclaration) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitDeclaration(declaration: KtDeclaration) {
            block(declaration)
        }
    }

@ApiStatus.Internal
fun simpleNameExpressionVisitor(block: (KtSimpleNameExpression) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitSimpleNameExpression(simpleNameExpression: KtSimpleNameExpression) {
            block(simpleNameExpression)
        }
    }

@ApiStatus.Internal
fun simpleNameExpressionRecursiveVisitor(block: (KtSimpleNameExpression) -> Unit): KtTreeVisitorVoid =
    object : KtTreeVisitorVoid() {
        override fun visitSimpleNameExpression(simpleNameExpression: KtSimpleNameExpression) {
            super.visitSimpleNameExpression(simpleNameExpression)
            block(simpleNameExpression)
        }
    }

@ApiStatus.Internal
fun propertyAccessorVisitor(block: (KtPropertyAccessor) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitPropertyAccessor(propertyAccessor: KtPropertyAccessor) {
            block(propertyAccessor)
        }
    }

@ApiStatus.Internal
fun referenceExpressionVisitor(block: (KtReferenceExpression) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitReferenceExpression(referenceExpression: KtReferenceExpression) {
            block(referenceExpression)
        }
    }

@ApiStatus.Internal
fun referenceExpressionRecursiveVisitor(block: (KtReferenceExpression) -> Unit): KtTreeVisitorVoid =
    object : KtTreeVisitorVoid() {
        override fun visitReferenceExpression(referenceExpression: KtReferenceExpression) {
            super.visitReferenceExpression(referenceExpression)
            block(referenceExpression)
        }
    }

@ApiStatus.Internal
fun valueArgumentListVisitor(block: (KtValueArgumentList) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitValueArgumentList(list: KtValueArgumentList) {
            block(list)
        }
    }

@ApiStatus.Internal
fun valueArgumentVisitor(block: (KtValueArgument) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitArgument(valueArgument: KtValueArgument) {
            block(valueArgument)
        }
    }

@ApiStatus.Internal
fun whenExpressionVisitor(block: (KtWhenExpression) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitWhenExpression(whenExpression: KtWhenExpression) {
            block(whenExpression)
        }
    }

@ApiStatus.Internal
fun modifierListVisitor(block: (KtModifierList) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitModifierList(modifierList: KtModifierList) {
            block(modifierList)
        }
    }

@ApiStatus.Internal
fun namedDeclarationVisitor(block: (KtNamedDeclaration) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitNamedDeclaration(namedDeclaration: KtNamedDeclaration) {
            block(namedDeclaration)
        }
    }

@ApiStatus.Internal
fun qualifiedExpressionVisitor(block: (KtQualifiedExpression) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitQualifiedExpression(qualifiedExpression: KtQualifiedExpression) {
            block(qualifiedExpression)
        }
    }

@ApiStatus.Internal
fun returnExpressionVisitor(block: (KtReturnExpression) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitReturnExpression(returnExpression: KtReturnExpression) {
            super.visitReturnExpression(returnExpression)
            block(returnExpression)
        }
    }

@ApiStatus.Internal
fun delegatedSuperTypeEntry(block: (KtDelegatedSuperTypeEntry) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitDelegatedSuperTypeEntry(delegatedSuperTypeEntry: KtDelegatedSuperTypeEntry) {
            super.visitDelegatedSuperTypeEntry(delegatedSuperTypeEntry)
            block(delegatedSuperTypeEntry)
        }
    }

@ApiStatus.Internal
fun postfixExpressionVisitor(block: (KtPostfixExpression) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitPostfixExpression(expression: KtPostfixExpression) {
            super.visitPostfixExpression(expression)
            block(expression)
        }
    }

@ApiStatus.Internal
fun classInitializerVisitor(block: (KtClassInitializer) -> Unit): KtVisitorVoid =
    object : KtVisitorVoid() {
        override fun visitClassInitializer(expression: KtClassInitializer) {
            super.visitClassInitializer(expression)
            block(expression)
        }
    }