import kotlinApi.globalGenericFunction

internal class C {
    fun foo() {
        val v = globalGenericFunction<Int>(1)
    }
}
