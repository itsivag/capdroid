#!/bin/bash
# Closes demo phones 2 to 5 and whatever a broken-off take left behind. Phone 1 is not touched.
C=/Applications/CapDroid.app/Contents/Resources/capdroid
for n in 2 3 4 5; do (
  [ -f ~/.apkbox/$n/home/window.pid ] && kill "$(cat ~/.apkbox/$n/home/window.pid)" 2>/dev/null
  pkill -f -- "--phone $n home"; sleep 1
  for i in $($C --phone $n ps); do $C --phone $n stop -i "$i" >/dev/null 2>&1; done ) & done; wait
pkill -f stage/backdrop; ps -xo command | grep -E '\.apksim/[2-5]/run' | grep -vc grep
