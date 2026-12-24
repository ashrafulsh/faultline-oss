#!/usr/bin/env python3
import io
import re
import subprocess
import sys
import tokenize

DOUBLE = r'"(?:\\.|[^"\\])*"'
SINGLE = r"'(?:\\.|[^'\\\n])*'"
HASH = r"(?<!\S)(?P<comment>#[^\n]*)"
C_STYLE = r"(?P<comment>//[^\n]*|/\*.*?\*/)"
RULES = {
    ".java": re.compile(r'"""(?:\\.|[^\\])*?"""|"(?:\\.|[^"\\\n])*"|' + SINGLE + "|" + C_STYLE, re.S),
    ".sql": re.compile(r"'(?:''|[^'])*'|\"(?:\"\"|[^\"])*\"|(?P<comment>--[^\n]*|/\*.*?\*/)", re.S),
    ".sh": re.compile(r"\\.|" + DOUBLE + r"|'[^']*'|" + HASH, re.S),
    ".yaml": re.compile(r'"(?:\\.|[^"\\\n])*"|(?<![\w])\'(?:\'\'|[^\'\n])*\'|' + HASH, re.S),
    ".css": re.compile(DOUBLE + "|" + SINGLE + r"|(?P<comment>/\*.*?\*/)", re.S),
    ".ts": re.compile(DOUBLE + "|" + SINGLE + r"|`(?:\\.|[^`\\])*`|(?<![:\w\\])" + C_STYLE, re.S),
    ".xml": re.compile(r"(?P<comment><!--.*?-->)", re.S),
    "Dockerfile": re.compile(DOUBLE + "|" + HASH, re.S),
}
ALIASES = {".yml": ".yaml", ".bash": ".sh", ".tsx": ".ts", ".js": ".ts"}
DIRECTIVES = re.compile(r"#!.*|# shellcheck .*")
VERSION_NOTE = re.compile(r"# v\d+(\.\d+)*")
PINNED_ACTION = re.compile(r"\./\S+|\S+@[0-9a-f]{40}(\s+# v\d+(\.\d+)*)?")
ACTION = re.compile(r"\buses:\s*([^\s,}]+(?:\s+#.*)?)")
JOB_IMAGE = re.compile(r"\b(?:container|image):\s*([^\s{][^\s,}]*)")
BASE_IMAGE = re.compile(r"^FROM\s+(?:--\S+\s+)*(\S+)(?:\s+AS\s+(\S+))?", re.I)
FIRST_PORT, LAST_PORT = 21100, 21199
INLINE_PORTS = re.compile(r"^\s*ports:\s*\[(.*)\]\s*$")
PORTS = re.compile(r"^(\s*)ports:\s*$")
LOCAL_PORT = re.compile(r"127\.0\.0\.1:(\d+):\d+(?:/udp)?")
OTHER_WAYS_IN = re.compile(r"\bports:|\bpublished:|\bnetwork_mode:\s*[\"']?host\b")
MODULE = re.compile(r"<module>(?:[^<]*/)?([^</]+)</module>")
PINNED_IMAGE = re.compile(r"[A-Z_]+_IMAGE=[a-z0-9./-]+:[\w.-]+@sha256:[0-9a-f]{64}")
DOCUMENT = re.compile(r"^(?:(?:docs|site|screenshots)/.*\.(?:md|mdx|svg|png|jpg|yaml)|[^/]+\.md)$")
MADE_BY_TOOLS = re.compile(r"(?:^|/)(?:node_modules|dist|\.astro)/")


def git(*arguments):
    return subprocess.run(["git", *arguments], capture_output=True, text=True, check=True).stdout


def our_files():
    return [path for path in git("ls-files", "--cached", "--others", "--exclude-standard", "-z").split("\0") if path]


def suffix(path):
    name = path.rpartition("/")[2]
    if name.startswith("Dockerfile"):
        return "Dockerfile"
    ending = name[name.rfind("."):] if "." in name else ""
    return ALIASES.get(ending, ending)


