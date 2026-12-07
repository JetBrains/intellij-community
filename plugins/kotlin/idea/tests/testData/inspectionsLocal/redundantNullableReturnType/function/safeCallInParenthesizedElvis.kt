// PROBLEM: 'f' always returns non-null type
// WITH_STDLIB
class Holder(val values: List<String>)

fun f(holder: Holder?): Int?<caret> = (holder?.values ?: emptyList()).size
