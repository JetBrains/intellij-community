// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.test.util

import com.intellij.debugger.engine.evaluation.CodeFragmentKind
import com.intellij.debugger.engine.evaluation.TextWithImportsImpl
import com.intellij.debugger.settings.DebuggerSettings
import com.intellij.debugger.ui.breakpoints.Breakpoint
import com.intellij.debugger.ui.breakpoints.BreakpointManager
import com.intellij.debugger.ui.breakpoints.JavaLineBreakpointType
import com.intellij.debugger.ui.breakpoints.LineBreakpoint
import com.intellij.ide.highlighter.JavaFileType
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.search.FilenameIndex
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.XDebuggerUtil
import com.intellij.xdebugger.breakpoints.XBreakpointManager
import com.intellij.xdebugger.breakpoints.XBreakpointProperties
import com.intellij.xdebugger.breakpoints.XBreakpointType
import com.intellij.xdebugger.breakpoints.XLineBreakpointType
import org.jetbrains.java.debugger.breakpoints.properties.JavaBreakpointProperties
import org.jetbrains.java.debugger.breakpoints.properties.JavaLineBreakpointProperties
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils.findLinesWithPrefixesRemoved
import org.jetbrains.kotlin.idea.debugger.breakpoints.KotlinFieldBreakpointType
import org.jetbrains.kotlin.idea.debugger.breakpoints.KotlinLineBreakpointType
import org.jetbrains.kotlin.idea.debugger.core.DebuggerUtils.isKotlinSourceFile
import org.jetbrains.kotlin.idea.debugger.core.breakpoints.KotlinFieldBreakpoint
import org.jetbrains.kotlin.idea.debugger.core.breakpoints.KotlinFunctionBreakpoint
import org.jetbrains.kotlin.idea.debugger.core.breakpoints.KotlinFunctionBreakpointType
import org.jetbrains.kotlin.idea.debugger.test.preference.DebuggerPreferenceKeys
import org.jetbrains.kotlin.idea.debugger.test.preference.DebuggerPreferences
import java.util.Locale

