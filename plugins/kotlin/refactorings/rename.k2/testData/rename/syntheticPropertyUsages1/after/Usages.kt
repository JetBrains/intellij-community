import testing.JavaClass

fun usages(javaClass: JavaClass) {
    javaClass.setSomething(javaClass.somethingNew + 1)
    javaClass.setSomething(javaClass.somethingNew.inc())
}