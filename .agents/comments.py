#!/usr/bin/env python3
import os
import re
import sys

SKIP_DIRS = {".git", ".blood", ".build-tmp", ".local-preview"}


def has_url(text):
    return "http://" in text or "https://" in text


def is_ident_char(ch):
    return ch.isalnum() or ch == "_"


def collapse_code_newlines(text, at_start):
    out = re.sub(r"\n{3,}", "\n\n", text)
    if at_start:
        out = out.lstrip("\r\n")
    return out


def line_number_at(src, idx):
    return src.count("\n", 0, idx) + 1


def process_blood(src, strip):
    n = len(src)
    i = 0
    chunks = []
    code_buf = []
    violations = []
    removed = 0
    kept_urls = 0
    interp_stack = []
    at_start = True

    def flush_code():
        nonlocal at_start
        if code_buf:
            s = "".join(code_buf)
            code_buf.clear()
            if strip:
                s = collapse_code_newlines(s, at_start)
            chunks.append(s)
            if s:
                at_start = False

    def emit_literal(text):
        nonlocal at_start
        flush_code()
        chunks.append(text)
        at_start = False

    def scan_normal_string_tail(start_idx):
        j = start_idx
        while j < n:
            c = src[j]
            if c == "\\" and j + 1 < n:
                j += 2
                continue
            if c == "$" and j + 1 < n and src[j + 1] == "{":
                interp_stack.append(1)
                return j + 2
            if c == '"':
                return j + 1
            j += 1
        return j

    while i < n:
        ch = src[i]

        if ch in ("r", "b") and (i == 0 or not is_ident_char(src[i - 1])):
            j = i
            if src[j] == "b":
                j += 1
            if j < n and src[j] == "r":
                j += 1
                hashes = 0
                while j < n and src[j] == "#":
                    hashes += 1
                    j += 1
                if j < n and src[j] == '"':
                    close_seq = '"' + ("#" * hashes)
                    end_idx = src.find(close_seq, j + 1)
                    end_pos = n if end_idx == -1 else end_idx + len(close_seq)
                    emit_literal(src[i:end_pos])
                    i = end_pos
                    continue

        if src[i : i + 3] == '"""':
            end_idx = src.find('"""', i + 3)
            end_pos = n if end_idx == -1 else end_idx + 3
            emit_literal(src[i:end_pos])
            i = end_pos
            continue

        if ch == '"' or (
            ch == "b"
            and i + 1 < n
            and src[i + 1] == '"'
            and (i == 0 or not is_ident_char(src[i - 1]))
        ):
            head_end = i + 2 if ch == "b" else i + 1
            end_pos = scan_normal_string_tail(head_end)
            emit_literal(src[i:end_pos])
            i = end_pos
            continue

        if interp_stack:
            if ch == "{":
                interp_stack[-1] += 1
                code_buf.append(ch)
                i += 1
                continue
            if ch == "}":
                interp_stack[-1] -= 1
                code_buf.append(ch)
                i += 1
                if interp_stack[-1] == 0:
                    interp_stack.pop()
                    end_pos = scan_normal_string_tail(i)
                    emit_literal(src[i:end_pos])
                    i = end_pos
                continue

        if ch == "'" or (
            ch == "b"
            and i + 1 < n
            and src[i + 1] == "'"
            and (i == 0 or not is_ident_char(src[i - 1]))
        ):
            j = i + 2 if ch == "b" else i + 1
            if j < n and src[j] == "\\" and j + 1 < n:
                j += 2
            elif j < n and src[j] != "\n":
                j += 1
            if j < n and src[j] == "'":
                emit_literal(src[i : j + 1])
                i = j + 1
                continue

        if ch == "/" and i + 1 < n and src[i + 1] == "/":
            end = src.find("\n", i)
            if end == -1:
                end = n
            comment = src[i:end]
            if has_url(comment):
                kept_urls += 1
                code_buf.append(comment)
                i = end
                continue
            removed += 1
            if not strip:
                violations.append((line_number_at(src, i), comment.strip()))
                code_buf.append(comment)
                i = end
                continue
            cur_tail = "".join(code_buf)
            line_start = cur_tail.rfind("\n") + 1
            before = cur_tail[line_start:]
            if before.strip(" \t") == "":
                pop_len = len(before)
                while pop_len > 0:
                    last = code_buf[-1]
                    if len(last) <= pop_len:
                        pop_len -= len(last)
                        code_buf.pop()
                    else:
                        code_buf[-1] = last[:-pop_len]
                        pop_len = 0
                if end < n and src[end] == "\n":
                    i = end + 1
                else:
                    i = end
            else:
                trimmed = before.rstrip(" \t")
                drop_len = len(before) - len(trimmed)
                while drop_len > 0:
                    last = code_buf[-1]
                    if len(last) <= drop_len:
                        drop_len -= len(last)
                        code_buf.pop()
                    else:
                        code_buf[-1] = last[:-drop_len]
                        drop_len = 0
                i = end
            continue

        code_buf.append(ch)
        i += 1

    flush_code()
    out = "".join(chunks)
    if strip and out and not out.endswith("\n") and src.endswith("\n"):
        out += "\n"
    return out, removed, kept_urls, violations


def trim_trailing_hws_from_buf(buf):
    while buf:
        last = buf[-1]
        trimmed = last.rstrip(" \t")
        if trimmed == last:
            break
        if trimmed:
            buf[-1] = trimmed
            break
        buf.pop()


