// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.references.impl

import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiElement
import com.intellij.psi.search.GlobalSearchScope
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.symbols
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.idea.base.projectStructure.scope.KotlinSourceFilterScope
import org.jetbrains.kotlin.idea.references.KDocReference
import org.jetbrains.kotlin.idea.stubindex.KotlinClassShortNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinFunctionShortNameIndex
import org.jetbrains.kotlin.kdoc.parser.KDocKnownTag
import org.jetbrains.kotlin.kdoc.psi.impl.KDocLink
import org.jetbrains.kotlin.kdoc.psi.impl.KDocName
import org.jetbrains.kotlin.kdoc.psi.impl.KDocTag
import org.jetbrains.kotlin.psi.KtImplementationDetail
import org.jetbrains.kotlin.psi.KtImportAlias
import org.jetbrains.kotlin.references.KotlinPsiReferenceProviderContributor

@OptIn(KtImplementationDetail::class)
internal class KaBaseKDocReference(element: KDocName) : KDocReference(element), KaBaseReference {
    override fun KaSession.resolveToSymbols(): Collection<KaSymbol> {
        return element.tryResolveSymbols()?.symbols.orEmpty()
    }

    context(session: KaSession)
    override fun getResolvedToPsi(
        referenceTargetSymbols: Collection<KaSymbol>,
    ): Collection<PsiElement> {
        val declarations = referenceTargetSymbols.flatMap { symbol ->
            when (symbol) {
                is KaSyntheticJavaPropertySymbol -> listOfNotNull(symbol.javaGetterSymbol.psi, symbol.javaSetterSymbol?.psi)
                is KaSymbol -> symbol.getPsiDeclarations()
            }
        }

        if (declarations.isEmpty()) {
            return findSampleDeclarations()
        }
        return declarations
    }

    /**
     * Finds the declarations of a `@sample` tag outside the scope of the documented declaration.
     *
     * A sample is often located in a different module that the current module does not depend on, for example in its tests.
     * The KDoc resolution by itself cannot see such a module, so this function looks up the qualified name in the indices.
     */
    private fun findSampleDeclarations(): Collection<PsiElement> {
        val link = element.parent as? KDocLink ?: return emptyList()
        val tag = link.parent as? KDocTag ?: return emptyList()
        if (tag.knownTag != KDocKnownTag.SAMPLE || tag.getSubjectLink() != link) return emptyList()

        val fqName = element.getQualifiedNameAsFqName()
        if (fqName.isRoot) return emptyList()
        val shortName = fqName.shortName().asString()
        val project = element.project
        if (DumbService.isDumb(project)) return emptyList()
        val scope = KotlinSourceFilterScope.projectAndLibrarySources(GlobalSearchScope.allScope(project), project)
        val functions = KotlinFunctionShortNameIndex[shortName, project, scope]
        val classes = KotlinClassShortNameIndex[shortName, project, scope]
        return (functions + classes).filter { it.fqName == fqName }
    }

    override fun isReferenceToImportAlias(alias: KtImportAlias): Boolean {
        return super<KaBaseReference>.isReferenceToImportAlias(alias)
    }

    class Provider : KotlinPsiReferenceProviderContributor<KDocName> {
        override val elementClass: Class<KDocName>
            get() = KDocName::class.java

        override val referenceProvider: KotlinPsiReferenceProviderContributor.ReferenceProvider<KDocName>
            get() = { listOf(KaBaseKDocReference(it)) }
    }
}
