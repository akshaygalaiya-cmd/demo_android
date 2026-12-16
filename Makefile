export JAVA_HOME ?= /usr/lib/jvm/java-17-openjdk-amd64
ADB ?= $(or $(ANDROID_HOME),$(HOME)/android-sdk)/platform-tools/adb
PKG := com.lloyds.wealth.demo
AVD ?= devin

.PHONY: build test lint install run qa emulator screenshot

build:
	./gradlew :LloydsWealthApp:assembleDebug

test:
	./gradlew :LloydsWealthApp:testDebugUnitTest

lint:
	./gradlew :LloydsWealthApp:lintDebug

install: build
	$(ADB) install -r LloydsWealthApp/build/outputs/apk/debug/LloydsWealthApp-debug.apk

# Failure reports stay off: no alert base URL is configured and disableFailureReports is forced.
run: install
	$(ADB) shell am start -n $(PKG)/.MainActivity --ez disableFailureReports true

qa:
	scripts/qa-android.sh

emulator:
	emulator -avd $(AVD) -no-audio -gpu swiftshader_indirect -no-snapshot -no-boot-anim

screenshot:
	$(ADB) exec-out screencap -p > shot.png