def get_current_line_prefix(buf):
    parts = []
    for piece in reversed(buf):
        nl = piece.rfind("\n")
        if nl != -1:
            parts.append(piece[nl + 1 :])
            break
        parts.append(piece)
    return "".join(reversed(parts))


def process_c(src, strip):
    n = len(src)
    i = 0
    buf = []
    violations = []
    removed = 0
    kept_urls = 0

    while i < n:
        ch = src[i]
        if ch in ('"', "'"):
            q = ch
            buf.append(ch)
            i += 1
            while i < n:
                c = src[i]
                buf.append(c)
                if c == "\\" and i + 1 < n:
                    i += 1
                    buf.append(src[i])
                elif c == q:
                    i += 1
                    break
                i += 1
            continue

        if ch == "/" and i + 1 < n and src[i + 1] == "/":
            end = src.find("\n", i)
            if end == -1:
                end = n
            comment = src[i:end]
            if has_url(comment):
                kept_urls += 1
                buf.append(comment)
                i = end
                continue
            removed += 1
            if not strip:
                violations.append((line_number_at(src, i), comment.strip()))
                buf.append(comment)
                i = end
                continue
            prefix = get_current_line_prefix(buf)
            trim_trailing_hws_from_buf(buf)
            if prefix.strip(" \t") == "" and end < n and src[end] == "\n":
                i = end + 1
            else:
                i = end
            continue

        if ch == "/" and i + 1 < n and src[i + 1] == "*":
            end_idx = src.find("*/", i + 2)
            end = n if end_idx == -1 else end_idx + 2
            comment = src[i:end]
            if has_url(comment):
                kept_urls += 1
                buf.append(comment)
                i = end
                continue
            removed += 1
            if not strip:
                first_line = comment.splitlines()[0].strip() if comment else "/*"
                violations.append((line_number_at(src, i), first_line))
                buf.append(comment)
                i = end
                continue
            prefix = get_current_line_prefix(buf)
            after_idx = end
            while after_idx < n and src[after_idx] in (" ", "\t", "\r"):
                after_idx += 1
            at_eol = after_idx >= n or src[after_idx] == "\n"
            if prefix.strip(" \t") == "" and at_eol:
                trim_trailing_hws_from_buf(buf)
                i = after_idx + 1 if after_idx < n and src[after_idx] == "\n" else after_idx
            else:
                buf.append(" ")
                i = end
            continue

        buf.append(ch)
        i += 1

    out = "".join(buf)
    if strip:
        out = re.sub(r"[ \t]+\n", "\n", out)
        out = collapse_code_newlines(out, True)
        if out and not out.endswith("\n") and src.endswith("\n"):
            out += "\n"
    return out, removed, kept_urls, violations


def check_script(src):
    violations = []
    kept_urls = 0
    lines = src.splitlines()
    for idx, line in enumerate(lines, 1):
        s = line.lstrip(" \t")
        if idx == 1 and s.startswith("#!"):
            continue
        if s.startswith("#"):
            if has_url(s):
                kept_urls += 1
            else:
                violations.append((idx, s.strip()))
    return kept_urls, violations


def iter_targets(root):
    for dp, dns, fns in os.walk(root):
        dns[:] = sorted(d for d in dns if d not in SKIP_DIRS)
        for fn in sorted(fns):
            p = os.path.join(dp, fn)
            rel = os.path.relpath(p, root)
            if fn.endswith(".blood"):
                yield p, rel, "blood"
            elif fn.endswith((".c", ".h")):
                yield p, rel, "c"
            elif dp == os.path.join(root, ".agents") and fn in ("setup", "comments.py"):
                yield p, rel, "script"


def main():
    mode = sys.argv[1] if len(sys.argv) > 1 else "--check"
    if mode not in ("--check", "--strip"):
        sys.stderr.write("usage: python3 .agents/comments.py [--check|--strip]\n")
        return 2
    strip = mode == "--strip"
    root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    total_removed = 0
    total_kept = 0
    files_changed = 0
    all_violations = []

    for path, rel, kind in iter_targets(root):
        with open(path, "r", encoding="utf-8") as f:
            src = f.read()
        if kind == "script":
            kept, viols = check_script(src)
            total_kept += kept
            for ln, txt in viols:
                all_violations.append((rel, ln, txt))
            continue
        if kind == "blood":
            out, rem, kept, viols = process_blood(src, strip)
        else:
            out, rem, kept, viols = process_c(src, strip)
        total_kept += kept
        total_removed += rem
        if strip and out != src:
            with open(path, "w", encoding="utf-8") as f:
                f.write(out)
            files_changed += 1
        elif not strip:
            for ln, txt in viols:
                all_violations.append((rel, ln, txt))

    if strip:
        print(f"stripped {total_removed} comments across {files_changed} files ({total_kept} URL comments kept)")
        return 0

    if all_violations:
        for rel, ln, txt in all_violations[:50]:
            print(f"{rel}:{ln}: {txt}")
        if len(all_violations) > 50:
            print(f"... and {len(all_violations) - 50} more")
        print(f"fail: {len(all_violations)} disallowed comments found ({total_kept} URL comments kept)")
        return 1

    print(f"ok: 0 disallowed comments ({total_kept} URL comments kept)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
