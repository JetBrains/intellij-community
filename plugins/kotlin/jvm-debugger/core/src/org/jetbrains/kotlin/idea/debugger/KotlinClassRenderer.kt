// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

// The package directive doesn't match the file location to prevent API breakage
package org.jetbrains.kotlin.idea.debugger

import com.intellij.debugger.DebuggerContext
import com.intellij.debugger.JavaDebuggerBundle
import com.intellij.debugger.engine.DebuggerManagerThreadImpl
import com.intellij.debugger.engine.DebuggerUtils
import com.intellij.debugger.engine.FieldVisibilityProvider
import com.intellij.debugger.engine.JVMNameUtil
import com.intellij.debugger.engine.evaluation.EvaluateException
import com.intellij.debugger.engine.evaluation.EvaluationContext
import com.intellij.debugger.engine.evaluation.EvaluationContextImpl
import com.intellij.debugger.impl.DebuggerUtilsAsync
import com.intellij.debugger.impl.instanceOf
import com.intellij.debugger.settings.NodeRendererSettings
import com.intellij.debugger.ui.impl.watch.NodeDescriptorFactoryImpl
import com.intellij.debugger.ui.impl.watch.ValueDescriptorImpl
import com.intellij.debugger.ui.tree.DebuggerTreeNode
import com.intellij.debugger.ui.tree.DescriptorWithParentObject
import com.intellij.debugger.ui.tree.FieldDescriptor
import com.intellij.debugger.ui.tree.NodeDescriptorFactory
import com.intellij.debugger.ui.tree.NodeManager
import com.intellij.debugger.ui.tree.ValueDescriptor
import com.intellij.debugger.ui.tree.render.ChildrenBuilder
import com.intellij.debugger.ui.tree.render.ClassRenderer
import com.intellij.debugger.ui.tree.render.DescriptorLabelListener
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.project.Project
import com.intellij.psi.CommonClassNames
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiModifier
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.util.IncorrectOperationException
import com.sun.jdi.ArrayType
import com.sun.jdi.ClassType
import com.sun.jdi.Field
import com.sun.jdi.Method
import com.sun.jdi.ObjectReference
import com.sun.jdi.ReferenceType
import com.sun.jdi.Type
import com.sun.jdi.Value
import org.jetbrains.kotlin.idea.debugger.base.util.decodeValueClassVariableName
import org.jetbrains.kotlin.idea.debugger.base.util.isLateinitVariableGetter
import org.jetbrains.kotlin.idea.debugger.base.util.isSimpleGetter
import org.jetbrains.kotlin.idea.debugger.base.util.safeFields
import org.jetbrains.kotlin.idea.debugger.base.util.safeType
import org.jetbrains.kotlin.idea.debugger.base.util.valueClassVariableNameOrSelf
import org.jetbrains.kotlin.idea.debugger.core.KotlinDebuggerCoreBundle
import org.jetbrains.kotlin.idea.debugger.core.KotlinMetadataCacheService
import org.jetbrains.kotlin.idea.debugger.core.isInKotlinSources
import org.jetbrains.kotlin.idea.debugger.core.isInKotlinSourcesAsync
import org.jetbrains.kotlin.idea.debugger.core.underlyingValueClassFqName
import org.jetbrains.kotlin.idea.debugger.core.render.GetterDescriptor
import org.jetbrains.kotlin.idea.debugger.core.render.isBoxedUnsignedArrayType
import org.jetbrains.kotlin.idea.debugger.core.render.isUnsignedNumberType
import org.jetbrains.kotlin.idea.debugger.core.stackFrame.KotlinFieldData
import org.jetbrains.kotlin.idea.debugger.core.stackFrame.ValueClassFieldData
import org.jetbrains.kotlin.idea.debugger.core.stackFrame.capturedValueName
import org.jetbrains.kotlin.idea.debugger.core.stackFrame.needsKotlinSourceName
import org.jetbrains.kotlin.load.java.JvmAbi
import java.util.concurrent.CompletableFuture
import java.util.function.Function
import kotlin.metadata.KmProperty
import kotlin.metadata.isNotDefault
import kotlin.metadata.jvm.JvmMethodSignature
import kotlin.metadata.jvm.KotlinClassMetadata
import kotlin.metadata.jvm.getterSignature

