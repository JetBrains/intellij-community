// PROBLEM: none
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// KTIJ-41016: without name-based destructuring, the conversion silently changes the result of a positional destructuring declaration

data class <caret>Person(val firstName: String, val lastName: String)

fun main() {
    val (lastName, firstName) = Person("Ann", "Lee")
    println("$lastName/$firstName")
}
