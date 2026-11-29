import testing.JavaClass

fun usages(javaClass: JavaClass) {
    javaClass.setSomethingNew(javaClass.something + 1)
    javaClass.setSomethingNew(javaClass.something.inc())
}