open class KotlinClassRenderer : ClassRenderer() {
    init {
        setIsApplicableChecker(Function { type: Type? ->
            // An unsigned number and an unsigned array have their own renderers, see `KotlinUnsignedNumberRenderer` and `KotlinBoxedUnsignedArrayRenderer`
            if (type is ReferenceType && type !is ArrayType && !type.canBeRenderedBetterByPlatformRenderers() && !type.isUnsignedNumberType() &&
                !type.isBoxedUnsignedArrayType()
            ) {
                return@Function type.isInKotlinSourcesAsync()
            }
            CompletableFuture.completedFuture(false)
        })
    }

    override fun buildChildren(value: Value?, builder: ChildrenBuilder, evaluationContext: EvaluationContext) {
        DebuggerManagerThreadImpl.assertIsManagerThread()
        if (value !is ObjectReference) {
            builder.setChildren(emptyList())
            return
        }

        val refType = value.referenceType()
        val gettersFuture = DebuggerUtilsAsync.allMethods(refType)
            .thenApply { methods ->
                fetchGettersUsingMetadata(evaluationContext, methods) ?: methods.getters()
            }
        DebuggerUtilsAsync.allFields(refType).thenCombine(gettersFuture) { fields, getters ->
            buildChildren(value, builder, evaluationContext, fields, getters)
        }
    }

    protected open fun buildChildren(
        value: ObjectReference,
        builder: ChildrenBuilder,
        evaluationContext: EvaluationContext,
        fields: List<Field>,
        getters: List<Method>,
    ) {
        val parentDescriptor = builder.parentDescriptor as ValueDescriptorImpl
        val nodeManager = builder.nodeManager
        val nodeDescriptorFactory = builder.descriptorManager

        val getterNodes = getters.createNodes(value, parentDescriptor.project, evaluationContext, nodeManager)
        if (fields.none { FieldVisibilityProvider.shouldDisplayField(it) } && getters.isEmpty()) {
            builder.setChildren(listOf(nodeManager.createMessageNode(KotlinDebuggerCoreBundle.message("message.class.has.no.properties"))))
            return
        }

        createNodesToShow(fields, evaluationContext, parentDescriptor, nodeManager, nodeDescriptorFactory, value)
            .thenAccept { nodesToShow ->
                if (nodesToShow.isEmpty()) {
                    val classHasNoFieldsToDisplayMessage =
                        nodeManager.createMessageNode(
                            JavaDebuggerBundle.message("message.node.class.no.fields.to.display")
                        )
                    builder.setChildren(
                        listOf(classHasNoFieldsToDisplayMessage) +
                                getterNodes
                    )
                    return@thenAccept
                }
                builder.setChildren(mergeNodesLists(nodesToShow, getterNodes))
            }
    }

    private fun fetchGettersUsingMetadata(
        context: EvaluationContext,
        methods: List<Method>
    ): List<Method>? {
        val gettersToShow = calculateGettersToShowUsingMetadata(methods, context) ?: return null
        return methods
            .filter { method ->
                method.argumentTypeNames().isEmpty() && // only getter methods without arguments for now
                gettersToShow.any { it.name == method.name() && it.descriptor == method.signature() }
            }
            .distinctBy { it.name() }
    }

    private fun calculateGettersToShowUsingMetadata(
        methods: List<Method>,
        context: EvaluationContext
    ): Set<JvmMethodSignature>? {
        val uniqueKotlinDeclaringTypes = methods
            .mapTo(HashSet()) { it.declaringType() }
            .filter { it.isInKotlinSources() }
        val metadataList = KotlinMetadataCacheService.getKotlinMetadataList(
            uniqueKotlinDeclaringTypes, context
        ) ?: return null
        val gettersToShow = mutableSetOf<JvmMethodSignature>()
        for (metadata in metadataList) {
            if (metadata !is KotlinClassMetadata.Class) {
                continue
            }

            metadata.kmClass.properties
                .asSequence()
                .filter { it.shouldBeVisibleInVariablesView() }
                .mapNotNull { it.getterSignature }
                .toCollection(gettersToShow)
        }
        return gettersToShow
    }

    @Suppress("OPT_IN_USAGE_ERROR")
    private fun KmProperty.shouldBeVisibleInVariablesView(): Boolean {
        return getter.isNotDefault && receiverParameterType == null && contextParameters.isEmpty()
    }

