// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeMetaInfo.renderConfigurations

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.editor.ex.util.LayeredTextAttributes
import org.jetbrains.kotlin.codeMetaInfo.model.CodeMetaInfo
import org.jetbrains.kotlin.codeMetaInfo.renderConfigurations.AbstractCodeMetaInfoRenderConfiguration
import org.jetbrains.kotlin.idea.base.test.sanitizeLineBreaks
import org.jetbrains.kotlin.idea.base.test.sanitizeLineMarkerTooltip
import org.jetbrains.kotlin.idea.codeInsight.lineMarkers.TestableLineMarkerNavigator
import org.jetbrains.kotlin.idea.codeMetaInfo.models.FileLevelHighlightingCodeMetaInfo
import org.jetbrains.kotlin.idea.codeMetaInfo.models.HighlightingCodeMetaInfo
import org.jetbrains.kotlin.idea.codeMetaInfo.models.LineMarkerCodeMetaInfo

open class LineMarkerConfiguration(
    private val renderDescription: Boolean = true,
    private val renderTargetIcons: Boolean = false,
) : AbstractCodeMetaInfoRenderConfiguration() {
    override fun asString(codeMetaInfo: CodeMetaInfo): String {
        if (codeMetaInfo !is LineMarkerCodeMetaInfo) return ""
        return getTag() + getPlatformsString(codeMetaInfo) + getParamsString(codeMetaInfo)
    }

    fun getTag() = "LINE_MARKER"

    private fun getParamsString(lineMarkerCodeMetaInfo: LineMarkerCodeMetaInfo): String {
        if (!renderParams) return ""
        val params = mutableListOf<String>()

        val lineMarker = lineMarkerCodeMetaInfo.lineMarker

        if (renderDescription) {
            lineMarker.lineMarkerTooltip?.apply {
                params.add("descr='${sanitizeLineMarkerTooltip(this)}'")
            }
        }

        (lineMarker.navigationHandler as? TestableLineMarkerNavigator)?.getTargetsPopupDescriptor(lineMarker.element)?.let { navigator ->
            val targets = navigator.targets.map { target ->
                val presentation = navigator.renderer.getPresentation(target)
                buildString {
                    append("(text=")
                    append(presentation.presentableText)
                    presentation.containerText?.let{ append("; container=").append(it) }
                    if (renderTargetIcons) {
                        append("; icon=")
                        append(presentation.icon.toString())
                    }
                    append(")")
                }
            }

            if (targets.size > 1) {
                params.add(targets.sorted().joinToString(prefix = "targets=[", postfix = "]", separator = "; "))
            }
        }

        params.add(getAdditionalParams(lineMarkerCodeMetaInfo))

        val paramsString = params.filter { it.isNotEmpty() }.joinToString("; ")
        return if (paramsString.isEmpty()) "" else "(\"$paramsString\")"
    }

    protected fun getPlatformsString(codeMetaInfo: CodeMetaInfo): String {
        if (codeMetaInfo.attributes.isEmpty()) return ""
        return "{${codeMetaInfo.attributes.joinToString(";")}}"
    }
}

open class HighlightingConfiguration(
    val descriptionRenderingOption: DescriptionRenderingOption = DescriptionRenderingOption.ALWAYS,
    val renderTextAttributesKey: Boolean = true,
    val renderSeverityOption: SeverityRenderingOption = SeverityRenderingOption.ALWAYS,
    val severityLevel: HighlightSeverity = HighlightSeverity.INFORMATION,
    val checkNoError: Boolean = false,
    val renderHighlightingAttributesKey: Boolean = false,
) : AbstractCodeMetaInfoRenderConfiguration() {

    enum class DescriptionRenderingOption {
        ALWAYS, NEVER, IF_NOT_NULL
    }

    /**
     * Allows to customize rendering of highlightings' severities if some severities are not interesting
     * or considered "default". Use predefined values for convenience.
     */
    fun interface SeverityRenderingOption {
        fun shouldRender(severity: HighlightSeverity): Boolean

        companion object {
            val ALWAYS = SeverityRenderingOption { true }
            val NEVER = SeverityRenderingOption { false }

            val ONLY_NON_INFO = SeverityRenderingOption { it != HighlightSeverity.INFORMATION }
        }
    }

    override fun asString(codeMetaInfo: CodeMetaInfo): String {
        if (codeMetaInfo !is HighlightingCodeMetaInfo) return ""
        return getTag() + getAttributesString(codeMetaInfo) + getParamsString(codeMetaInfo)
    }

    fun getTag() = "HIGHLIGHTING"

    private fun getParamsString(highlightingCodeMetaInfo: HighlightingCodeMetaInfo): String {
        if (!renderParams) return ""

        val params = mutableListOf<String>()

        if (renderSeverityOption.shouldRender(highlightingCodeMetaInfo.highlightingInfo.severity)) {
            params.add("severity='${highlightingCodeMetaInfo.highlightingInfo.severity.name}'")
        }

        when (descriptionRenderingOption) {
            DescriptionRenderingOption.NEVER -> {}

            DescriptionRenderingOption.ALWAYS, DescriptionRenderingOption.IF_NOT_NULL -> {
                val description = highlightingCodeMetaInfo.highlightingInfo.description
                if (description != null) {
                    params.add("descr='${sanitizeLineBreaks(description)}'")
                }
            }
        }

        if (renderTextAttributesKey) {
            val attributesKeys = highlightingCodeMetaInfo.highlightingInfo.forcedTextAttributesKey?.let(::listOf)
                ?: (highlightingCodeMetaInfo.highlightingInfo.forcedTextAttributes as? LayeredTextAttributes)
                    ?.keys
                    ?.toList()
                ?: emptyList()
            for (key in attributesKeys) {
                params.add("textAttributesKey='${key.externalName}'")
            }
        }

        if (renderHighlightingAttributesKey) {
            highlightingCodeMetaInfo.highlightingInfo.type.attributesKey.apply {
                val keyName = this.externalName
                params.add("highlightingTextAttributesKey='$keyName'")
            }
        }

        params.add(getAdditionalParams(highlightingCodeMetaInfo))
        val paramsString = params.filter { it.isNotEmpty() }.joinToString("; ")

        return if (paramsString.isEmpty()) "" else "(\"$paramsString\")"
    }
}

class FileLevelHighlightingConfiguration(
    val severityLevel: HighlightSeverity = HighlightSeverity.INFORMATION,
) : AbstractCodeMetaInfoRenderConfiguration() {

    override fun asString(codeMetaInfo: CodeMetaInfo): String =
        if (codeMetaInfo !is FileLevelHighlightingCodeMetaInfo) {
            ""
        } else {
            getTag() + getAttributesString(codeMetaInfo)
        }

    fun getTag(): String = "FILE_LEVEL_HIGHLIGHTING"
}
