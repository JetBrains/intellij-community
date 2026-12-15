import kotlin.jvm.JvmInline

value class Color(val rgb: Int)

@JvmInline
value class Name(val text: String)

@JvmInline
value class Id(val value: Long) : Comparable<Id> {
    override fun compareTo(other: Id): Int = value.compareTo(other.value)
}

inline value class Code(val value: Int)
