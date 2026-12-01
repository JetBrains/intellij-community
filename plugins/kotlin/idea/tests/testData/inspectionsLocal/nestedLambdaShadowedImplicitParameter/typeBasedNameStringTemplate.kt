// WITH_STDLIB
// FIX: Add explicit parameter name to outer lambda

data class User(val name: String, val isActive: Boolean)

fun foo(listOfUsers: List<List<User>>) {
    listOfUsers.map {
        println("$it ${it.size}")
        it.map { it<caret>.name }
    }
}
