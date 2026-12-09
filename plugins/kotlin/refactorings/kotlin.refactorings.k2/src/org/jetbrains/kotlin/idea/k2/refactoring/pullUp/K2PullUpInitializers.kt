// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.pullUp

import com.intellij.psi.PsiElement
import com.intellij.refactoring.util.RefactoringUtil
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.KaExplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.simple
import org.jetbrains.kotlin.analysis.api.resolution.single
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.resolution.variable
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPackageSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.containingDeclaration
import org.jetbrains.kotlin.analysis.api.symbols.sourcePsi
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.idea.base.psi.addMemberDeclaration
import org.jetbrains.kotlin.idea.base.psi.getOrCreateClassBody
import org.jetbrains.kotlin.idea.codeinsight.utils.resolveExpression
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.K2SemanticMatcher.isSemanticMatch
import org.jetbrains.kotlin.idea.util.isBackingFieldRequired
import org.jetbrains.kotlin.idea.util.resolveSuccessfulExpressionCall
import org.jetbrains.kotlin.idea.util.resolveSuccessfulExpressionSymbol
import org.jetbrains.kotlin.idea.util.tryResolveExpressionCall
import org.jetbrains.kotlin.psi.KtAnonymousInitializer
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReferenceExpression
import org.jetbrains.kotlin.psi.KtSecondaryConstructor
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtSuperExpression
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.KtVisitor
import org.jetbrains.kotlin.psi.psiUtil.allChildren
import org.jetbrains.kotlin.psi.psiUtil.asAssignment
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/**
 * The analysis of the property initializers for a pull up to a Kotlin class: which assignment of a moved property goes to the target
 * constructor, and which constructor parameters the target constructor gets for it. The legacy helper and the ModPlan analysis share it.
 * The tables are [targetToSourceConstructors] and [targetConstructorToPropertyInitializerInfoMap].
 *
 * For example:
 * ```kotlin
 * class B: A { val n: Int; constructor(a: Int) { n = a + 1 } }
 * ```
 * gives the target constructor `A` the parameter `a` and the statement `n = a + 1`:
 * ```kotlin
 * open class A(a: Int) { val n: Int; init { n = a + 1 } }
 * class B: A { constructor(a: Int) : super(a) {} }
 * ```
 */
internal class K2PullUpInitializers(private val data: K2PullUpData) {
    /**
     * Whether the expression reads only what the target class can see: a parameter, a top level declaration, a member of the target or of
     * its super classes, or a moved property. A member that stays in the source class makes the expression not movable.
     *
     * For example, the statement `n = a + 1` is movable, because `a` is a parameter of the constructor.
     */
    private fun KtExpression.isMovable(): Boolean = accept(
        object : KtVisitor<Boolean, Nothing?>() {
            override fun visitKtElement(element: KtElement, arg: Nothing?): Boolean =
                element.allChildren.filterIsInstance<KtElement>().all { it.accept(this, arg) }

            override fun visitKtFile(file: KtFile, data: Nothing?): Boolean = false

            override fun visitSimpleNameExpression(expression: KtSimpleNameExpression, arg: Nothing?): Boolean = analyze(expression) {
                val resolvedCall = expression.resolveSuccessfulExpressionCall()?.simple ?: return true
                val receiverValue = resolvedCall.dispatchReceiver ?: resolvedCall.extensionReceiver
                val receiver = (receiverValue as? KaExplicitReceiverValue)?.expression
                if (receiver != null && receiver !is KtThisExpression && receiver !is KtSuperExpression) return true

                var symbol: KaDeclarationSymbol? = resolvedCall.symbol
                if (symbol is KaConstructorSymbol) {
                    symbol = symbol.containingDeclaration
                }
                // todo: local functions
                if (symbol is KaValueParameterSymbol) return true
                if (symbol is KaNamedClassSymbol && !symbol.isInner) return true
                if (symbol is KaCallableSymbol) {
                    if (symbol.sourcePsi() in propertiesToMoveInitializers) return true
                    symbol = symbol.containingDeclaration
                }
                symbol is KaPackageSymbol || isSubClassOf(
                    subClass = data.getTargetClassSymbol(),
                    superClass = symbol,
                )
            }
        }, null
    )

