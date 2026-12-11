#!/bin/bash
# Una voz de prueba para los subtítulos automáticos.
sudo apt-get install -y -qq espeak-ng >/dev/null || (sudo apt-get update -qq && sudo apt-get install -y -qq espeak-ng >/dev/null)
espeak-ng -v es -s 125 -w voz.wav "hola mundo. esta es una prueba de video. uno dos tres cuatro cinco."
adb push voz.wav /data/local/tmp/voz.wav
gradle connectedDebugAndroidTest --stacktrace
result=$?
mkdir -p capturas
adb pull /data/local/tmp/shots/. capturas/
[ $result -ne 0 ] && adb logcat -d | grep -E "VOZ|AndroidRuntime|TestRunner|ExportException|Transformer" | tail -80
adb logcat -d -s VOZ
exit $result
