// PROBLEM: none
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
// With the option, the editor still skips '@JvmInline value class': JvmInlineValueClassToInlineValueClass offers the same change
import kotlin.jvm.JvmInline

@JvmInline
value class <caret>Color(val rgb: Int)
