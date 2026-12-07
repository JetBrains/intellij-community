// PROBLEM: none
class Holder(val values: List<String>)

fun f(holder: Holder?): String?<caret> {
    return holder?.values[0]
}
