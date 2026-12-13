package test

import java.util.function.Function

class ExtensionPoint<T : Any> {
    fun <R : Any> computeSafeIfAny(processor: Function<T, out R?>): R? = null
}

interface Overrider {
    fun actionId(): String?
}
