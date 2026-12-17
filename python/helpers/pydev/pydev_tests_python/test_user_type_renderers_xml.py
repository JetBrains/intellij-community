from xml.dom import minidom

from _pydevd_bundle.pydevd_user_type_renderers import parse_set_type_renderers_message
from _pydevd_bundle.pydevd_xml import var_to_xml


def _int_renderer(expression):
    """A renderer of int, in the message form that the IDE sends. Python 2 names the module of int __builtin__."""
    int_path = int.__module__ + '.int'
    return parse_set_type_renderers_message('\t'.join(
        ['RENDERERS', '9', int_path, int_path, 'int', '', '0', '0', expression, '1', '0']))


def _var_attributes(xml):
    var = minidom.parseString('<xml>%s</xml>' % xml).getElementsByTagName('var')[0]
    return dict(var.attributes.items())


def test_type_renderer_id_is_a_separate_attribute():
    attributes = _var_attributes(var_to_xml(42, 'a', user_type_renderers=_int_renderer('hex(self)')))

    assert attributes['value'] == '0x2a'
    assert attributes['typeRendererId'] == int.__module__ + '.int'


def test_renderer_of_int_keeps_the_str_of_an_int():
    # The IDE reads the console prompt count as str(get_ipython().execution_count).
    attributes = _var_attributes(var_to_xml(str(3), 'count', user_type_renderers=_int_renderer("'renderer'")))

    assert attributes['value'] == '3'
    assert 'typeRendererId' not in attributes