    /**
     * The assignment of the property in [statements] that equals [currentInitializer], the one of the earlier constructors. The first
     * constructor gives the candidate. Each statement that the move removes goes to [elementsToRemove].
     *
     * For example, `n = 1 + 2` in both constructors gives `n = 1 + 2`. The statements `n = a + 1` and `n = a*b` in two constructors
     * give null, so both stay in `B`.
     *
     * @return null if one constructor assigns another value, or if the first assignment is not movable
     */
    context(session: KaSession)
    private fun getCommonInitializer(
        currentInitializer: KtExpression?,
        statements: List<KtExpression>?,
        propertySymbol: KaPropertySymbol,
        elementsToRemove: MutableSet<KtElement>
    ): KtExpression? {
        if (statements == null) return currentInitializer

        var initializerCandidate: KtExpression? = null

        for (statement in statements) {
            statement.asAssignment()?.let {
                val lhs = KtPsiUtil.safeDeparenthesize(it.left ?: return@let)
                val receiver = (lhs as? KtQualifiedExpression)?.receiverExpression
                if (receiver != null && receiver !is KtThisExpression) return@let

                if (lhs.resolveSuccessfulExpressionSymbol() != propertySymbol) return@let

                if (initializerCandidate == null) {
                    if (currentInitializer == null) {
                        if (!statement.isMovable()) return null

                        initializerCandidate = statement
                        elementsToRemove.add(statement)
                    } else {
                        if (!statement.isSemanticMatch(currentInitializer)) return null

                        initializerCandidate = currentInitializer
                        elementsToRemove.add(statement)
                    }
                } else if (!statement.isSemanticMatch(initializerCandidate)) return null
            }
        }

        return initializerCandidate
    }

    /**
     * The common initializer of [property] over the source constructors that call [targetConstructor], and the properties and
     * parameters that it reads. The initializer in the declaration counts only for the primary constructor of the target.
     *
     * For example, `val n: Int = a + 1` of `class B(a: Int): A()` uses the parameter `a`. So `A`
     * gets the parameter `a`, and the super call becomes `A(a)`.
     */
    context(session: KaSession)
    private fun getInitializerInfo(
        property: KtProperty,
        propertySymbol: KaPropertySymbol,
        targetConstructor: KtElement,
    ): InitializerInfo? {
        val sourceConstructors = targetToSourceConstructors[targetConstructor] ?: return null
        val elementsToRemove = LinkedHashSet<KtElement>()
        val commonInitializer = sourceConstructors.fold(null as KtExpression?) { commonInitializer, constructor ->
            getCommonInitializer(commonInitializer, findConstructorStatements(constructor), propertySymbol, elementsToRemove)
        }
        if (commonInitializer == null) {
            elementsToRemove.clear()
        }

        val usedProperties = LinkedHashSet<KtProperty>()
        val usedParameters = LinkedHashSet<KtParameter>()
        val visitor = object : KtTreeVisitorVoid() {
            override fun visitSimpleNameExpression(expression: KtSimpleNameExpression) {
                val resolvedCall = expression.tryResolveExpressionCall()?.single?.variable ?: return
                val receiverValue = resolvedCall.dispatchReceiver ?: resolvedCall.extensionReceiver
                val receiver = (receiverValue as? KaExplicitReceiverValue)?.expression
                if (receiver != null && receiver !is KtThisExpression) return
                when (val target = resolvedCall.symbol.sourcePsi<KtCallableDeclaration>()) {
                    is KtParameter -> usedParameters.add(target)
                    is KtProperty -> usedProperties.add(target)
                }
            }
        }
        commonInitializer?.accept(visitor)
        if (targetConstructor == ((data.targetClass as? KtClass)?.primaryConstructor ?: data.targetClass)) {
            property.initializer?.accept(visitor)
        }

        return InitializerInfo(commonInitializer, usedProperties, usedParameters, elementsToRemove)
    }

