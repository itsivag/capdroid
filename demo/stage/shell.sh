#!/bin/bash
# The terminal in the videos. It types each line it gets through the pipe, then really runs it. A line that starts with @ runs unseen.
cd "$(dirname "$(readlink -f "$0")")/../apks"
export PATH="/Applications/CapDroid.app/Contents/Resources:$HOME/Library/Android/sdk/platform-tools:$PATH" ANDROID_SERIAL="$(cat /tmp/capdroid-demo.serial 2>/dev/null)"
pipe=/tmp/capdroid-demo.pipe; rm -f $pipe; mkfifo $pipe; exec 3<>$pipe
printf '\033]0;Terminal\007\033]7;\007\033[?25l'; clear     # ?25l hides the cursor, whose outline Terminal leaves behind in thin lines
prompt() { printf '\033[1;32m$\033[0m '; }
prompt
while IFS= read -r line <&3; do
  case "$line" in
    @clear) clear; prompt; continue;;
    @quit) exit;;
    @*) eval "${line#@}"; continue;;
  esac
  for ((i = 0; i < ${#line}; i++)); do printf %s "${line:i:1}"; sleep 0.0$((RANDOM % 4 + 2)); done
  sleep 0.35; echo; eval "$line" 2>&1; echo; prompt
done
