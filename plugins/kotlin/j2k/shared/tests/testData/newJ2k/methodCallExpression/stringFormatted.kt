class Test {
    fun describe(name: String?, count: Int, rest: Array<Any?>): String {
        val first = "%s: %d".format(name, count)
        val second = "%s %s".format(*rest)
        return first + second
    }
}
