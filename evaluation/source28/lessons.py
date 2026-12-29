"""Check lesson links and exercise behavior offline. Requires a JDK 21 toolchain."""

import argparse
import re
import shutil
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
COURSE = ROOT / "docs/backend28"
SOURCE = COURSE / "OperatorLab.java"
IDS = [f"{n:02}" for n in range(1, 19)]


def check(ok, where):
    if not ok:
        raise ValueError(where)


def check_links(page):
    md = page.read_text("utf8")
    for link in re.findall(r"\]\(([^)]+)\)", md):
        if link.startswith(("https://", "http://", "#")):
            continue
        name, _, anchor = link.partition("#")
        path = (page.parent / name).resolve()
        check(path.exists(), f"{page.name} -> {link}")
        if re.fullmatch("L[0-9]+", anchor):
            lines = path.read_text("utf8").splitlines()
            num = int(anchor[1:])
            check(0 < num <= len(lines) and lines[num - 1].strip(), link)
            if name == SOURCE.name:
                check("// Lesson " + page.stem in lines[num - 1], link)
    return md


def check_pages():
    index = check_links(COURSE / "README.md")
    for key in IDS:
        page = COURSE / f"{key}.md"
        md = check_links(page)
        check(f"]({key}.md)" in index, page)
        check(md.count("```mermaid") == 1 and md.count("```") == 4, page)
        check(f"OperatorLab.java init {key}" in md, page)
        check(f"java Practice{key}.java" in md, page)
        check(md.count("？**") >= 3, page)
        check(md.count(".java#L") >= 3, page)
        test = re.search(r"打开 \[[^\]]+\]\(([^)]+Test.java)\)，右键 `(\w+)`", md)
        check(test, page)
        text = (page.parent / test[1]).read_text("utf8")
        check("void " + test[2] + "(" in text, test[2])
    print("PASS 18 chapters, relative links, code anchors and JUnit entry points")


def run(work, *cmd, failure=None):
    p = subprocess.run(
        cmd, check=False, cwd=work, capture_output=True, text=True, errors="replace"
    )
    if failure:
        check(p.returncode != 0 and failure in p.stderr, (cmd, p.stderr))
    else:
        check(p.returncode == 0, (cmd, p.stderr))
    return p.stdout


def exercises(work):
    copy = work / SOURCE.relative_to(ROOT)
    copy.parent.mkdir(parents=True)
    shutil.copyfile(SOURCE, copy)
    source = copy.read_text("utf8")
    run(work, "javac", "-encoding", "UTF-8", "--release", "21", "-d", ".", str(copy))
    check(
        run(work, "java", "OperatorLab", "all").splitlines()
        == ["PASS " + key for key in IDS],
        "all",
    )
    files = [f"Practice{key}.java" for key in IDS]
    for key in IDS:
        run(work, "java", "OperatorLab", "init", key)
    run(work, "java", "OperatorLab", "init", "01", failure="FileAlreadyExistsException")
    run(work, "java", "OperatorLab", "init", "19", failure="IllegalArgumentException")
    compile_all = ("javac", "-encoding", "UTF-8", "--release", "21", *files)
    run(work, *compile_all)
    for key, name in zip(IDS, files):
        run(
            work,
            "java",
            "Practice" + key,
            failure="UnsupportedOperationException: TODO " + key,
        )
        file = work / name
        text = file.read_text("utf8")
        stub = f'        throw new UnsupportedOperationException("TODO {key}");'
        check(text.count(stub) == 1, name)
        signature = text.split(stub)[0].splitlines()[-1]
        body = source.split(signature + "\n", 1)[1].split("\n    }", 1)[0]
        file.write_text(text.replace(stub, body), "utf8")
    run(work, *compile_all)
    for key in IDS:
        check(run(work, "java", "Practice" + key).strip() == "PASS " + key, key)
    print(
        "PASS 18 references, 18 unsolved and 18 solved worksheets, collision and ID guards"
    )


if __name__ == "__main__":
    cli = argparse.ArgumentParser()
    cli.add_argument("--java-only", action="store_true")
    if not cli.parse_args().java_only:
        check_pages()
    with tempfile.TemporaryDirectory() as folder:
        exercises(Path(folder))
