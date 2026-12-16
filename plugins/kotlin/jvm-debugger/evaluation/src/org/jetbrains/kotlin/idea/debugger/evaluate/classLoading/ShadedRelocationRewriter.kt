// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.debugger.evaluate.classLoading

import com.intellij.debugger.jdi.VirtualMachineProxyImpl
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.text.StringUtil
import com.sun.jdi.ClassLoaderReference
import com.sun.jdi.ClassType
import com.sun.jdi.Field
import com.sun.jdi.InterfaceType
import com.sun.jdi.Method
import com.sun.jdi.ReferenceType
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.idea.debugger.base.util.evaluate.ExecutionContext
import org.jetbrains.kotlin.idea.debugger.evaluate.compilation.CompiledCodeFragmentData
import org.jetbrains.org.objectweb.asm.ClassReader
import org.jetbrains.org.objectweb.asm.ClassVisitor
import org.jetbrains.org.objectweb.asm.ClassWriter
import org.jetbrains.org.objectweb.asm.FieldVisitor
import org.jetbrains.org.objectweb.asm.MethodVisitor
import org.jetbrains.org.objectweb.asm.Opcodes
import org.jetbrains.org.objectweb.asm.Type
import org.jetbrains.org.objectweb.asm.commons.ClassRemapper
import org.jetbrains.org.objectweb.asm.commons.SimpleRemapper

private val LOG = Logger.getInstance(ShadedRelocationRewriter::class.java)

/**
 * Maps shaded (relocated) types in a compiled fragment to the types that are loaded in the target VM (IDEA-388972).
 * The mapping comes from the live descriptor of a member whose owner is loaded. Without a loaded owner, a type stays as it is.
 */
@ApiStatus.Internal
object ShadedRelocationRewriter {

    fun rewrite(context: ExecutionContext, compiledData: CompiledCodeFragmentData): CompiledCodeFragmentData {
        val remapper = findRemapper(context, compiledData.classes) ?: return compiledData
        val signature = compiledData.mainMethodSignature
        return CompiledCodeFragmentData(
            remapClasses(compiledData.classes, remapper),
            compiledData.parameters,
            compiledData.crossingBounds,
            CompiledCodeFragmentData.MethodSignature(
                signature.parameterTypes.map { remapper.mapType(it) },
                remapper.mapType(signature.returnType),
            ),
            compiledData.compilerType,
            compiledData.statisticReported,
            compiledData.canBeCached,
        )
    }

    fun rewrite(context: ExecutionContext, classes: List<ClassToLoad>): List<ClassToLoad> {
        val remapper = findRemapper(context, classes) ?: return classes
        return remapClasses(classes, remapper)
    }

    private fun findRemapper(context: ExecutionContext, classes: List<ClassToLoad>): SimpleRemapper? {
        val vmProxy = context.vm
        val classLoader = context.classLoader

        val referencedInternalNames = mutableSetOf<String>()
        for (classToLoad in classes) {
            collectReferencedObjectTypes(classToLoad.bytes, referencedInternalNames)
        }
        for (classToLoad in classes) {
            referencedInternalNames -= classToLoad.className.replace('.', '/')
        }

        // The debugger preloads all types at attach, so classesByName is a JDI cache hit, not a JDWP packet.
        val loaded = HashMap<String, Boolean>()
        val isLoaded: (String) -> Boolean = { internalName ->
            loaded.getOrPut(internalName) { vmProxy.classesByName(internalName.replace('/', '.')).isNotEmpty() }
        }
        // Only the bootstrap loader can define java.*, so a relocation never targets it.
        val absentByFqn = referencedInternalNames.filterTo(mutableSetOf()) { !it.startsWith("java/") && !isLoaded(it) }

        if (absentByFqn.isEmpty()) return null

        val remapTable = mutableMapOf<String, String>()
        for (classToLoad in classes) {
            discoverRemapsViaOwners(classToLoad.bytes, absentByFqn, isLoaded, vmProxy, classLoader, remapTable)
        }

        if (remapTable.isEmpty()) return null

        LOG.warn("IDEA-388972: remapping relocated types in compiled fragment: $remapTable")
        return SimpleRemapper(remapTable)
    }

    private fun remapClasses(classes: List<ClassToLoad>, remapper: SimpleRemapper): List<ClassToLoad> =
        classes.map { ClassToLoad(it.className, it.relativeFileName, remapClass(it.bytes, remapper)) }

    private fun SimpleRemapper.mapType(type: Type): Type = Type.getType(mapDesc(type.descriptor))