    override fun calcLabel(
        descriptor: ValueDescriptor,
        evaluationContext: EvaluationContext?,
        labelListener: DescriptorLabelListener
    ): String {
        val renderer = NodeRendererSettings.getInstance().toStringRenderer
        return renderer.calcLabel(descriptor, evaluationContext, labelListener)
    }

    override fun isApplicable(type: Type?) = throw IllegalStateException("Should not be called")

    override fun getChildValueExpression(node: DebuggerTreeNode, context: DebuggerContext): PsiElement {
        val descriptor = node.descriptor as DescriptorWithParentObject
        val type = descriptor.getObject().referenceType()
        val project = context.project
        val scope = context.debugProcess?.searchScope ?: GlobalSearchScope.allScope(project)

        if (DebuggerUtils.findClass(type.name(), project, scope) != null) {
            return super.getChildValueExpression(node, context)
        }

        val propertyName = descriptor.name
        val declaredType = (node.parent?.descriptor as? ValueDescriptorImpl)?.declaredType
        val contextClass = findThisClass(type, propertyName, declaredType, context)
        try {
            return JavaPsiFacade.getElementFactory(project).createExpressionFromText("this.$propertyName", contextClass)
        } catch (e: IncorrectOperationException) {
            throw EvaluateException(JavaDebuggerBundle.message("error.invalid.field.name", propertyName), e)
        }
    }

    override fun createFieldDescriptor(
        parentDescriptor: ValueDescriptorImpl,
        nodeDescriptorFactory: NodeDescriptorFactory,
        objRef: ObjectReference,
        field: Field,
        evaluationContext: EvaluationContext,
    ): FieldDescriptor {
        // Through the factory, so the Variables view keeps the change history.
        if (nodeDescriptorFactory is NodeDescriptorFactoryImpl) {
            // A captured value of an inline class has an encoded name, see [decodeValueClassVariableName]
            val isCapturedField = field.isSynthetic && !field.isStatic
            val capturedValueClass = if (isCapturedField) decodeValueClassVariableName(field.name())?.takeIf { it.isCaptured } else null
            val capturedName = when {
                !isCapturedField || capturedValueClass?.thisLabel != null -> null
                else -> capturedValueName(valueClassVariableNameOrSelf(field.name()))
            }
            val valueClassFqName = capturedValueClass?.classFqName
                ?: (evaluationContext as? EvaluationContextImpl)?.let { field.underlyingValueClassFqName(it) }
            if (valueClassFqName != null) {
                return nodeDescriptorFactory.getDescriptor(parentDescriptor, ValueClassFieldData(objRef, field, valueClassFqName, capturedName))
            }
            if (capturedName != null || needsKotlinSourceName(field.name(), parentDescriptor.project)) {
                return nodeDescriptorFactory.getDescriptor(parentDescriptor, KotlinFieldData(objRef, field, capturedName))
            }
        }
        return super.createFieldDescriptor(parentDescriptor, nodeDescriptorFactory, objRef, field, evaluationContext)
    }

    override fun shouldDisplay(context: EvaluationContext?, objInstance: ObjectReference, field: Field): Boolean {
        val referenceType = objInstance.referenceType()
        if (field.isStatic && referenceType.isKotlinObjectType()) {
            return !field.isInstanceFieldOfType(referenceType)
        }
        return super.shouldDisplay(context, objInstance, field)
    }

    private fun mergeNodesLists(fieldNodes: List<DebuggerTreeNode>, getterNodes: List<DebuggerTreeNode>): List<DebuggerTreeNode> {
        val namesToIndex = getterNodes.withIndex().associate { it.value.descriptor.name to it.index }

        val result = ArrayList<DebuggerTreeNode>(fieldNodes.size + getterNodes.size)
        val added = BooleanArray(getterNodes.size)
        for (fieldNode in fieldNodes) {
            result.add(fieldNode)
            val name = fieldNode.descriptor.name.removeSuffix("\$delegate")
            val index = namesToIndex[name] ?: continue
            if (!added[index]) {
                result.add(getterNodes[index])
                added[index] = true
            }
        }

        result.addAll(getterNodes.filterIndexed { i, _ -> !added[i] })
        return result
    }

