#!/usr/bin/env python3
#
# Copyright (c) 2026 Process Builders Initiative
# SPDX-License-Identifier: Apache-2.0
"""Checks what a build has put into a Maven repository on this machine, before anybody publishes it.

    bin/check-published.py <directory>

It has to be exactly the files bin/published-artifacts.sh names, all of one version. Each POM has to stand on its own, because the root POM
is not published, and to have what Maven Central asks for. The BOM has to name the published artifacts and the Process Engine API with the
versions the artifacts were built with, the module process tests are written with, and nothing else: what a BOM names can overrule the version an application has. A release must not
name a snapshot.
"""
import re
import subprocess
import sys
import xml.etree.ElementTree as ElementTree
from pathlib import Path

GROUP = "org.pbinitiative.zenbpm"
API = "dev.bpm-crafters."
BOM = "process-engine-adapter-zenbpm-bom"
# A process test needs it, and no published artifact brings it.
FOR_TESTS = (API + "process-engine-api-testing", "process-engine-api-testing-jgiven")
# The published artifact that names the version it has to have.
BUILT_WITH = (FOR_TESTS[0], "process-engine-api-testing-core")
REQUIRED = [
    "name", "description", "url", "licenses/license/name", "licenses/license/url", "developers/developer/name",
    "scm/connection", "scm/developerConnection", "scm/url",
]
# What only this build can use.
FORBIDDEN = ["parent", "modules", "build", "reporting", "profiles", "repositories", "pluginRepositories", "distributionManagement"]


def main(directory):
    group = Path(directory) / GROUP.replace(".", "/")
    versions = {folder.name for folder in group.glob("*/*") if folder.is_dir()}
    if len(versions) != 1:
        return [f"There have to be artifacts of one version below {group}, and there are {sorted(versions) or 'none'}."]
    version = versions.pop()
    problems = differences(group, version)
    poms = {file.parent.parent.name: read(file) for file in sorted(group.rglob("*.pom"))}
    for artifact, pom in poms.items():
        problems += [f"{artifact}: {problem}" for problem in problems_of(artifact, pom, version, poms)]
    if BOM in poms:
        problems += [f"{BOM}: {problem}" for problem in problems_of_bom(poms)]
    if not problems:
        print(f"{directory} has the {len(expected_files(version))} files of version {version}, and their POMs stand on their own.")
    return problems


def expected_files(version):
    script = Path(__file__).resolve().parent / "published-artifacts.sh"
    return subprocess.run([script, version], check=True, capture_output=True, text=True).stdout.splitlines()


def differences(group, version):
    """Without what Maven adds to every upload by itself. A snapshot has the time of its upload in place of the word."""
    added = re.compile(r"maven-metadata.*|.*\.(md5|sha1|sha256|sha512)")
    time = re.compile(re.escape("-" + version.removesuffix("-SNAPSHOT")) + r"-\d{8}\.\d{6}-\d+")
    found = {
        f"{file.parent.parent.name}/{time.sub('-' + version, file.name)}"
        for file in group.rglob("*") if file.is_file() and not added.fullmatch(file.name)
    }
    expected = set(expected_files(version))
    return [f"missing: {file}" for file in sorted(expected - found)] + [f"not to be published: {file}" for file in sorted(found - expected)]


def problems_of(artifact, pom, version, poms):
    yield from (f"has no <{path}>" for path in REQUIRED if not text(pom, path))
    yield from (f"has a <{name}>, which only this build can use" for name in FORBIDDEN if pom.find(name) is not None)
    if (text(pom, "groupId"), text(pom, "artifactId"), text(pom, "version")) != (GROUP, artifact, version):
        yield "does not name itself"
    if pom.find("dependencyManagement") is not None and artifact != BOM:
        yield "manages versions, which only the BOM may do"
    for (group, name), (used, scope) in dependencies(pom).items():
        if not used or "$" in used:
            yield f"names {name} without a version anybody can read: '{used}'"
        if scope in ("test", "import"):
            yield f"names {name} with the scope {scope}"
        if group == GROUP and name not in poms:
            yield f"names {name}, which is not published"
        if group == GROUP and used != version:
            yield f"names {name} in the version {used}"
        if used.endswith("-SNAPSHOT") and not version.endswith("-SNAPSHOT"):
            yield f"is a release and names the snapshot {name} {used}"


def problems_of_bom(poms):
    if text(poms[BOM], "packaging") != "pom":
        yield "is no <packaging>pom</packaging>, so it would have to come with a jar"
    managed = {key: version for key, (version, _) in dependencies(poms[BOM]).items()}
    needed = {(GROUP, artifact): text(pom, "version") for artifact, pom in poms.items() if artifact != BOM}
    for artifact, pom in poms.items():
        needed.update({key: version for key, (version, _) in dependencies(pom).items() if key[0].startswith(API) and artifact != BOM})
    needed[FOR_TESTS] = needed.get(BUILT_WITH, f"of {BUILT_WITH[1]}, which no published artifact names")
    yield from (f"does not manage {name} in the version {version}" for (group, name), version in needed.items() if managed.get((group, name)) != version)
    for group, name in managed.keys() - needed.keys():
        yield f"manages {name}, which no published artifact names" if group.startswith((GROUP, API)) else f"manages {name}, which is the application's to choose"


def dependencies(pom):
    """Those of an artifact, or those the BOM manages, by group and name: the version as a reader of this POM sees it, and the scope."""
    values = {element.tag: element.text or "" for element in pom.iterfind("properties/*")} | {"project.version": text(pom, "version")}
    return {
        (text(entry, "groupId"), text(entry, "artifactId")):
            (re.sub(r"\$\{([^}]+)}", lambda name: values.get(name[1], name[0]), text(entry, "version")), text(entry, "scope"))
        for entry in pom.iterfind(".//dependency")
    }


def text(element, path):
    return (element.findtext(path) or "").strip()


def read(file):
    """Without the namespace, which would have to stand in front of every name."""
    root = ElementTree.parse(file).getroot()
    for element in root.iter():
        element.tag = element.tag.rpartition("}")[2]
    return root


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    found = main(sys.argv[1])
    if found:
        sys.exit("\n".join(found))
