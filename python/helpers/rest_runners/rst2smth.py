__author__ = 'catherine'

if __name__ == "__main__":
    import os
    import sys

    # The bundled docutils. The interpreter of the user does not have to provide it.
    _helpers_root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    _bundled_libraries = os.path.join(_helpers_root, 'py2only' if sys.version_info[0] == 2 else 'py3only')
    if _bundled_libraries not in sys.path:
        sys.path.insert(1, _bundled_libraries)

    try:
        from docutils.core import publish_cmdline
        from docutils.utils import Reporter
    except:
        raise NameError("Cannot find `docutils` for the selected interpreter.")

    command = sys.argv[1]
    args = sys.argv[2:]

    COMMANDS = {"rst2html": "html", "rst2latex": "latex",
                "rst2pseudoxml": "pseudoxml", "rst2s5": "s5", "rst2xml": "xml"}

    if command == "rst2odt":
        from docutils.writers.odf_odt import Writer, Reader

        writer = Writer()
        reader = Reader()
        publish_cmdline(reader=reader, writer=writer, argv=args)
    elif command == "rstpep2html":
        publish_cmdline(reader_name='pep', writer_name='pep_html', argv=args)
    elif command == "rst2html_no_code":
        publish_cmdline(writer_name="html",
                        settings_overrides={'syntax_highlight': 'none'}, argv=args)
    else:
        publish_cmdline(writer_name=COMMANDS[command],
                        settings_overrides={'report_level': Reporter.ERROR_LEVEL},
                        argv=args)
