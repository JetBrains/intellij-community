// COMPILER_ARGUMENTS: -Xname-based-destructuring=complete

data class Person(val name: String, val age: Int, val address: String)

fun test(person: Person) {
    val (age)<caret> = person
}
