ifeq ($(shell uname),Darwin)
export ANDROID_HOME ?= $(HOME)/Library/Android/sdk
export JAVA_HOME ?= /Applications/Android Studio.app/Contents/jbr/Contents/Home
endif

VERSION := $(shell awk -F"'" '/^[[:space:]]*versionName /{print $$2}' app/build.gradle)
.PHONY: check build-debug build-release rustore-check
check:
	./gradlew :shared:jvmTest :app:testDebugUnitTest :app:lintDebug
	node --test scripts/rustore.test.mjs

build-debug:
	./gradlew assembleDebug

build-release:
	./gradlew assembleRelease
	./sign-local.sh "$(VERSION)"

rustore-check:
	node scripts/rustore.mjs "$(VERSION)" check
