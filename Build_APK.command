#!/bin/bash

cd "$(dirname "$0")" || exit 1

# Always prefer Android Studio JBR (Java 17/21) so Kotlin 2.0 never hits Java 25 version-parse bugs
if [ -d "/Applications/Android Studio.app/Contents/jbr/Contents/Home" ]; then
  export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
elif /usr/libexec/java_home -v 21 >/dev/null 2>&1; then
  export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
elif /usr/libexec/java_home -v 17 >/dev/null 2>&1; then
  export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
fi

if [ -z "$ANDROID_HOME" ] && [ -d "$HOME/Library/Android/sdk" ]; then
  export ANDROID_HOME="$HOME/Library/Android/sdk"
fi

chmod +x ./gradlew

echo "Building Aurex Browser Release APK (aurex-browser.apk)..."
if ./gradlew assembleRelease --parallel --build-cache; then
  APK="app/build/outputs/apk/release/aurex-browser.apk"
  if [ -f "$APK" ]; then
    SIZE=$(du -h "$APK" | awk '{print $1}')
    echo ""
    echo "✅ Build successful: $APK ($SIZE)"
    open -R "$APK"
  else
    echo ""
    echo "⚠️ Build finished, lekin $APK nahi mila:"
    ls -la app/build/outputs/apk/release/ 2>/dev/null || true
  fi
else
  echo ""
  echo "❌ Build failed (exit code $?)."
fi

echo ""
read -n 1 -s -r -p "Press any key to close..."
