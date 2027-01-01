## Snapshots
Currently (as of Dec 2023), Desktop and Android snapshots have been automated via GithubActions. 

You can see the workflows here.
[![Create Desktop/Android Snapshot](https://github.com/Card-Forge/forge/actions/workflows/snapshot-both-pc-android.yml/badge.svg)](https://github.com/Card-Forge/forge/actions/workflows/snapshot-both-pc-android.yml)
These run daily at around 2pm ET time for people looking for them. The upload scripts should take care of removing the previous files uploaded on the last run. If necessary, you can run these scripts manually. Occasionally these builds fail to upload due to unclear reasons. Retrying the snapshot usually seems to fix the issue. (As of 2/23/2025, the tag is tagging an old SHA. We'll try to resolve that, but know that the snapshot file time represents which code is utilized.)

The latest daily snapshots can be found [here](https://github.com/Card-Forge/forge/releases/tag/daily-snapshots)

## Version Numbers
The version is `versionCode` in the root `pom.xml`, such as `2.0.17`. The release workflow raises the last number after each release.
* A release is named after the version, such as `2.0.17`.
* A snapshot adds its build date as year.month.day, such as `2.0.17-SNAPSHOT-2027.01.01`.
* Android's own `versionCode` is a number made from the version and a two-digit-year build date, such as `2017270101`. Android refuses to install an update with a lower number. The largest it allows is `2147483647`, so version 2.1.48 and later, including 2.2 and 3.0, need a new format. The last number also cannot go above 99. The Android build fails if either limit is passed.

## Releases
Currently (as of Dec 2023), Desktop releases run an automated script with a few manual pieces. 

Currently (as of Dec 4, 2023), Android releases are not run. Although, hopefully with the Android snapshot now automated we'll be able to get back to getting a full release for Android as well. 

### Desktop Release Process
It would be useful for other people to be comfortable with the release process. Currently, GitHub has the secrets required to add a snapshot or full release, so it's mostly just running through the steps below to kick off and validate a release. 

1. Run Build
* Verify test suite is passing on the repo
[![Test build](https://github.com/Card-Forge/forge/actions/workflows/test-build.yaml/badge.svg?branch=master)](https://github.com/Card-Forge/forge/actions/workflows/test-build.yaml)
* Create a new branch from the default branch
* Run the https://github.com/Card-Forge/forge/actions/workflows/maven-publish.yml workflow on the new branch
2. Verify
* After it completes, download the finished package. Extract it and do a quick verification that it works.
3. Merge
* Create a PR from your branch and get it merged as quickly as you can (ideally before other PRs are merged). 
* The workflow creates the release and uploads its files. Check that they include the files listed under [Incremental Updates](#incremental-updates).
4. Marketing
* Advertise in the #announcements channel in the Discord

## Incremental Updates
Android and the Forge Launcher download only the files that changed between builds, instead of the whole package. Both compare the installed files with a manifest published in each build, then fetch the changed files from inside the published archives. The shared code is in `forge-gui` (`forge.update`).

Each build includes these files for it:
* `assets.manifest.gz`: the manifest. It lists every file in the archives below, with its hash, its module and its position in the archive.
* `assets.zip`: resources. Android also downloads this in full if an incremental update isn't possible.
* `cardsfolder.zip`: card scripts. They are also inside `assets.zip`, but this separate copy lets a single changed script be downloaded.
* `forge-clients.zip`: the clients, their start scripts and docs. Only the Forge Launcher uses it.
* `forge-launcher.jar`: the launcher itself, for new desktop installs.

`.github/scripts/release-manifest.sh` adds the desktop files and writes the manifest once the archives are built. The manifest only matches the archives it was built from, so always upload them together from the same build.
