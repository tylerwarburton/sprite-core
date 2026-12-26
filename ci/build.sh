#!/usr/bin/env bash
# TEST BRANCH ONLY, never merge: records on simulated Android devices instead of building a release.
exec timeout -k 10 2400 bash ci/recorder-lab.sh V