    /**
     * The statements that run in [constructor]: the body of a secondary constructor, or the `init` blocks of a class with a primary
     * constructor.
     *
     * For example, `class B(a: Int): A() { val n: Int; init { n = a * 2 } }` gives `n = a * 2` for the class `B`.
     *
     * @return null if there are no such statements
     */
    private fun findConstructorStatements(constructor: KtElement): List<KtExpression>? {
        val statements = when (constructor) {
            is KtSecondaryConstructor -> return constructor.bodyExpression?.statements
            is KtClassOrObject -> findInitStatements(constructor)
            is KtPrimaryConstructor -> findInitStatements(constructor.getContainingClassOrObject())
            else -> emptyList()
        }
        return statements.ifEmpty { null }
    }

    private fun findInitStatements(aClass: KtClassOrObject): List<KtExpression> =
        aClass.getAnonymousInitializers().flatMap { (it.body as? KtBlockExpression)?.statements.orEmpty() }

    private val propertiesToMoveInitializers = with(data) {
        analyze(sourceClass) {
            membersToMove.filterIsInstance<KtProperty>().filter {
                isBackingFieldRequired(it)
            }
        }
    }

    /**
     * Each constructor of the target class, or the target class itself if it has no primary constructor, with the constructors of the
     * source class that call it. A call is a super type call entry or the delegation call of a secondary constructor. An interface target
     * and a Java target give no entry.
     *
     * For example, `class B: A { constructor(a: Int) {} }` gives `A` with the constructor of `B`.
     */
    val targetToSourceConstructors: LinkedHashMap<KtElement, MutableList<KtElement>> = analyze(data.sourceClass) {
        LinkedHashMap<KtElement, MutableList<KtElement>>().let { result ->
            if (!data.isInterfaceTarget && data.targetClass is KtClass) {
                result[data.targetClass.primaryConstructor ?: data.targetClass] = ArrayList()
                data.sourceClass.accept(object : KtTreeVisitorVoid() {
                    private fun processConstructorReference(expression: KtReferenceExpression, callingConstructorElement: KtElement) {
                        val symbol = expression.resolveExpression()
                        val constructorElement = symbol?.psi ?: return
                        if (constructorElement == data.targetClass || (constructorElement as? KtConstructor<*>)?.getContainingClassOrObject() == data.targetClass) {
                            result.getOrPut(constructorElement as KtElement) { ArrayList() }.add(callingConstructorElement)
                        }
                    }

                    override fun visitSuperTypeCallEntry(specifier: KtSuperTypeCallEntry) {
                        val constructorRef = specifier.calleeExpression.constructorReferenceExpression ?: return
                        val containingClass = specifier.getStrictParentOfType<KtClassOrObject>() ?: return
                        val callingConstructorElement = containingClass.primaryConstructor ?: containingClass
                        processConstructorReference(constructorRef, callingConstructorElement)
                    }

                    override fun visitSecondaryConstructor(constructor: KtSecondaryConstructor) {
                        val constructorRef = constructor.getDelegationCall().calleeExpression ?: return
                        processConstructorReference(constructorRef, constructor)
                    }
                })
            }
            result
        }
    }

    /**
     * For each target constructor of [targetToSourceConstructors]: the moved properties whose initializer moves with them, with the
     * [InitializerInfo] of each.
     */
    val targetConstructorToPropertyInitializerInfoMap = analyze(data.sourceClass) {
        LinkedHashMap<KtElement, Map<KtProperty, InitializerInfo>>().let { result ->
            for (targetConstructor in targetToSourceConstructors.keys) {
                val propertyToInitializerInfo = LinkedHashMap<KtProperty, InitializerInfo>()
                for (property in propertiesToMoveInitializers) {
                    val propertySymbol = property.symbol as? KaPropertySymbol ?: continue
                    propertyToInitializerInfo[property] = getInitializerInfo(property, propertySymbol, targetConstructor) ?: continue
                }
                // A property that reads a property with no entry leaves the table, and so does each property that reads it.
                // For example:
                //   val y: Int = 4                          // stays in B, so it has no entry
                //   val b: Int = x + y                      // reads y, so b leaves the table
                //   constructor(p: Int) { n = a + b - p }   // reads b, so the statement stays in the constructor of B
                val unmovableProperties = RefactoringUtil.transitiveClosure(object : RefactoringUtil.Graph<KtProperty> {
                    override fun getVertices(): MutableSet<KtProperty> = propertyToInitializerInfo.keys
                    override fun getTargets(source: KtProperty): Set<KtProperty>? = propertyToInitializerInfo[source]?.usedProperties
                }) { !propertyToInitializerInfo.containsKey(it) }

                propertyToInitializerInfo.keys.removeAll(unmovableProperties)
                result[targetConstructor] = propertyToInitializerInfo
            }
            result
        }
    }
}

