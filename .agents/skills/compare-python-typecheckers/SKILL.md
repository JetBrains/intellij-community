---
name: compare-python-typecheckers
description: Compare Python type inference with ty, pyrefly, and basedpyright.
---

# Compare Python type checkers

## Run it

`scripts/compare_typecheckers.py` runs `ty`, `basedpython`, `pyrefly`, `basedpyright`, `mypy` and
`zuban` through `uvx`: no install, and each run needs the network. It prints a Markdown
report: a summary table (command, exit code, verdict and time for each tool), then the raw output
of each tool.

```bash
uv run ${CLAUDE_SKILL_DIR}/scripts/compare_typecheckers.py path/to/test.py
uv run ${CLAUDE_SKILL_DIR}/scripts/compare_typecheckers.py -c '<code>' --tools ty,mypy -o /tmp/report.md
```

Flags: `-c/--code` (inline snippet), `-t/--tools ty,mypy,…` (subset), `-o/--output`
(write to file), `--timeout` (per-checker seconds, default 180). The script exits
0 whenever it produced a report — findings live in the report, not the exit code.

## Reading the result

- `basedpython` uses the diagnostic style of `ty`, and also emits extra diagnostics such as
  `unused-return-value`.
- `pyrefly` runs with `--preset default`. Without a config, it uses its `basic` preset, which
  misses errors such as a bad argument type.
- `basedpyright` is pyright-based and also emits extra diagnostics such as
  `reportUnusedCallResult`.
- Each run uses the latest release of each checker, so the results can change over time. When
  you write about the results, include the date.
- For a run by hand, take the command of a checker from `CHECKERS` in the script.
