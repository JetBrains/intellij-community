import testing.Bean

fun use(bean: Bean) {
    val a = bean.hit
    bean.hit = a + 1
    bean.hit++
    bean.hit += 2
    bean.getHit()
    bean.setHit(5)
}