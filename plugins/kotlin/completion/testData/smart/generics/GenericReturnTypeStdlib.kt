class Base {
    fun acceptList(list: List<String>) {}
}

fun test() {
    Base().acceptList(<caret>)
}

// EXIST: listOf
// EXIST: emptyList
// EXIST: mutableListOf
// ABSENT: setOf
// ABSENT: enumValueOf
