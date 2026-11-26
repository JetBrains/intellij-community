# coding=utf-8
from __future__ import unicode_literals, print_function

import os
import sys

from testing import HelpersTestCase, _helpers_root

_pydevd_root = os.path.join(_helpers_root, 'debugpy', '_vendored', 'pydevd')

# Libraries with a `DataFrame` and a `Series` that compute on `head()`, `shape` or `iloc`.
_LAZY_FRAME_MODULES = ('pyspark.pandas.frame', 'dask.dataframe.core', 'modin.pandas.dataframe')


class _Frame(object):
    """A value with the attributes the frame repr reads. It counts the reads that compute on a lazy frame."""

    def __init__(self):
        self.computations = 0
        self.columns = ['a', 'b']

    @property
    def shape(self):
        self.computations += 1
        return 2, 2

    def head(self, n):
        self.computations += 1
        return '   a  b\n0  1  2\n1  3  4'

    def __repr__(self):
        return '<frame of %s>' % type(self).__module__


class _Series(object):
    """A value with the attributes the series repr reads. It counts the reads that compute on a lazy series."""

    def __init__(self):
        self.computations = 0

    @property
    def iloc(self):
        self.computations += 1
        return self

    def __getitem__(self, item):
        return self

    def items(self):
        self.computations += 1
        return [(0, 1), (1, 2)]

    def __repr__(self):
        return '<series of %s>' % type(self).__module__


def _class(name, base, module):
    """A class named `name`, as if defined in `module`."""
    return type(str(name), (base,), {'__module__': module})


class PydevdReprPandasTypesTest(HelpersTestCase):
    """
    PY-94118: the frame and series reprs read the data of a pandas value. They applied to any value whose class is
    named `DataFrame` or `Series`, and a pyspark.pandas frame deadlocked the debuggee: its `head()` runs a Spark job
    that waits for a thread the debugger suspended. Now only a pandas or geopandas value, or a subclass, gets them.
    """

    @classmethod
    def setUpClass(cls):
        super(PydevdReprPandasTypesTest, cls).setUpClass()
        sys.path.insert(0, _pydevd_root)
        from _pydevd_bundle.custom import pydevd_repr_utils
        cls.repr_utils = pydevd_repr_utils

    @classmethod
    def tearDownClass(cls):
        sys.path.remove(_pydevd_root)
        super(PydevdReprPandasTypesTest, cls).tearDownClass()

    def test_a_pandas_frame_gets_the_frame_repr(self):
        frame = _class('DataFrame', _Frame, 'pandas.core.frame')()
        self.assertEqual("['a', 'b'] [0  1  2] [1  3  4]", self.repr_utils.get_value_repr(frame))
        self.assertGreater(frame.computations, 0)

    def test_a_geopandas_frame_gets_the_frame_repr(self):
        frame = _class('GeoDataFrame', _Frame, 'geopandas.geodataframe')()
        self.assertEqual("['a', 'b'] [0  1  2] [1  3  4]", self.repr_utils.get_value_repr(frame))

    def test_a_subclass_of_a_pandas_frame_gets_the_frame_repr(self):
        pandas_frame = _class('DataFrame', _Frame, 'pandas.core.frame')
        frame = _class('DataFrame', pandas_frame, 'myproject.frames')()
        self.assertEqual("['a', 'b'] [0  1  2] [1  3  4]", self.repr_utils.get_value_repr(frame))

    def test_a_pandas_series_gets_the_series_repr(self):
        series = _class('Series', _Series, 'pandas.core.series')()
        self.assertEqual('(0, 1) (1, 2)', self.repr_utils.get_value_repr(series))
        self.assertGreater(series.computations, 0)

    def test_a_lazy_frame_keeps_its_own_repr_and_is_not_computed(self):
        for module in _LAZY_FRAME_MODULES:
            frame = _class('DataFrame', _Frame, module)()
            self.assertIsNone(self.repr_utils._get_external_collection_repr(frame), module)
            self.assertEqual(repr(frame), self.repr_utils.get_value_repr(frame), module)
            self.assertEqual(0, frame.computations, module)

    def test_a_lazy_series_keeps_its_own_repr_and_is_not_computed(self):
        series = _class('Series', _Series, 'pyspark.pandas.series')()
        self.assertIsNone(self.repr_utils._get_external_collection_repr(series))
        self.assertEqual(repr(series), self.repr_utils.get_value_repr(series))
        self.assertEqual(0, series.computations)
