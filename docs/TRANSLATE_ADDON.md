# The Translation Add-On

This document explains the "mlkit" translation add-on.

## 1. Purpose

The app can translate an APK offline, with ML Kit by Google.
ML Kit and its English-Hebrew model are large.
The base app does not carry them.
A separate add-on file carries them instead.

## 2. The Add-On Module

The add-on is the Gradle module `:mlkit`.
The module uses the `com.android.dynamic-feature` plugin.
The module has no `AndroidManifest.xml` `<application>` element.
The module shares the base app's application class and resources.

The module's manifest sets `dist:fusing dist:include="false"`.
"True" merges the module's manifest components into the base app too.
ML Kit declares a content provider and a service in its own manifest.
Android starts a declared content provider before `Application#onCreate` runs.
"True" once crashed the base app on every launch, with no add-on installed.
The crash happened because the base app declared those components, with no matching classes.
Keep `dist:include="false"`, so none of this merges into the base app.

The module depends on `project(':app')` and on `com.google.mlkit:translate`.
The base app depends on neither.
The base app depends only on the interface `TranslateEngine`.
The class `MlKitTranslateEngineImpl` implements `TranslateEngine` inside the module.

The base app class `MlKitTranslator` loads `MlKitTranslateEngineImpl` by reflection.
The base app calls `Class.forName` with the module's class name.
This call fails until a device installs the add-on.
Check `MlKitTranslator.isAddonInstalled` before you offer offline translation.

## 3. The Pre-Seeded Model

The module ships a zip asset named `mlkit_seed.zip`.
The CI workflow creates this asset before every build.
The workflow downloads a model file and extracts `assets/mlkit_seed/no_backup/*`.
The workflow re-packs those files into `mlkit_seed.zip`, with no path prefix.

`MlKitTranslateEngineImpl` extracts `mlkit_seed.zip` into the app's "no backup" directory.
This extraction happens once, the first time the add-on runs.
ML Kit then treats the English-Hebrew model as already downloaded.

## 4. How The Add-On Is Built

CI does not build an installable APK for this project anymore.
CI runs `./gradlew bundleFullRelease` and produces one Android App Bundle (`.aab`).
CI uploads the raw bundle as the release asset. CI never holds the signing keystore.

A maintainer signs and extracts the bundle on a separate machine, with these steps:

1. Download `bundletool` (a plain executable jar from the `google/bundletool` project).
2. Run `bundletool build-apks`, with the project's own signing keystore.
3. Point `--bundle` at the downloaded `.aab` file.
4. Read the result `.apks` file as a zip archive.
5. Copy out `splits/base-master.apk`. This file is the base app.
6. Copy out `splits/mlkit-master.apk`. This file is the add-on.
7. Rename `mlkit-master.apk` to a plain `.apk` file name, for example `MP-Translate-Addon.apk`.

The `bundle { abi {...}; density {...}; language {...} }` block in `app/build.gradle` matters here.
This block tells bundletool to keep one master APK for each module.
Without this block, bundletool could split `mlkit-master.apk` further, by CPU type or language.
A further split would leave one extracted file short of the whole add-on.

## 5. How A Device Installs The Add-On

The add-on file is a normal split APK, not a normal standalone app.
The system cannot install the add-on file alone, with a plain tap.
A plain tap on the add-on file fails, because the file has no launchable application.

The app installs the add-on into itself instead, through `PackageInstaller`.
See `InstallUtil.installOwnAddonWithDialog` and `ApkInstallDialogHelper.installOwnAddon`.
This method creates one session and targets the app's own already-installed package.
This method never uses the plain single-APK install flow for the add-on file.

The system still shows one short confirmation dialog during this install.
A normal, side-loaded app cannot skip this one confirmation dialog.
Only a platform-signed system app can install packages with no user action at all.

The app must restart once after the add-on installs.
Android loads a newly-installed split's code only at the next app launch.
The install-complete dialog's "Launch" button restarts the app, for this reason.

## 6. If A Device Tries The Wrong File

A device may try to install `mlkit-master.apk` directly, outside the app.
This install attempt fails, because the base app's manifest is not inside that file.
A device may also try this install attempt before the base app exists on the device.
This install attempt fails the same way, for the same reason.

Only `InstallUtil.installOwnAddonWithDialog`, inside an installed base app, can add this file.
