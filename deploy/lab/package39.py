"""Bundle only compiled service tests, classes and their Maven dependencies, never XML reports."""

import os
from pathlib import Path
from xml.etree import ElementTree
from zipfile import ZIP_STORED, ZipFile

here = Path(".m2/reg39")
service = Path("rerag-app/rerag-service/target")
report = next(
    (service / "surefire-reports").glob("TEST-*JdbcConversationStorePostgresTest.xml")
)
cp = ElementTree.parse(report).find(".//property[@name='java.class.path']")
paths = [Path(s) for s in cp.get("value").split(os.pathsep)]
launcher = next(p for p in paths if p.name.startswith("junit-platform-engine-"))
version = launcher.stem.removeprefix("junit-platform-engine-")
paths.append(
    launcher.parents[2]
    / "junit-platform-launcher"
    / version
    / f"junit-platform-launcher-{version}.jar"
)
with ZipFile(here / "it39.zip", "w", compression=ZIP_STORED) as out:
    for i, path in enumerate(paths):
        if path.is_dir():
            assert path.resolve() in {
                (service / "test-classes").resolve(),
                (service / "classes").resolve(),
            }
            for child in path.rglob("*"):
                if child.is_file() and (
                    child.suffix in {".class", ".sql", ".imports"}
                    or child.name == "synthetic-telecom-eval.json"
                ):
                    out.write(child, "classes/" + child.relative_to(path).as_posix())
        else:
            assert path.suffix == ".jar" and (
                path.resolve().is_relative_to(Path(".m2/repository").resolve())
                or path.resolve().is_relative_to(
                    Path("rerag-app/rerag-common/target").resolve()
                )
            )
            out.write(path, f"lib/{i:03d}-{path.name}")
    out.write(here / "Integration39.class", "classes/Integration39.class")
    out.write("deploy/lab/integration39.sh", "integration39.sh")
