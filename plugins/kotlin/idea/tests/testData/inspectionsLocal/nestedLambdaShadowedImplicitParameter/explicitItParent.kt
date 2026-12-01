// WITH_STDLIB
// FIX: Replace 'it' with explicit parameter

data class User(val name: String, val isActive: Boolean)

fun foo(listOfUsers: List<List<User>>) {
    listOfUsers.map { it -> it.map { it<caret>.name } }
}
