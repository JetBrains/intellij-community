# Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
import builtins
import contextlib
import io
import json
import unittest

import debugpy._vendored.force_pydevd

from pycharm_jupyter import runtime_vars


class _Shell(object):
    def __init__(self, user_ns):
        self.user_ns = user_ns
        self.user_ns_hidden = {}


class _Point(object):
    def __init__(self, x, y):
        self.x = x
        self.y = y


def _renderer_message(*renderers):
    """Build the message of SetUserTypeRenderersCommand, as the IDE sends it."""
    fields = ["RENDERERS"]
    for to_type, canonical_path, qualified_name, is_default_value, expression in renderers:
        fields += ["9", to_type, canonical_path, qualified_name, "", "0",
                   "1" if is_default_value else "0", expression, "1", "0"]
    return "\t".join(fields)


class RuntimeVarsTypeRenderersTest(unittest.TestCase):
    def setUp(self):
        self.shell = _Shell({"a": 42, "s": "text", "p": _Point(1, 2)})
        builtins.get_ipython = lambda: self.shell
        self.addCleanup(lambda: delattr(builtins, "get_ipython"))

    def frame_variables(self):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            runtime_vars.get_frame()
        return {v["name"]: v for v in json.loads(out.getvalue())["variables"]}

    def attributes(self, variable):
        return (variable.get("presentationHint") or {}).get("attributes", [])

    def test_variables_have_no_renderer_without_the_command(self):
        variables = self.frame_variables()

        self.assertEqual("42", variables["a"]["value"])
        self.assertNotIn("typeRendererId: builtins.int", self.attributes(variables["a"]))

    def test_builtin_renderer_changes_the_value_and_sends_its_id(self):
        runtime_vars.set_user_type_renderers(_renderer_message(("builtins.int", "builtins.int", "int", False, "hex(self)")))

        variables = self.frame_variables()

        self.assertEqual("0x2a", variables["a"]["value"])
        self.assertIn("typeRendererId: builtins.int", self.attributes(variables["a"]))
        self.assertNotIn("typeRendererId: builtins.int", self.attributes(variables["s"]))

    def test_default_value_renderer_keeps_the_value_and_sends_its_id(self):
        runtime_vars.set_user_type_renderers(_renderer_message(("builtins.int", "builtins.int", "int", True, "")))

        variables = self.frame_variables()

        self.assertEqual("42", variables["a"]["value"])
        self.assertIn("typeRendererId: builtins.int", self.attributes(variables["a"]))

    def test_renderer_of_a_class_matches_by_qualified_name(self):
        qualified_name = _Point.__module__ + "._Point"
        runtime_vars.set_user_type_renderers(_renderer_message(
            (qualified_name, qualified_name, qualified_name, False, "'(%d, %d)' % (self.x, self.y)")))

        variables = self.frame_variables()

        self.assertEqual("(1, 2)", variables["p"]["value"])
        self.assertIn("typeRendererId: " + qualified_name, self.attributes(variables["p"]))

    def test_failing_expression_shows_the_error_as_the_value(self):
        runtime_vars.set_user_type_renderers(_renderer_message(("builtins.int", "builtins.int", "int", False, "self.missing")))

        variables = self.frame_variables()

        self.assertTrue(variables["a"]["value"].startswith("Unable to evaluate: "), variables["a"]["value"])

    def test_expression_with_backslashes_is_kept(self):
        expression = "'%s\\\"' % (self,) + '\\n' + '-\\t-'"
        runtime_vars.set_user_type_renderers(_renderer_message(("builtins.int", "builtins.int", "int", False, expression)))

        self.assertEqual('42"\n-\t-', self.frame_variables()["a"]["value"])

    def test_evaluate_applies_the_renderer(self):
        runtime_vars.set_user_type_renderers(_renderer_message(("builtins.int", "builtins.int", "int", False, "hex(self)")))

        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            runtime_vars.evaluate("a + 1", True)

        self.assertEqual("0x2b", json.loads(out.getvalue())["variables"][0]["value"])

    def test_a_new_command_replaces_the_renderers(self):
        runtime_vars.set_user_type_renderers(_renderer_message(("builtins.int", "builtins.int", "int", False, "hex(self)")))
        runtime_vars.set_user_type_renderers(_renderer_message())

        self.assertEqual("42", self.frame_variables()["a"]["value"])

    def test_malformed_command_keeps_the_variables(self):
        runtime_vars.set_user_type_renderers("RENDERERS\tnot-a-number")

        self.assertEqual("42", self.frame_variables()["a"]["value"])


if __name__ == "__main__":
    unittest.main()
