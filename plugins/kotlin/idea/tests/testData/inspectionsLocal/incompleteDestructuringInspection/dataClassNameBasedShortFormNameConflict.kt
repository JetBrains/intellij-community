// COMPILER_ARGUMENTS: -Xname-based-destructuring=complete
// PROBLEM: none

data class Person(val name: String, val age: Int, val address: String)

fun test(person: Person) {
    val address = ""
    val (age)<caret> = person
}
