# Aorta project rules

- Load and follow the `blood` skill (`/home/burgess/.agents/skills/blood/SKILL.md`) whenever reading, writing, or reviewing `.blood`, `package.blood`, or `workspace.blood` files.
- Write self-explanatory code with zero comments or doc comments (`//`, `///`, `/* ... */`, `#` aside from `#!` shebangs). Let naming, types, and structure carry intent.
- Single exception: a comment containing an `http://` or `https://` URL (for example, referencing an upstream dependency, specification, or fixture source) is allowed.
- Run `python3 .agents/comments.py --check`, `blood check --all-errors`, `blood lint`, and `BLOOD_NO_VERDICT_CACHE=1 blood test` before committing code changes.
