class A:
    def plain(self): pass

    def static_wrapped(x): pass
    static_wrapped = staticmethod(static_wrapped)

    def class_wrapped(cls): pass
    unrelated = 1
    class_wrapped = classmethod(class_wrapped)

    def wrapped_twice(x): pass
    wrapped_twice = staticmethod(wrapped_twice)
    wrapped_twice = classmethod(wrapped_twice)

    other_name = staticmethod(plain)

    defined_later = staticmethod(defined_later)
    def defined_later(self): pass