/**
 * @param initializer the statement that moves to the target constructor; null if the property has none to move
 * @param usedProperties the properties that the initializer reads, for the order of the moved statements
 * @param usedParameters the constructor parameters that the initializer reads: the target constructor gets each of them
 * @param elementsToRemove the assignments that the move removes from the source constructors
 */
internal data class InitializerInfo(
    val initializer: KtExpression?,
    val usedProperties: Set<KtProperty>,
    val usedParameters: Set<KtParameter>,
    val elementsToRemove: Set<KtElement>,
)

/**
 * The initializer of one moved property, and the parameters that the target constructor gets for it.
 *
 * @param addedParameters the parameters of [info] that no earlier property of the same target constructor added
 */
internal class MovedInitializer(val info: InitializerInfo, val addedParameters: List<KtParameter>)

/**
 * @return the initializers of one target constructor in the order of the move: a property goes before the properties whose initializer
 * reads it. Two properties can read one parameter: `n = a + 1` and `m = a * 2` give `A(a: Int)`, not `A(a: Int, a: Int)`.
 */
internal fun orderMovedInitializers(propertyToInitializerInfo: Map<KtProperty, InitializerInfo>): List<MovedInitializer> {
    val properties = propertyToInitializerInfo.keys.sortedWith(
        Comparator { property1, property2 ->
            val info1 = propertyToInitializerInfo.getValue(property1)
            val info2 = propertyToInitializerInfo.getValue(property2)
            when {
                property2 in info1.usedProperties -> -1
                property1 in info2.usedProperties -> 1
                else -> 0
            }
        })
    val passedParameters = HashSet<KtParameter>()
    return properties.map { property ->
        val info = propertyToInitializerInfo.getValue(property)
        MovedInitializer(info, info.usedParameters.filter { passedParameters.add(it) })
    }
}

/** @return the last `init` block of the class, or a new one at the end of the body */
internal fun KtClassOrObject.getOrCreateClassInitializer(): KtAnonymousInitializer {
    getOrCreateClassBody().declarations.lastOrNull { it is KtAnonymousInitializer }?.let { return it as KtAnonymousInitializer }
    return addMemberDeclaration(KtPsiFactory(project).createAnonymousInitializer())
}

/**
 * @return the block that gets the moved statements: an `init` block for a class or a primary constructor, and the body of a secondary
 * constructor. It creates the block if there is none.
 */
internal fun KtElement.getConstructorBodyBlock(): KtBlockExpression? = when (this) {
    is KtClassOrObject -> {
        getOrCreateClassInitializer().body
    }

    is KtPrimaryConstructor -> {
        getContainingClassOrObject().getOrCreateClassInitializer().body
    }

    is KtSecondaryConstructor -> {
        bodyExpression ?: add(KtPsiFactory(project).createEmptyBody())
    }

    else -> null
} as? KtBlockExpression

/**
 * Adds [statement] after the last statement of [body], on its own line.
 *
 * For example, `m = a * 2` and `init { n = a + 1 }` give `init { n = a + 1` and `m = a * 2 }` on two lines, not `n = a + 1m = a * 2`.
 */
internal fun addInitializerStatement(body: KtBlockExpression, statement: PsiElement) {
    val lastStatement = body.statements.lastOrNull()
    val addedStatement = body.addAfter(statement, lastStatement ?: body.lBrace!!)
    if (lastStatement != null) {
        body.addBefore(KtPsiFactory(body.project).createNewLine(), addedStatement)
    }
}

/** @return the only super type entry with a call, such as `A(1)` of `class B : A(1), I`; null if there is none or more than one */
internal fun KtClassOrObject.getDelegatorToSuperCall(): KtSuperTypeCallEntry? {
    return superTypeListEntries.singleOrNull { it is KtSuperTypeCallEntry } as? KtSuperTypeCallEntry
}
