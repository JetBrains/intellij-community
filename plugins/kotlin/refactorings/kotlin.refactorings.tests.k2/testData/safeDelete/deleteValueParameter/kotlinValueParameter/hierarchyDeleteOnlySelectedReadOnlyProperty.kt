// SAFE_DELETE_OPTIONS: deleteHierarchy=false
import kotlin.properties.ReadOnlyProperty
import kotlin.reflect.KProperty

class C2Prop : ReadOnlyProperty<Any?, String> {
    override fun getValue(<caret>thisRef: Any?, property: KProperty<*>): String = property.name
}
