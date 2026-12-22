open class Parent {
    private fun privateMember() {}
    protected fun protectedMember() {}
    fun publicMember() {}
}

class Child : Parent()

// WITH_INHERITED