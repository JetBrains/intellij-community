// "Replace '@JvmInline' with 'inline' modifier" "true"
// K2_TOOL: org.jetbrains.kotlin.idea.codeInsight.inspections.JvmInlineValueClassToInlineValueClassInspection
import kotlin.jvm.JvmInline

@JvmInline
value class <caret>Color(val rgb: Int)
