import testing.Bean

fun use(bean: Bean) {
    val a = bean.hit
    bean.setCount(a + 1)
    bean.setCount(bean.hit.inc())
    bean.setCount(bean.hit + 2)
    bean.getHit()
    bean.setCount(5)
}