// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.pullUp

import com.intellij.ide.highlighter.JavaFileType
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.memberPullUp.JavaPullUpHelper
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.idea.base.analysis.api.utils.shortenReferences
import org.jetbrains.kotlin.idea.base.psi.addSuperType
import org.jetbrains.kotlin.idea.base.psi.appendParameter
import org.jetbrains.kotlin.idea.base.psi.appendValueArgument
import org.jetbrains.kotlin.idea.base.psi.convertImplicitDelegationCallToExplicit
import org.jetbrains.kotlin.idea.base.psi.getOrCreateCompanionObject
import org.jetbrains.kotlin.idea.base.psi.getOrCreatePrimaryConstructor
import org.jetbrains.kotlin.idea.base.psi.insertValueArgumentAfter
import org.jetbrains.kotlin.idea.base.psi.removeModifierKeyword
import org.jetbrains.kotlin.idea.base.psi.removeSuperType
import org.jetbrains.kotlin.idea.base.psi.replaced
import org.jetbrains.kotlin.idea.base.psi.setCallableTypeReference
import org.jetbrains.kotlin.idea.base.psi.setParameterTypeReference
import org.jetbrains.kotlin.idea.base.util.reformatted
import org.jetbrains.kotlin.idea.refactoring.deleteWithCompanion
import org.jetbrains.kotlin.idea.refactoring.pullUp.addMemberToTarget
import org.jetbrains.kotlin.idea.refactoring.pullUp.doAddCallableMember
import org.jetbrains.kotlin.idea.refactoring.pullUp.makeAbstract
import org.jetbrains.kotlin.idea.refactoring.removeOverrideModifier
import org.jetbrains.kotlin.idea.refactoring.rename.KotlinRenameRefactoringSupport
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtSecondaryConstructor
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry
import org.jetbrains.kotlin.psi.KtSuperTypeListEntry
import org.jetbrains.kotlin.psi.psiUtil.anyDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.parameterIndex
import org.jetbrains.kotlin.psi.psiUtil.startOffset

/**
 * The decisions of the Kotlin pull up that the write needs. The analysis takes them on the physical PSI. They hold indexes into the
 * elements of the edit, texts and values, and no PSI.
 *
 * @param sourceIndex the place of the source class among the edited elements
 * @param targetIndex the place of the target class among the edited elements: a Kotlin class, or a Java class
 * @param superCallModel the super call of a Kotlin source class, if a constructor parameter moves to a Kotlin target; the write copies it
 * @param addedJavaImports the import statements that a Java target file gets, each at the place that the shortening gave it
 */
internal data class KotlinPullUpWrite(
    val sourceIndex: Int,
    val targetIndex: Int,
    val members: List<KotlinMemberWrite>,
    val initializations: List<KotlinConstructorInitialization>,
    val superCallModel: SuperCallModel?,
    val addedJavaImports: List<JavaImportWrite>,
)

/**
 * An import statement of a Java target file.
 *
 * @param position the place of the statement in the import list after the write. The positions grow, so each insert keeps the place of
 * the earlier ones. For example, `import com.a.B;` goes before `import org.x.Y;` at position 0, as the legacy shortening puts it.
 */
internal data class JavaImportWrite(val position: Int, val text: String)

internal sealed interface KotlinMemberWrite {
    /**
     * A super interface of the source class that the target class inherits instead.
     *
     * @param entryIndex the place of the entry in the super type list of the source class
     * @param addedEntryText the entry that the target gets, with qualified names that the write shortens; null if the target inherits the
     * interface already
     */
    data class SuperType(val entryIndex: Int, val addedEntryText: String?) : KotlinMemberWrite

    /**
     * A function, a property, a constructor parameter or a class of the source class.
     *
     * @param memberIndex the place of the member among the edited elements
     * @param visibilityChanges the changes that the legacy `setCorrectVisibility` makes before the move
     * @param clashingSuperIndex the place of the abstract member of the target that the moved member replaces; -1 if there is none
     * @param removesOverride whether the moved member loses `override`, because it overrides nothing in the target
     * @param renderedType the type that an abstract member gets when its declaration has none, with qualified names: `val x = 1`
     * becomes `val x: kotlin.Int`, and the write shortens it
     */
    data class Declaration(
        val memberIndex: Int,
        val removesPublic: Boolean,
        val visibilityChanges: List<KotlinVisibilityChange>,
        val clashingSuperIndex: Int,
        val isCompanionMember: Boolean,
        val isToAbstract: Boolean,
        val removesOverride: Boolean,
        val renderedType: String?,
    ) : KotlinMemberWrite

