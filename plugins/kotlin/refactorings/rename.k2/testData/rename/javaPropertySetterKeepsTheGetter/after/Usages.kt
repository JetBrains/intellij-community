import testing.Bean

fun use(bean: Bean) {
    val a = bean.count
    bean.setHit(a + 1)
    bean.setHit(bean.count.inc())
    bean.setHit(bean.count + 2)
    bean.getCount()
    bean.setHit(5)
}