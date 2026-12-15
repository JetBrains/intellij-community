// WITH_DEFAULT_VALUE: false

import kotlin.reflect.KProperty

class D {
    operator fun getValue(owner: Any?, property: KProperty<*>): Int {
        return owner.hashCode() + property.name.length + <selection>1</selection>
    }
}

fun test(property: KProperty<*>) {
    D().getValue(null, property)
}