    /**
     * A super interface of the source class that a Java target class inherits instead.
     *
     * @param entryIndex the place of the entry in the super type list of the source class
     * @param addedTypeText the type that the target gets, as `implements` or `extends` text;
     * null if the target inherits the interface already
     */
    data class JavaSuperType(val entryIndex: Int, val addedTypeText: String?) : KotlinMemberWrite

    /**
     * A function or a property of the source class that becomes a member of a Java target class.
     *
     * @param memberIndex the place of the member among the edited elements
     * @param visibilityChanges the changes that the legacy `setCorrectVisibility` makes to the Kotlin member before the move
     * @param javaText the Java member, with the shortened types and with no `static`
     * @param isStatic whether the field is static: the write sets `static` after the insert, as the legacy code does
     * @param makesTargetAbstract whether the target class becomes `abstract`
     * @param constructor the change of the constructor of the target for a constructor property; null for another member
     */
    data class JavaDeclaration(
        val memberIndex: Int,
        val removesPublic: Boolean,
        val visibilityChanges: List<KotlinVisibilityChange>,
        val javaText: String,
        val isField: Boolean,
        val isStatic: Boolean,
        val makesTargetAbstract: Boolean,
        val constructor: JavaConstructorWrite?,
    ) : KotlinMemberWrite
}

/**
 * The constructor of a Java target class that gets a parameter for a constructor property of the source class, and the new argument of
 * the super call of the source.
 *
 * @param constructorIndex the place of the constructor among the edited elements; -1 if the target has no constructor, so this
 * member or an earlier one adds it
 * @param createsConstructor whether this member adds the constructor
 * @param parameterIndex the place of the new parameter in the constructor
 * @param parameterText the new parameter, with the shortened annotation
 * @param statementText the statement that sets the field
 * @param superCall how the call of the super constructor gets the argument; null if there is none to change
 */
internal data class JavaConstructorWrite(
    val constructorIndex: Int,
    val createsConstructor: Boolean,
    val parameterIndex: Int,
    val parameterText: String,
    val statementText: String,
    val superCall: KotlinSuperCallChange?,
)

/**
 * The new argument of the super constructor call of the source class.
 *
 * @param entryPosition the place of the super type entry in the list of the source class
 * @param needsExplicitCall whether the entry has no argument list yet
 * @param insertAfterIndex the place of the argument that the new one follows, in the list at the time of the move; -1 appends
 */
internal data class KotlinSuperCallChange(
    val entryPosition: Int,
    val needsExplicitCall: Boolean,
    val insertAfterIndex: Int,
    val argumentName: String?,
    val parameterName: String,
)

/**
 * The properties that the target constructor initializes after the pull up.
 *
 * @param constructorIndex the target constructor, or the target class if it has no primary constructor
 * @param callerIndexes the constructors and classes of the source that call it
 */
internal data class KotlinConstructorInitialization(
    val constructorIndex: Int,
    val callerIndexes: List<Int>,
    val properties: List<KotlinPropertyInitialization>,
)

/**
 * @param initializerIndex the place of the initializer statement in the source constructor; -1 if there is none
 * @param removedIndexes the places of the statements that the move removes from the source constructors
 */
internal data class KotlinPropertyInitialization(
    val addedParameters: List<KotlinAddedParameter>,
    val initializerIndex: Int,
    val removedIndexes: List<Int>,
)

/** @param typeText the type of the new parameter, with qualified names that the write shortens */
internal data class KotlinAddedParameter(val parameterIndex: Int, val parameterName: String, val typeText: String)

/**
 * The write of the pull up, on the copies of the edit.
 *
 * For a Kotlin target class it runs the steps of `K2PullUpHelper.move` that follow the decisions of [write]. The marks resolve the
 * physical members of [physicalElements]. The insert, the marks applied, the shortening and the drop of `override` change the target copy.
 * The write does not analyze the source copy: the analysis of a copy of another file sees the physical source, not the copy.
 *
 * For a Java target class it inserts the texts of [write], and it analyzes nothing.
 *
 * @param physicalElements the elements of the analysis, at the places of [copies]; the engine does not change them while it builds the
 * command
 */
