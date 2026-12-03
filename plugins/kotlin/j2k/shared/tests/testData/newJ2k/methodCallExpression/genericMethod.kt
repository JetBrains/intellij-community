package demo

import genericapi.Api

internal class Map {
    fun <K, V> put(k: K?, v: V?) {}

    fun <T> create() {}

    fun <T, U> pick(value: Any, label: Any) {}

    fun <T> pick(value: String?, label: T?) {}
}

internal class U {
    fun test(value: String?) {
        val m = Map()
        m.put<String?, Int?>(null, 10)
        val api = Api()
        api.keep(value)
        val item = api.item()
        api.keep(item)
        m.create<String?>()
        m.pick<String?, Int?>("value", "label")
    }
}