def read(path):
    try:
        with open(path, encoding="utf-8") as handle:
            return handle.read()
    except FileNotFoundError:
        return ""


def python_comments(source):
    for token in tokenize.generate_tokens(io.StringIO(source).readline):
        if token.type == tokenize.COMMENT:
            yield token.start[0], token.string


def comments(source, kind):
    if kind == ".py":
        found = python_comments(source)
    elif kind in RULES:
        found = (
            (source.count("\n", 0, token.start("comment")) + 1, token.group("comment").splitlines()[0])
            for token in RULES[kind].finditer(source)
            if token.group("comment")
        )
    else:
        return
    for line, text in found:
        text = text.strip()
        if DIRECTIVES.fullmatch(text) or kind == ".yaml" and VERSION_NOTE.fullmatch(text):
            continue
        yield line, text


def check_comments():
    for path in our_files():
        if suffix(path) not in RULES and suffix(path) != ".py":
            continue
        for line, text in comments(read(path), suffix(path)):
            yield f"{path}:{line}: comment in code: {text[:80]}"


def check_documents():
    for entry in git("status", "--ignored", "--porcelain", "--untracked-files=all", "-z").split("\0"):
        path = entry[3:]
        if entry.startswith("!! ") and DOCUMENT.match(path) and not MADE_BY_TOOLS.search(path):
            yield f"{path}: a document that git ignores"


def workflow_pins(line):
    action = ACTION.search(line)
    if action and not PINNED_ACTION.fullmatch(action.group(1).strip()):
        yield f"action without a commit SHA: {action.group(1)}"
    image = JOB_IMAGE.search(line)
    if image and "@sha256:" not in image.group(1):
        yield f"image without a digest: {image.group(1)}"


def check_pins():
    for path in our_files():
        stages = {"scratch"}
        for number, line in enumerate(lines_with_pins(path), 1):
            if path.startswith(".github/"):
                for problem in workflow_pins(line):
                    yield f"{path}:{number}: {problem}"
            elif path.endswith("images.txt"):
                if line and not PINNED_IMAGE.fullmatch(line):
                    yield f"{path}:{number}: image without tag and digest: {line}"
            elif base := BASE_IMAGE.match(line):
                name, stage = base.groups()
                if name not in stages and "@sha256:" not in name and not name.startswith("$"):
                    yield f"{path}:{number}: image without a digest: {name}"
                stages.add(stage)


def lines_with_pins(path):
    wanted = path.startswith(".github/") or path.endswith("images.txt") or suffix(path) == "Dockerfile"
    return read(path).splitlines() if wanted else []


def published_ports(source):
    depth = None
    for number, line in enumerate(source.splitlines(), 1):
        if inline := INLINE_PORTS.match(line):
            yield from ((number, entry) for entry in inline.group(1).split(","))
        elif block := PORTS.match(line):
            depth = len(block.group(1))
        elif depth is not None and re.match(rf"\s{{{depth},}}- ", line):
            yield number, line.strip()[2:]
        else:
            depth = None
            if OTHER_WAYS_IN.search(line):
                yield number, line


def check_ports():
    for path in our_files():
        if path.startswith("deploy/") and suffix(path) == ".yaml":
            for number, entry in published_ports(read(path)):
                entry = entry.strip().strip("\"'")
                local = LOCAL_PORT.fullmatch(entry)
                if not local or not FIRST_PORT <= int(local.group(1)) <= LAST_PORT:
                    yield f"{path}:{number}: port outside {FIRST_PORT} to {LAST_PORT} or open to the network: {entry}"


def check_modules():
    workflow = read(".github/workflows/ci.yml")
    for module in MODULE.findall(read("pom.xml")):
        if not re.search(rf":{re.escape(module)}\b(?!-)", workflow):
            yield f"pom.xml: no job in ci.yml tests the module {module}"


def main():
    problems = [problem for check in (check_comments, check_documents, check_pins, check_ports, check_modules) for problem in check()]
    for problem in problems:
        print(problem)
    print(f"guards: {len(problems)} problems")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