internal fun writeKotlinPullUp(copies: List<PsiElement>, physicalElements: List<PsiElement>, write: KotlinPullUpWrite) {
    val sourceClass = copies[write.sourceIndex] as KtClassOrObject
    val psiFactory = KtPsiFactory(sourceClass.project)
    val target = copies[write.targetIndex]
    if (target is KtClass) {
        writeKotlinMembers(copies, physicalElements, write, sourceClass, target, psiFactory)
        writeInitializations(copies, write.initializations, psiFactory)
    } else {
        writeJavaMembers(copies, write, sourceClass, target as PsiClass, psiFactory)
        writeJavaImports(target, write.addedJavaImports)
    }
}

/**
 * Moves the members to a Kotlin target class, in the order of the members. A moved super interface leaves the source last, because the
 * positions of the super calls are the ones before the write. For example, the call `A()` is at position 1 of `: I, A()`, and `I` moves too:
 * ```kotlin
 * class B(val n: Int) : I, A()     // before
 * class B(n: Int) : A(n)           // after: the argument is written first, then `I` goes
 * ```
 */
private fun writeKotlinMembers(
    copies: List<PsiElement>,
    physicalElements: List<PsiElement>,
    write: KotlinPullUpWrite,
    sourceClass: KtClassOrObject,
    targetClass: KtClass,
    psiFactory: KtPsiFactory,
) {
    val declarations = write.members.filterIsInstance<KotlinMemberWrite.Declaration>()
    val data = K2PullUpData(
        physicalElements[write.sourceIndex] as KtClassOrObject,
        physicalElements[write.targetIndex] as KtClass,
        declarations.map { physicalElements[it.memberIndex] as KtNamedDeclaration }.sortedBy { it.startOffset },
    )
    val superCallModel = write.superCallModel?.copyModel()
    val movedMembers = ArrayList<KtNamedDeclaration>()
    for (member in write.members) {
        when (member) {
            is KotlinMemberWrite.SuperType -> {
                member.addedEntryText?.let { shortenReferences(targetClass.addSuperType(psiFactory.createSuperTypeEntry(it))) }
            }

            is KotlinMemberWrite.Declaration -> {
                movedMembers += moveDeclaration(copies, physicalElements, member, data, superCallModel, sourceClass, targetClass, psiFactory)
            }

            else -> {}
        }
    }
    // A needless `override` of a moved member goes away after all moves, as the legacy processor calls `postProcessMember` after them.
    for (movedMember in movedMembers) {
        if (movedMember is KtProperty || movedMember is KtNamedFunction || movedMember is KtClassOrObject) {
            KotlinRenameRefactoringSupport.getInstance().dropOverrideKeywordIfNecessary(movedMember)
        }
    }
    for (member in write.members.filterIsInstance<KotlinMemberWrite.SuperType>()) {
        sourceClass.removeSuperType(copies[member.entryIndex] as KtSuperTypeListEntry)
    }
}

/** Writes the members of a Java target class. The super calls go first, as [writeKotlinMembers] tells. */
private fun writeJavaMembers(
    copies: List<PsiElement>,
    write: KotlinPullUpWrite,
    sourceClass: KtClassOrObject,
    targetClass: PsiClass,
    psiFactory: KtPsiFactory,
) {
    for (member in write.members) {
        (member as? KotlinMemberWrite.JavaDeclaration)?.constructor?.superCall?.let { writeSuperCall(sourceClass, it, psiFactory) }
    }
    for (member in write.members) {
        when (member) {
            is KotlinMemberWrite.JavaSuperType -> writeJavaSuperType(copies, member, sourceClass, targetClass)
            is KotlinMemberWrite.JavaDeclaration -> writeJavaDeclaration(copies, member, targetClass)
            else -> {}
        }
    }
}

private fun writeJavaSuperType(
    copies: List<PsiElement>,
    member: KotlinMemberWrite.JavaSuperType,
    sourceClass: KtClassOrObject,
    targetClass: PsiClass,
) {
    sourceClass.removeSuperType(copies[member.entryIndex] as KtSuperTypeListEntry)
    member.addedTypeText?.let { addJavaSuperType(targetClass, it) }
}

