// PROBLEM: none
class Holder(val values: List<String>)

fun f(holder: Holder?): String?<caret> = holder?.values[0]
