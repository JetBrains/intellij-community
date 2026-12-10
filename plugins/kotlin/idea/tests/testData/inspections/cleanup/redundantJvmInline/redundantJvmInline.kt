import kotlin.jvm.JvmInline

@JvmInline
inline value class Color(val rgb: Int)

@JvmInline
value class Name(val text: String)
