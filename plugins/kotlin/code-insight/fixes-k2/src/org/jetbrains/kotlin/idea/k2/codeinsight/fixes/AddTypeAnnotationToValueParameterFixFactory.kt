// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.fixes

import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.Presentation
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.rendering.renderToString
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaStandardTypeClassIds
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.arrayElementType
import org.jetbrains.kotlin.analysis.api.types.classId
import org.jetbrains.kotlin.analysis.api.types.isArrayOrPrimitiveArray
import org.jetbrains.kotlin.analysis.api.types.lowerBoundIfFlexible
import org.jetbrains.kotlin.idea.base.psi.setCallableTypeReference
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.intentions.KotlinPsiUpdateModCommandAction
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KotlinQuickFixFactory
import org.jetbrains.kotlin.idea.util.withShortDenotableSupertypes
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtCollectionLiteralExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPsiFactory

internal object AddTypeAnnotationToValueParameterFixFactory {

    val addTypeAnnotationToValueParameterFixFactory =
        KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.ValueParameterWithoutExplicitType ->
            val element = diagnostic.psi
            val defaultValue = element.defaultValue ?: return@ModCommandBased emptyList()
            val elementContext = getTypeName(element, defaultValue) ?: return@ModCommandBased emptyList()

            listOf(
                AddTypeAnnotationToValueParameterFix(element, elementContext)
            )
        }

    context(session: KaSession)
    private fun getTypeName(element: KtParameter, defaultValue: KtExpression): String? {
        val type = defaultValue.expressionType ?: return null

        if (type.isArrayOrPrimitiveArray) {
            if (element.hasModifier(KtTokens.VARARG_KEYWORD)) {
                val elementType = type.arrayElementType ?: return null
                return getTypeName(elementType)
            } else if (defaultValue is KtCollectionLiteralExpression) {
                val elementType = type.arrayElementType
                if (elementType?.classId in KaStandardTypeClassIds.PRIMITIVES) {
                    val classId = (elementType as KaClassType).classId
                    val arrayTypeName = "${classId.shortClassName}Array"
                    return arrayTypeName
                }
            }
        }
        return getTypeName(type)
    }

    context(session: KaSession)
    private fun getTypeName(type: KaType): String {
        return KaRenderer.withShortDenotableSupertypes.renderToString(type.lowerBoundIfFlexible())
    }

    private class AddTypeAnnotationToValueParameterFix(
        element: KtParameter,
        private val typeName: String,
    ) : KotlinPsiUpdateModCommandAction.ElementContextless<KtParameter>(element) {

        override fun invoke(
            context: ActionContext,
            element: KtParameter,
            updater: ModPsiUpdater,
        ) {
            element.setCallableTypeReference(KtPsiFactory(context.project).createType(typeName))
        }

        override fun getFamilyName(): String =
            KotlinBundle.message("fix.add.type.annotation.family")

        override fun getActionPresentation(
            context: ActionContext,
            element: KtParameter,
        ): Presentation {
            val actionName = KotlinBundle.message(
                "fix.add.type.annotation.text",
                typeName,
                element.name.toString(),
            )
            return Presentation.of(actionName)
        }
    }
}