/** Inserts the Java member as text. The target gets `static` after the insert, because a static field would go first in the class. */
private fun writeJavaDeclaration(
    copies: List<PsiElement>,
    write: KotlinMemberWrite.JavaDeclaration,
    targetClass: PsiClass,
) {
    val member = copies[write.memberIndex] as KtNamedDeclaration
    applyVisibilityChanges(member, write.removesPublic, write.visibilityChanges)

    val elementFactory = JavaPsiFacade.getElementFactory(targetClass.project)
    if (write.isField) {
        val field = targetClass.add(elementFactory.createFieldFromText(write.javaText, null)) as PsiField
        if (write.isStatic) {
            field.modifierList?.setModifierProperty(PsiModifier.STATIC, true)
        }
    } else {
        targetClass.add(elementFactory.createMethodFromText(write.javaText, null))
    }
    if (write.makesTargetAbstract) {
        targetClass.modifierList?.setModifierProperty(PsiModifier.ABSTRACT, true)
    }
    // A constructor property keeps its parameter with no `val`, and the other members leave the source. For
    // example:
    //   abstract class B(val n: Int, val s: String, val b: Boolean): A(1)    // before
    //   abstract class B(n: Int, s: String, val b: Boolean): A(1, n, s)      // after
    val constructorWrite = write.constructor
    if (member is KtParameter && constructorWrite != null) {
        writeJavaConstructor(copies, constructorWrite, targetClass)
        removeConstructorPropertyKeywords(member)
    } else {
        removeMemberMovedToJavaClass(member)
    }
}

/**
 * Adds the parameter and the assignment to the constructor of the target, and the constructor first if the target has none.
 *
 * For example, the pull up moves `n` and `s` to the Java class `A`:
 * ```java
 * A(int a) {
 * }
 * ```
 * becomes
 * ```java
 * A(int a, int n, @NotNull String s) {
 *     this.n = n;
 *     this.s = s;
 * }
 * ```
 * If the class `A` has no constructor, the first property `n` adds the constructor. The second property `s` finds it as the only
 * constructor, and the result is `A(int n, @NotNull String s)`.
 */
private fun writeJavaConstructor(copies: List<PsiElement>, write: JavaConstructorWrite, targetClass: PsiClass) {
    val elementFactory = JavaPsiFacade.getElementFactory(targetClass.project)
    val constructor = when {
        write.createsConstructor -> JavaPullUpHelper.addConstructor(targetClass)
        write.constructorIndex >= 0 -> copies[write.constructorIndex] as PsiMethod
        else -> targetClass.constructors.single()
    }
    val parameter = elementFactory.createParameterFromText(write.parameterText, constructor)
    val parameters = constructor.parameterList.parameters
    if (write.parameterIndex < parameters.size) {
        constructor.parameterList.addBefore(parameter, parameters[write.parameterIndex])
    } else {
        constructor.parameterList.add(parameter)
    }
    constructor.body!!.add(elementFactory.createStatementFromText(write.statementText, constructor))
}

/**
 * Adds each statement as parsed text, at its place in the import list.
 * The import list of the copy keeps the blank line after the first import in the write of the engine.
 *
 * For example, the target has `import java.util.List;`, and the import of `NotNull` has position 0:
 * ```java
 * import org.jetbrains.annotations.NotNull;
 *
 * import java.util.List;
 * ```
 */
private fun writeJavaImports(targetClass: PsiClass, imports: List<JavaImportWrite>) {
    val importList = (targetClass.containingFile as? PsiJavaFile)?.importList ?: return
    val fileFactory = PsiFileFactory.getInstance(targetClass.project)
    for (import in imports) {
        val parsed = fileFactory.createFileFromText("_Imports.java", JavaFileType.INSTANCE, import.text) as PsiJavaFile
        val statement = parsed.importList!!.allImportStatements.single()
        val next = importList.allImportStatements.getOrNull(import.position)
        if (next == null) {
            importList.add(statement)
        } else {
            importList.addBefore(statement, next)
        }
    }
}

/**
 * Moves one member, as `K2PullUpHelper.move` does. The marks resolve the physical member and go to its copy, so the physical member gets
 * no user data. The copy goes into the target, and the marks give its references there, with the shortened names and the imports.
 *
 * For example, `fun foo(x: Helper) = x` of `class Child : Base()` goes to `Base` in another file: `Base` gets the same text and the import
 * `helper.Helper`.
 *
 * @return the member in the target
 */
