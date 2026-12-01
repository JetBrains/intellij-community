// WITH_STDLIB
// FIX: Add explicit parameter name to outer lambda

data class User(val name: String, val isActive: Boolean)

fun foo(listOfUsers: List<List<User>>) {
    listOfUsers.map { it.map { it<caret>.name } }
}