    private fun collectReferencedObjectTypes(bytes: ByteArray, out: MutableSet<String>) {
        ClassReader(bytes).accept(object : ClassVisitor(Opcodes.API_VERSION) {
            override fun visit(
                version: Int, access: Int, name: String, signature: String?,
                superName: String?, interfaces: Array<out String>?
            ) {
                superName?.let { out.addObjectType(it) }
                interfaces?.forEach { out.addObjectType(it) }
            }

            override fun visitField(
                access: Int, name: String, descriptor: String,
                signature: String?, value: Any?
            ): FieldVisitor? {
                out += extractObjectInternalNames(descriptor)
                return null
            }

            override fun visitMethod(
                access: Int, name: String, descriptor: String,
                signature: String?, exceptions: Array<out String>?
            ): MethodVisitor {
                out += extractObjectInternalNames(descriptor)
                return object : MethodVisitor(Opcodes.API_VERSION) {
                    override fun visitMethodInsn(
                        opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean
                    ) {
                        out.addObjectType(owner)
                        out += extractObjectInternalNames(descriptor)
                    }

                    override fun visitFieldInsn(opcode: Int, owner: String, name: String, descriptor: String) {
                        out.addObjectType(owner)
                        out += extractObjectInternalNames(descriptor)
                    }

                    override fun visitTypeInsn(opcode: Int, type: String) {
                        out.addObjectType(type)
                    }
                }
            }
        }, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
    }

    // An owner or a type operand can be an array (`[Ljava/lang/String;`); keep its object element type only.
    private fun MutableSet<String>.addObjectType(internalName: String) {
        val type = Type.getObjectType(internalName)
        val elementType = if (type.sort == Type.ARRAY) type.elementType else type
        if (elementType.sort == Type.OBJECT) add(elementType.internalName)
    }

    // For each member reference whose owner is present in the VM, derive the shaded -> runtime type
    // mapping from the live member's actual descriptor (collision-free, no simple-name guessing).
    private fun discoverRemapsViaOwners(
        bytes: ByteArray,
        absentByFqn: Set<String>,
        isLoaded: (String) -> Boolean,
        vmProxy: VirtualMachineProxyImpl,
        classLoader: ClassLoaderReference?,
        remapTable: MutableMap<String, String>,
    ) {
        val ownerCache = mutableMapOf<String, ReferenceType?>()
        fun resolveOwner(ownerDot: String): ReferenceType? = ownerCache.getOrPut(ownerDot) {
            val types = vmProxy.classesByName(ownerDot)
            types.firstOrNull { it.classLoader() == classLoader } ?: types.firstOrNull()
        }

        ClassReader(bytes).accept(object : ClassVisitor(Opcodes.API_VERSION) {
            override fun visitMethod(
                access: Int, name: String, descriptor: String,
                signature: String?, exceptions: Array<out String>?
            ): MethodVisitor = object : MethodVisitor(Opcodes.API_VERSION) {

                override fun visitMethodInsn(
                    opcode: Int, owner: String, methodName: String, methodDescriptor: String, isInterface: Boolean
                ) {
                    if (!isLoaded(owner)) return // owner itself relocated; can't derive a mapping here
                    val ownerDot = owner.replace('/', '.')
                    if (extractObjectInternalNames(methodDescriptor).none { it in absentByFqn }) return

                    val liveOwner = resolveOwner(ownerDot) ?: return
                    val compiledParamSimpleNames = paramSimpleNamesFromDescriptor(methodDescriptor)
                    val candidates = allVisibleMethods(liveOwner).filter { m ->
                        m.name() == methodName &&
                                m.argumentTypeNames().map { StringUtil.getShortName(it) } == compiledParamSimpleNames
                    }
                    val liveMethod = candidates.singleOrNull() ?: run {
                        LOG.debug("IDEA-388972: no unique live method for '$methodName$methodDescriptor' on '$ownerDot' (${candidates.size})")
                        return
                    }
                    mapAbsentTypes(methodDescriptor, liveMethod.signature(), absentByFqn, remapTable)
                }

                override fun visitFieldInsn(opcode: Int, owner: String, fieldName: String, fieldDescriptor: String) {
                    if (!isLoaded(owner)) return
                    val ownerDot = owner.replace('/', '.')
                    if (extractObjectInternalNames(fieldDescriptor).none { it in absentByFqn }) return

                    val liveOwner = resolveOwner(ownerDot) ?: return
                    val liveField = allVisibleFields(liveOwner).firstOrNull { it.name() == fieldName } ?: return
                    mapAbsentTypes(fieldDescriptor, liveField.signature(), absentByFqn, remapTable)
                }
            }
        }, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
    }

    private fun allVisibleMethods(type: ReferenceType): List<Method> =
        when (type) {
            is ClassType -> type.allMethods()
            is InterfaceType -> type.allMethods()
            else -> type.methods()
        }

    private fun allVisibleFields(type: ReferenceType): List<Field> =
        when (type) {
            is ClassType -> type.allFields()
            else -> type.fields()
        }

    // Maps each absent-by-FQN type in [compiledDesc] to the type at the same position in [liveDesc].
    private fun mapAbsentTypes(
        compiledDesc: String,
        liveDesc: String,
        absentByFqn: Set<String>,
        remapTable: MutableMap<String, String>,
    ) {
        val compiledTypes = extractObjectInternalNames(compiledDesc)
        val liveTypes = extractObjectInternalNames(liveDesc)
        if (compiledTypes.size != liveTypes.size) return
        for ((compiled, live) in compiledTypes.zip(liveTypes)) {
            if (compiled in absentByFqn && compiled != live) {
                remapTable[compiled] = live
            }
        }
    }

    private fun extractObjectInternalNames(descriptor: String): List<String> {
        val result = mutableListOf<String>()
        var i = 0
        while (i < descriptor.length) {
            if (descriptor[i] == 'L') {
                val end = descriptor.indexOf(';', i)
                if (end > i) {
                    result += descriptor.substring(i + 1, end)
                    i = end + 1
                    continue
                }
            }
            i++
        }
        return result
    }

    private fun paramSimpleNamesFromDescriptor(descriptor: String): List<String> {
        val end = descriptor.lastIndexOf(')')
        if (end < 0) return emptyList()
        return extractObjectInternalNames(descriptor.substring(0, end + 1)).map {
            StringUtil.getShortName(it.replace('/', '.'))
        }
    }

    private fun remapClass(bytes: ByteArray, remapper: SimpleRemapper): ByteArray {
        val reader = ClassReader(bytes)
        // ClassWriter(0): we only rename types; COMPUTE_FRAMES would try to resolve debuggee types on the IDE classpath.
        val writer = ClassWriter(0)
        reader.accept(ClassRemapper(writer, remapper), ClassReader.EXPAND_FRAMES)
        return writer.toByteArray()
    }
}