private fun moveDeclaration(
    copies: List<PsiElement>,
    physicalElements: List<PsiElement>,
    write: KotlinMemberWrite.Declaration,
    data: K2PullUpData,
    superCallModel: SuperCallModel?,
    sourceClass: KtClassOrObject,
    targetClass: KtClass,
    psiFactory: KtPsiFactory,
): KtNamedDeclaration {
    val physicalMember = physicalElements[write.memberIndex] as KtNamedDeclaration
    val member = copies[write.memberIndex] as KtNamedDeclaration
    applyVisibilityChanges(member, write.removesPublic, write.visibilityChanges)

    val memberCopy = physicalMember.copy() as KtNamedDeclaration
    val physicalTarget = data.targetClass as KtClass
    analyze(data.sourceClass) {
        val markTarget = { element: KtElement -> PsiTreeUtil.findSameElementInCopy(element, physicalMember, memberCopy)!! }
        markElements(
            physicalMember, data.sourceClass, physicalTarget, data.getSourceToTargetClassSubstitutor(), markTarget, data.membersToMove,
        )
        markTypeReferences(physicalMember, markTarget)
    }
    applyVisibilityChanges(memberCopy, write.removesPublic, write.visibilityChanges)

    var isParameterMoved = false
    val movedMember = if (physicalMember is KtCallableDeclaration && memberCopy is KtCallableDeclaration) {
        if (write.removesOverride) {
            memberCopy.removeOverrideModifier()
        }
        val originalIsAbstract = physicalMember.hasModifier(KtTokens.ABSTRACT_KEYWORD)
        val classToAddTo = if (write.isCompanionMember) {
            targetClass.getOrCreateCompanionObject()
        } else {
            targetClass
        }
        val clashingSuper = if (write.clashingSuperIndex >= 0) {
            copies[write.clashingSuperIndex] as KtCallableDeclaration
        } else {
            null
        }
        val added: KtCallableDeclaration
        if (write.isToAbstract) {
            // An abstract member gets the rendered type and loses the body. The source keeps it as an `override`. For example:
            //   val foo8: Int = 1              // in B
            //   abstract val foo8: Int         // in A; B keeps `override val foo8: Int = 1`
            // A comment after the member in the target gets a new line between them.
            if (!originalIsAbstract) {
                write.renderedType?.let { memberCopy.setCallableTypeReference(psiFactory.createType(it)) }
                makeAbstract(memberCopy, targetClass)
            }
            added = doAddCallableMember(memberCopy, clashingSuper, classToAddTo)
            if (physicalMember.typeReference == null) {
                added.typeReference?.let(::shortenReferences)
            }
            if (added.nextSibling?.anyDescendantOfType<PsiComment>() == true) {
                added.parent.addAfter(psiFactory.createNewLine(), added)
            }
        } else {
            // Another member moves with its body. A companion member goes to the companion of the target.
            added = doAddCallableMember(memberCopy, clashingSuper, classToAddTo)
            if (physicalMember is KtParameter && added is KtParameter) {
                // A constructor parameter becomes a parameter of the target constructor, and the super call gets the argument.
                // For example, `class B(val s: String, val b: Boolean) : A(1)` gives `A(n: Int, val s: String, val b: Boolean)`
                // and `A(1, s, b)`.
                isParameterMoved = true
                superCallModel?.let { writeSuperCall(sourceClass, moveToSuperCall(it, physicalMember, added.parameterIndex()), psiFactory) }
            }
        }

        // A member of an interface is abstract with no modifier: `abstract fun bar(s: String)` becomes
        // `fun bar(s: String)`. An abstract member in a class makes the class abstract: `open class A` becomes `abstract class A`.
        if (originalIsAbstract && data.isInterfaceTarget) {
            added.removeModifierKeyword(KtTokens.ABSTRACT_KEYWORD)
        }
        if (added.hasModifier(KtTokens.ABSTRACT_KEYWORD)) {
            targetClass.makeAbstract()
        }
        added
    } else {
        if (data.isInterfaceTarget) {
            memberCopy.removeModifierKeyword(KtTokens.INNER_KEYWORD)
        }
        addMemberToTarget(memberCopy, targetClass)
    }

    // The marks of the copy become references of the target here, and the shortening adds the imports to the target file.
    movedMember.modifierList?.reformatted()
    applyMarking(movedMember, targetClass)
    rebindTypeReferences(movedMember, data.membersToMove)

    // What stays in the source:
    // 1. An abstract member: the source keeps it as an `override`, as `override val foo8: Int = 1`.
    // 2. A constructor parameter: the parameter stays with no `val`, as `i: Int` of `class B(val i: Int)`.
    // 3. Another member goes, and so does a companion object that it leaves empty.
    when {
        write.isToAbstract -> removeOriginalMemberOrAddOverride(member as KtCallableDeclaration)
        isParameterMoved -> removeConstructorPropertyKeywords(member as KtParameter)
        else -> member.deleteWithCompanion()
    }
    return movedMember
}

