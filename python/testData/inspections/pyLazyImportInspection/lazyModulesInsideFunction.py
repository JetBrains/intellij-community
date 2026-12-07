__lazy_modules__ = ["os"]

def f():
    <weak_warning descr="This import will be evaluated eagerly">import os</weak_warning>
