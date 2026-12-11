# 0001. JSON is the default settings format

Date: 2026-01-20

## Status

Accepted ([IJPL-228928](https://youtrack.jetbrains.com/issue/IJPL-228928)). Amended by
[ADR 0003](./0003-the-settings-api-is-format-neutral.md).

## Context

Settings are meant to become human-readable and editable, like code: a user opens the file in vim and changes
a value. The format must also hold deep structures. A map key holds slots, and map keys nest. See the
[multidimensional settings spec](../spec/multidimensional-settings.spec.md).

The real candidates were JSON and YAML.

- JSON is strict, and a broken edit is a syntax error. It is less friendly to read and write by hand, and it has
  no comments.
- YAML is friendlier to read and write by hand, and it has comments. But its structure depends on indentation.
  A wrong indent often gives a valid file with another meaning.

INI and TOML were also considered.

## Decision

**Settings files are JSON by default, and the platform may also parse YAML.**

## Consequences

- Files are strict and simple to parse, and every tool understands them.
- A broken hand edit fails at the parse. It does not change the meaning of the file silently.
- Hand editing is a bit noisier than YAML would be.
- A settings file has no comments, so a user cannot explain a value next to it.
- A YAML reader stays possible, so a team that prefers YAML is not locked out.
- The naming convention for keys in the files is still open.
- The resulting behavior is in the [file layers spec](../spec/file-layers.spec.md).

## Rejected alternatives

### YAML as the default

YAML is too fragile. A change of the indentation can change the semantics and keep the syntax valid. No parser
reports such an error, so the user gets wrong settings with no message. This is the stopper for YAML.

### INI or TOML

Both are too verbose and unfriendly for deep structures. They show no nesting. Each table header repeats the
whole path to the table, and a key with a dot in its name needs quotes:

```toml
["codeStyle.languages".kotlin."codeStyle.profiles".strict]
indentSize = 2

["codeStyle.languages".kotlin."codeStyle.profiles".default]
indentSize = 4
```

The same data in JSON shows its structure:

```json
{
  "codeStyle.languages": {
    "kotlin": {
      "codeStyle.profiles": {
        "strict": { "indentSize": 2 },
        "default": { "indentSize": 4 }
      }
    }
  }
}
```