    private fun List<Method>.getters() =
        filter { method ->
            !method.isAbstract &&
            GetterDescriptor.GETTER_PREFIXES.any { method.name().startsWith(it) } &&
            method.argumentTypeNames().isEmpty() &&
            method.name() != "getClass" &&
            !method.name().endsWith("\$annotations") &&
            method.declaringType().isInKotlinSources() &&
            !method.isSimpleGetter() &&
            !method.isLateinitVariableGetter()
        }
        .distinctBy { it.name() }
        .toList()

    private fun List<Method>.createNodes(
        parentObject: ObjectReference,
        project: Project,
        evaluationContext: EvaluationContext,
        nodeManager: NodeManager
    ) = mapNotNull { method ->
        if (method.argumentTypeNames().isEmpty()) {
            val valueClassFqName = (evaluationContext as? EvaluationContextImpl)?.let { method.underlyingValueClassFqName(it) }
            nodeManager.createNode(GetterDescriptor(parentObject, method, project, valueClassFqName), evaluationContext)
        }
        else {
            thisLogger().error("Getter with parameters is not expected: $method")
            null
        }
    }

    private fun ReferenceType.isKotlinObjectType() =
        containsInstanceField() && hasPrivateConstructor()

    private fun ReferenceType.containsInstanceField() =
        safeFields().any { it.isInstanceFieldOfType(this) }

    private fun ReferenceType.hasPrivateConstructor(): Boolean {
        val constructor = methodsByName(JVMNameUtil.CONSTRUCTOR_NAME).singleOrNull() ?: return false
        return constructor.isPrivate && constructor.argumentTypeNames().isEmpty()
    }

    /**
     * IntelliJ Platform has good collections' debugger renderers.
     *
     * We want to use them even when the collection is implemented completely in Kotlin
     * (e.g. lists, sets and maps empty singletons; subclasses of `Abstract(List|Set|Map)`;
     * collections, built by `build(List|Set|Map) { ... }` methods).
     *
     * Also we want to use platform renderer for Map entries.
     */
    private fun ReferenceType.canBeRenderedBetterByPlatformRenderers(): Boolean {
        val typesWithGoodDefaultRenderers = listOf(
            "java.util.Collection",
            "java.util.Map",
            "java.util.Map.Entry",
        )

        return typesWithGoodDefaultRenderers.any(this::instanceOf)
    }

    private fun Field.isInstanceFieldOfType(type: Type) =
        isStatic && isFinal && name() == "INSTANCE" && safeType() == type
}

/** Returns the class of `this` in the evaluation expression `this.<propertyName>` of a member of an object of [type]. */
internal fun findThisClass(type: ReferenceType, propertyName: String, declaredType: String?, context: DebuggerContext): PsiClass? {
    val project = context.project
    val scope = context.debugProcess?.searchScope ?: GlobalSearchScope.allScope(project)

    fun findClass(name: String): PsiClass? = DebuggerUtils.findClass(name, project, scope)

    findClass(type.name())?.let { return it }

    var contextClass = declaredType?.let(::findClass)?.takeIf { it.hasProperty(propertyName) }
    if (contextClass == null && type is ClassType) {
        // If we cannot find the PSI for the object itself, it might be missing because it is an anonymous object
        // and Java has no PSI for anonymous Kotlin objects.
        // Instead, we try to find the first superclass that contains the requested property.
        val superclass = generateSequence(type.superclass()) {
            it.superclass()
        }.firstNotNullOfOrNull { findClass(it.name()) }
        contextClass = superclass?.takeIf { it.hasProperty(propertyName) }

        if (contextClass == null) {
            contextClass = type.allInterfaces().asSequence().mapNotNull {
                findClass(it.name())
            }.firstOrNull { it.hasProperty(propertyName) }
        }
    }
    return contextClass ?: findClass(CommonClassNames.JAVA_LANG_OBJECT)
}

private fun PsiClass.hasProperty(name: String): Boolean {
    if (findFieldByName(name, true) != null) return true
    val matchingMethods = findMethodsByName(JvmAbi.getterName(name), true)

    return matchingMethods.any {
        it.parameterList.isEmpty && !it.hasModifierProperty(PsiModifier.STATIC)
    }
}
