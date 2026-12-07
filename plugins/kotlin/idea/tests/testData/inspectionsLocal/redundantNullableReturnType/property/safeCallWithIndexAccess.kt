// PROBLEM: none
class Holder(val values: List<String>)

val holder: Holder? = null
val first: String?<caret> = holder?.values[0]
