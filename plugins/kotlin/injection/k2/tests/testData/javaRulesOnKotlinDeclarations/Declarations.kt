package library

class InjectClass(val host: String) {
    fun regularHost(host: String) {}
}

annotation class InjectAnn(val host: String, val plain: String = "")
annotation class DefaultAnn(val value: String)
annotation class ArrayAnn(vararg val host: String)
