#!/bin/bash
gradle connectedDebugAndroidTest --stacktrace
result=$?
mkdir -p capturas
adb pull /data/local/tmp/shots/. capturas/
[ $result -ne 0 ] && adb logcat -d | grep -E "AndroidRuntime|TestRunner|ExportException|Transformer" | tail -80
exit $result
