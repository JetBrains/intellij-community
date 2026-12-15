// "Remove redundant '@JvmInline' annotation" "true"
import kotlin.jvm.JvmInline

@<caret>JvmInline
inline value class Color(val rgb: Int)