/**
 * Adds the argument of a moved constructor parameter to the super call of the source, as [moveToSuperCall] decided it. An entry with no
 * parentheses gets them first.
 *
 * For example, `A(s = "2", n = 1)` of `class B(val i: Int)` becomes `A(s = "2", i = i, n = 1)`.
 */
private fun writeSuperCall(sourceClass: KtClassOrObject, change: KotlinSuperCallChange, psiFactory: KtPsiFactory) {
    val entry = sourceClass.superTypeListEntries[change.entryPosition]
    val superCall = if (change.needsExplicitCall) {
        entry.replaced(psiFactory.createSuperTypeCallEntry("${entry.text}()"))
    } else {
        entry as KtSuperTypeCallEntry
    }
    val argumentList = superCall.valueArgumentList!!
    val newArgument = psiFactory.createArgument(
        psiFactory.createExpression(change.parameterName),
        change.argumentName?.let { Name.identifier(it) },
    )
    if (change.insertAfterIndex < 0) {
        argumentList.appendValueArgument(newArgument)
    } else {
        argumentList.insertValueArgumentAfter(newArgument, argumentList.arguments[change.insertAfterIndex])
    }
}

/**
 * Moves the initializer statements to the target constructors, with the parameters that they read.
 *
 * For example:
 * ```kotlin
 * class B: A { val n: Int; constructor(a: Int) { n = a + 1 } }    // before
 * open class A(a: Int) { val n: Int; init { n = a + 1 } }         // after
 * class B: A { constructor(a: Int) : super(a) {} }
 * ```
 */
private fun writeInitializations(
    copies: List<PsiElement>,
    initializations: List<KotlinConstructorInitialization>,
    psiFactory: KtPsiFactory,
) {
    for (initialization in initializations) {
        val constructorElement = copies[initialization.constructorIndex] as KtElement
        for (property in initialization.properties) {
            addUsedParameters(copies, constructorElement, initialization, property, psiFactory)
            if (property.initializerIndex >= 0) {
                val body = constructorElement.getConstructorBodyBlock()
                if (body != null) addInitializerStatement(body, copies[property.initializerIndex])
            }
            property.removedIndexes.forEach { copies[it].delete() }
        }
    }
}

private fun addUsedParameters(
    copies: List<PsiElement>,
    constructorElement: KtElement,
    initialization: KotlinConstructorInitialization,
    property: KotlinPropertyInitialization,
    psiFactory: KtPsiFactory,
) {
    if (property.addedParameters.isEmpty()) return
    val constructor: KtConstructor<*> = when (constructorElement) {
        is KtConstructor<*> -> constructorElement
        is KtClass -> constructorElement.getOrCreatePrimaryConstructor()
        else -> return
    }
    with(constructor.getValueParameterList()!!) {
        for (added in property.addedParameters) {
            val newParameter = appendParameter(copies[added.parameterIndex] as KtParameter)
            newParameter.setParameterTypeReference(psiFactory.createType(added.typeText))
            newParameter.typeReference?.let(::shortenReferences)
        }
    }
    // Each caller of the target constructor passes the new arguments. A secondary constructor with no delegation call gets an explicit
    // one first: `constructor(a: Int)` becomes `constructor(a: Int) : super(a)`.
    for (callerIndex in initialization.callerIndexes) {
        val superCall: KtCallElement? = when (val caller = copies[callerIndex]) {
            is KtClassOrObject -> caller.getDelegatorToSuperCall()
            is KtPrimaryConstructor -> caller.getContainingClassOrObject().getDelegatorToSuperCall()
            is KtSecondaryConstructor -> {
                if (caller.hasImplicitDelegationCall()) {
                    caller.convertImplicitDelegationCallToExplicit(false)
                } else {
                    caller.getDelegationCall()
                }
            }

            else -> null
        }
        superCall?.valueArgumentList?.let { arguments ->
            for (added in property.addedParameters) {
                arguments.appendValueArgument(psiFactory.createArgument(psiFactory.createExpression(added.parameterName)))
            }
        }
    }
}
