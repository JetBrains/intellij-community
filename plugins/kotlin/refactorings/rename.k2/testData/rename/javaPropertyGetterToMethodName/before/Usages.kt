import testing.Bean

fun use(bean: Bean) {
    val a = bean.count
    bean.count = a + 1
    bean.count++
    bean.count += 2
    bean.getCount()
    bean.setCount(5)
}