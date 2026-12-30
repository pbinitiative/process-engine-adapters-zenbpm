#!/usr/bin/env python3
# Copyright (c) 2026 Process Builders Initiative
# SPDX-License-Identifier: Apache-2.0
#
# Lists the tests a build skipped, each with its reason, and fails when one is among them that is not known here:
#   bin/list-skipped-tests.py [root of the repository]
# Maven says how many tests were skipped and names none, and a test that begins to be skipped fails nothing. So CI runs this
# after the build and writes the list, which is Markdown, into the summary of the job. It reads the reports the last build left
# below 'target', of the modules it built.
"""Lists the skipped tests of the last build and fails for one that is not a known exclusion."""
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

# The class and the test. Why it is excluded says the runner of its suite, and with it the report.
KNOWN = {
    'MessageAndSignalCompatibilityIT.adapter delivers a signal to the waiting process',
}


def skipped_tests(report):
    """The skipped tests of one report, as pairs of a name and a reason."""
    for case in ET.parse(report).getroot().iter('testcase'):
        skipped = case.find('skipped')
        if skipped is not None:
            name = case.get('name', '').removesuffix('()')
            yield f"{case.get('classname', '').rpartition('.')[2]}.{name}", skipped.get('message') or 'no reason given'


def main(root):
    reports = sorted(report for kind in ('surefire', 'failsafe') for report in root.glob(f'**/target/{kind}-reports/TEST-*.xml'))
    if not reports:
        print(f'There is no test report below {root}. Build the project first.', file=sys.stderr)
        return 2
    skipped = [test for report in reports for test in skipped_tests(report)]
    print('### Skipped tests\n')
    for name, reason in skipped:
        print(f"- `{name}`: {reason}{'' if name in KNOWN else ' **This one is not a known exclusion.**'}")
    if not skipped:
        print('None.')
    unknown = [name for name, _ in skipped if name not in KNOWN]
    if unknown:
        print(f"{len(unknown)} tests were skipped that are no known exclusion: {', '.join(unknown)}", file=sys.stderr)
    return 1 if unknown else 0


if __name__ == '__main__':
    sys.exit(main(Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parent.parent))