internal class BreakpointCreator(
    private val project: Project,
    private val logger: (String) -> Unit,
    private val preferences: DebuggerPreferences
) {
    var wasUsedOnlyDefaultSuspendPolicy = true

    fun createBreakpoints(file: PsiFile) {
        val document = runReadAction { PsiDocumentManager.getInstance(project).getDocument(file) } ?: return
        val breakpointManager = XDebuggerManager.getInstance(project).breakpointManager
        val kotlinFieldBreakpointType = findBreakpointType(KotlinFieldBreakpointType::class.java)
        val virtualFile = file.virtualFile

        runReadAction {
            var offset = -1
            while (true) {
                val fileText = document.text
                offset = fileText.indexOf("point!", offset + 1)
                if (offset == -1) break

                val commentLine = document.getLineNumber(offset)
                val lineIndex = commentLine + 1

                val comment = fileText
                    .substring(document.getLineStartOffset(commentLine), document.getLineEndOffset(commentLine))
                    .trim()

                when {
                    comment.startsWith("//FieldWatchpoint!") -> {
                        val javaBreakpoint = createBreakpointOfType(
                            breakpointManager,
                            kotlinFieldBreakpointType,
                            lineIndex,
                            virtualFile
                        )

                        (javaBreakpoint as? KotlinFieldBreakpoint)?.apply {
                            val fieldName = comment.substringAfter("//FieldWatchpoint! (").substringBefore(")")

                            setFieldName(fieldName)
                            setWatchAccess(preferences[DebuggerPreferenceKeys.WATCH_FIELD_ACCESS])
                            setWatchModification(preferences[DebuggerPreferenceKeys.WATCH_FIELD_MODIFICATION])
                            setWatchInitialization(preferences[DebuggerPreferenceKeys.WATCH_FIELD_INITIALISATION])

                            BreakpointManager.addBreakpoint(javaBreakpoint)
                            logger("KotlinFieldBreakpoint created at ${file.virtualFile.name}:${lineIndex + 1}")
                        }
                    }
                    comment.startsWith("//Breakpoint!") -> {
                        val lambdaOrdinal = getPropertyFromComment(comment, "lambdaOrdinal")?.toInt()
                        val conditionalReturn = getPropertyFromComment(comment, "conditionalReturn").toBoolean()
                        val condition = getPropertyFromComment(comment, "condition")
                        val suspendPolicy = getPropertyFromComment(comment, "suspendPolicy")
                        createLineBreakpoint(breakpointManager, file, lineIndex, lambdaOrdinal, conditionalReturn, condition, suspendPolicy)
                    }
                    comment.startsWith("//FunctionBreakpoint!") -> {
                        val condition = getPropertyFromComment(comment, "condition")
                        val passCount = getPropertyFromComment(comment, "passCount")?.toInt()
                        createFunctionBreakpoint(breakpointManager, file, lineIndex, false, condition, passCount)
                    }
                    else -> throw AssertionError("Cannot create breakpoint at line ${lineIndex + 1}")
                }
            }
        }
    }

    fun createAdditionalBreakpoints(fileContents: String) {
        val breakpoints = findLinesWithPrefixesRemoved(fileContents, "// ADDITIONAL_BREAKPOINT: ")
        for (breakpoint in breakpoints) {
            val chunks = breakpoint.split('/').map { it.trim() }
            val fileName = chunks.getOrNull(0) ?: continue
            val lineMarker = chunks.getOrNull(1) ?: continue
            val kind = chunks.getOrElse(2) { "line" }
            val ordinal = chunks.getOrNull(3)?.toInt()

            val breakpointManager = XDebuggerManager.getInstance(project).breakpointManager

            when (kind) {
                "line" -> createBreakpoint(fileName, lineMarker) { psiFile, lineNumber ->
                    createLineBreakpoint(breakpointManager, psiFile, lineNumber + 1, ordinal, false, null, null)
                }
                "fun" -> createBreakpoint(fileName, lineMarker) { psiFile, lineNumber ->
                    createFunctionBreakpoint(breakpointManager, psiFile, lineNumber, true)
                }
                else -> error("Unknown breakpoint kind: $kind")
            }
        }
    }

    private fun getPropertyFromComment(comment: String, propertyName: String): String? {
        val marker = "$propertyName = "
        val markerIndex = comment.indexOf(marker)
        if (markerIndex == -1) return null
        val start = markerIndex + marker.length
        // Balance parentheses so that expressions like `(a + b).n > 0` are not truncated at the first ')'.
        var depth = 0
        for (i in start until comment.length) {
            when (comment[i]) {
                '(' -> depth++
                ')' -> if (depth == 0) return comment.substring(start, i) else depth--
                ',' -> if (depth == 0 && comment.getOrNull(i + 1) == ' ') return comment.substring(start, i)
            }
        }
        return comment.substring(start)
    }

    private fun createBreakpoint(fileName: String, lineMarker: String, action: (PsiFile, Int) -> Unit) {
        val sourceFiles = runReadAction {
            val actualType = FileUtilRt.getExtension(fileName).lowercase(Locale.getDefault())
            assert(isKotlinSourceFile(fileName) || actualType == JavaFileType.DEFAULT_EXTENSION) {
                "Could not set a breakpoint on a file that is not a Kotlin or Java file"
            }
            FilenameIndex.getAllFilesByExt(project, actualType)
                .filter { it.name == fileName && it.contentsToByteArray().toString(Charsets.UTF_8).contains(lineMarker) }
        }

        val sourceFile = sourceFiles.singleOrNull()
            ?: error("Single source file should be found: name = $fileName, sourceFiles = $sourceFiles")

        runReadAction {
            val psiSourceFile = PsiManager.getInstance(project).findFile(sourceFile)
                ?: error("Psi file not found for $sourceFile")

            val document = PsiDocumentManager.getInstance(project).getDocument(psiSourceFile)!!

            val index = psiSourceFile.text!!.indexOf(lineMarker)
            val lineNumber = document.getLineNumber(index)
            action(psiSourceFile, lineNumber)
        }
    }

    private fun createFunctionBreakpoint(
        breakpointManager: XBreakpointManager,
        file: PsiFile,
        lineIndex: Int,
        fromLibrary: Boolean,
        condition: String? = null,
        passCount: Int? = null,
    ) {
        val breakpointType = findBreakpointType(KotlinFunctionBreakpointType::class.java)
        val breakpoint = createBreakpointOfType(breakpointManager, breakpointType, lineIndex, file.virtualFile)
        if (breakpoint is KotlinFunctionBreakpoint) {
            var suffix = if (fromLibrary) "" else ":${lineIndex + 1}"
            if (condition != null) {
                breakpoint.setCondition(TextWithImportsImpl(CodeFragmentKind.EXPRESSION, condition))
                suffix += " condition = $condition"
            }
            if (passCount != null) {
                breakpoint.countFilter = passCount
                breakpoint.isCountFilterEnabled = true
                suffix += " passCount = $passCount"
            }
            logger("FunctionBreakpoint created at ${file.virtualFile.name}$suffix")
        }
    }

    private fun createLineBreakpoint(
        breakpointManager: XBreakpointManager,
        file: PsiFile,
        lineIndex: Int,
        lambdaOrdinal: Int?,
        conditionalReturn: Boolean,
        condition: String?,
        suspendPolicy: String?
    ) {
        // The main Kotlin file comes as a light class file, a `PsiJavaFile`.
        val lineBreakpointType = if (file.virtualFile.extension == JavaFileType.DEFAULT_EXTENSION) {
            findBreakpointType(JavaLineBreakpointType::class.java)
        } else {
            findBreakpointType(KotlinLineBreakpointType::class.java)
        }
        val updatedLambdaOrdinal = lambdaOrdinal?.let { if (it != JavaLineBreakpointProperties.NO_LAMBDA) it - 1 else it }

        if (updatedLambdaOrdinal != null && updatedLambdaOrdinal != JavaLineBreakpointProperties.NO_LAMBDA) {
            val sourcePosition = org.jetbrains.debugger.SourceInfo(file.virtualFile, lineIndex)
            val types = KotlinLineBreakpointType().computeVariants(file.project, sourcePosition)
            val lambdasCount = types.count { it is JavaLineBreakpointType.LambdaJavaBreakpointVariant }
            check(updatedLambdaOrdinal < lambdasCount) { "Line ${lineIndex + 1}: Lambda ordinal ${lambdaOrdinal} is incorrect, as there are $lambdasCount lambdas suitable" }
        }

        val javaBreakpoint = createBreakpointOfType(
            breakpointManager,
            lineBreakpointType,
            lineIndex,
            file.virtualFile,
            updatedLambdaOrdinal,
            conditionalReturn,
        )

        if (javaBreakpoint is LineBreakpoint<*>) {
            var suffix = ""
            if (lambdaOrdinal != null) {
                suffix += " lambdaOrdinal = $lambdaOrdinal"
            }

            if (condition != null) {
                javaBreakpoint.setCondition(TextWithImportsImpl(CodeFragmentKind.EXPRESSION, condition))
                suffix += " condition = $condition"
            }

            if (suspendPolicy != null) {
                wasUsedOnlyDefaultSuspendPolicy = false
                val okVariants = listOf(DebuggerSettings.SUSPEND_ALL, DebuggerSettings.SUSPEND_THREAD)
                if (!okVariants.contains(suspendPolicy)) {
                    error("Unknown suspend policy: $suspendPolicy")
                }
                javaBreakpoint.suspendPolicy = suspendPolicy
            }

            BreakpointManager.addBreakpoint(javaBreakpoint)
            logger("LineBreakpoint created at ${file.virtualFile.name}:${lineIndex + 1}$suffix")
        }
    }

    private fun createBreakpointOfType(
        breakpointManager: XBreakpointManager,
        breakpointType: XLineBreakpointType<XBreakpointProperties<*>>,
        lineIndex: Int,
        virtualFile: VirtualFile,
        lambdaOrdinal: Int? = null,
        conditionalReturn: Boolean = false,
    ): Breakpoint<out JavaBreakpointProperties<*>>? = runReadAction {
        if (!breakpointType.canPutAt(virtualFile, lineIndex, project)) return@runReadAction null

        val properties = breakpointType.createBreakpointProperties(virtualFile, lineIndex)
        if (properties is JavaLineBreakpointProperties) {
            properties.encodedInlinePosition =
              if (lambdaOrdinal == null && !conditionalReturn) null
              else JavaLineBreakpointProperties.encodeInlinePosition(lambdaOrdinal ?: -1, conditionalReturn)
        }

        val xBreakpoint =
            breakpointManager.addLineBreakpoint(
                breakpointType,
                virtualFile.url,
                lineIndex,
                properties
            )

        BreakpointManager.getJavaBreakpoint(xBreakpoint)
    }

    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T : XBreakpointType<*, *>> findBreakpointType(javaClass: Class<T>): XLineBreakpointType<XBreakpointProperties<*>> {
        return XDebuggerUtil.getInstance().findBreakpointType(javaClass) as XLineBreakpointType<XBreakpointProperties<*>>
    }
}
