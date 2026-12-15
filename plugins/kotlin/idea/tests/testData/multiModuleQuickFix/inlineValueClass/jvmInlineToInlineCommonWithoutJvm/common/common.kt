// "Replace '@JvmInline' with 'inline' modifier" "true"
// K2_TOOL: org.jetbrains.kotlin.idea.codeInsight.inspections.JvmInlineValueClassToInlineValueClassInspection
// KTIJ-40791: without a JVM target, '@JvmInline' has no effect (KT-90517), so 'Color' is a full value class here.
// The fix makes it an inline value class, as the KEEP-0468 migration asks.
import kotlin.jvm.JvmInline

@JvmInline
value class <caret>Color(val rgb: Int)
