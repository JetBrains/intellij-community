// PROBLEM: none
class Holder(val values: List<String>)

fun f(holder: Holder?): Char?<caret> = holder?.values[0][0]
