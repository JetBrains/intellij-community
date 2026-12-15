// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting

import com.intellij.icons.AllIcons
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.openapi.fileTypes.SyntaxHighlighter
import com.intellij.openapi.options.colors.AttributesDescriptor
import com.intellij.openapi.options.colors.ColorDescriptor
import com.intellij.openapi.options.colors.EditorHighlightingProvidingColorSettingsPage
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.platform.vcs.patch.shared.highlighting.editor.PatchEditorHighlighter
import com.intellij.platform.vcs.patch.shared.highlighting.syntax.PatchSyntaxHighlighter
import javax.swing.Icon

/**
 * The Patch page of Settings | Editor | Color Scheme. It lists the keys of [PatchHighlighterColors].
 * The preview uses [PatchEditorHighlighter], as the editor of a patch file does.
 * A plain `LexerEditorHighlighter` over [PatchSyntaxHighlighter] cannot store its unregistered token types.
 */
internal class PatchColorSettingsPage : EditorHighlightingProvidingColorSettingsPage {
  override fun getDisplayName(): String = VcsBundle.message("color.settings.patch.display.name")

  override fun getIcon(): Icon = AllIcons.Vcs.Patch_file

  override fun getHighlighter(): SyntaxHighlighter = PatchSyntaxHighlighter()

  override fun createEditorHighlighter(scheme: EditorColorsScheme): EditorHighlighter = PatchEditorHighlighter(null, scheme)

  override fun getDemoText(): String = """
    |Subject: [PATCH] Greet the world
    |---
    | Hello.java | 2 +-
    | 1 file changed, 1 insertion(+), 1 deletion(-)
    |
    |Index: Hello.java
    |IDEA additional info:
    |Subsystem: com.intellij.openapi.diff.impl.patch.CharsetEP
    |<+>UTF-8
    |===================================================================
    |diff --git a/Hello.java b/Hello.java
    |index 3b18e51..a9c2f6d 100644
    |--- a/Hello.java
    |+++ b/Hello.java
    |@@ -1,4 +1,4 @@ class Hello {
    |<context> class Hello {</context>
    |<removed>-  String greeting = "Hello";</removed>
    |<added>+  String greeting = "Hello, World";</added>
    |<context>   int count;</context>
    |<context> }</context>
    |\ No newline at end of file
    |*** a/notes.txt
    |--- b/notes.txt
    |***************
    |*** 1 ****
    |<changed>! first note</changed>
    |--- 1 ----
    |<changed>! first changed note</changed>
  """.trimMargin()

  /**
   * The highlighter gives no line background, because a renderer paints the line backgrounds in the editor of a patch file.
   * The preview has no renderer, so the demo text marks the hunk lines.
   */
  override fun getAdditionalHighlightingTagToDescriptorMap(): Map<String, TextAttributesKey> = mapOf(
    "context" to PatchHighlighterColors.CONTEXT_LINE,
    "added" to PatchHighlighterColors.ADDED_LINE,
    "removed" to PatchHighlighterColors.REMOVED_LINE,
    "changed" to PatchHighlighterColors.CHANGED_LINE,
  )

  override fun getAttributeDescriptors(): Array<AttributesDescriptor> = arrayOf(
    AttributesDescriptor(VcsBundle.messagePointer("color.settings.patch.field.name"), PatchHighlighterColors.FIELD_NAME),
    AttributesDescriptor(VcsBundle.messagePointer("color.settings.patch.command"), PatchHighlighterColors.COMMAND),
    AttributesDescriptor(VcsBundle.messagePointer("color.settings.patch.file.header"), PatchHighlighterColors.FILE_HEADER),
    AttributesDescriptor(VcsBundle.messagePointer("color.settings.patch.file.path"), PatchHighlighterColors.FILE_PATH),
    AttributesDescriptor(VcsBundle.messagePointer("color.settings.patch.hunk.header"), PatchHighlighterColors.HUNK_HEADER),
    AttributesDescriptor(VcsBundle.messagePointer("color.settings.patch.no.newline.marker"), PatchHighlighterColors.NO_NEWLINE_MARKER),
    AttributesDescriptor(VcsBundle.messagePointer("color.settings.patch.added.line"), PatchHighlighterColors.ADDED_LINE),
    AttributesDescriptor(VcsBundle.messagePointer("color.settings.patch.removed.line"), PatchHighlighterColors.REMOVED_LINE),
    AttributesDescriptor(VcsBundle.messagePointer("color.settings.patch.changed.line"), PatchHighlighterColors.CHANGED_LINE),
    AttributesDescriptor(VcsBundle.messagePointer("color.settings.patch.context.line"), PatchHighlighterColors.CONTEXT_LINE),
  )

  override fun getColorDescriptors(): Array<ColorDescriptor> = arrayOf(
    ColorDescriptor(VcsBundle.messagePointer("color.settings.patch.hunk.frame"), PatchHighlighterColors.HUNK_FRAME, ColorDescriptor.Kind.FOREGROUND),
  )
}
