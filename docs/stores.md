# GitHub, Google Play and F-Droid

One source gives three builds. `-Pbushline.channel=` chooses:

| | `github` (default) | `play` | `fdroid` |
| --- | --- | --- | --- |
| File | signed APK | signed AAB | F-Droid builds and signs its own APK |
| Updates | the app itself | Google Play | F-Droid |
| `REQUEST_INSTALL_PACKAGES` | yes | no | no |
| Updater code | `src/updates` | none (`src/noUpdates`) | none (`src/noUpdates`) |
| Libraries and dex | [compressed](release.md#how-the-apk-is-packed) | stored, as Google Play compresses the download | compressed |

Neither store takes an app that updates itself, so the code is left out of their builds rather than switched off. `./gradlew` fails a signed release that does not name its channel, and a signed bundle for `github`.

The three do not update each other. Android accepts an update only if it has the same signature, and F-Droid signs with its own key. Google Play does too, unless Bushline's own release key is given to Play App Signing. Moving between them means uninstalling, which deletes the Library, so export it as GPX first.

## The updater

`Updater.kt` asks GitHub's API for the newest release, pre-releases included, when the app comes to the front, once a day at most. It fetches the APK on an unmetered network, or on any network when the user taps Download, and goes on where a download was cut off. It compares the file with the SHA-256 that GitHub publishes, and its package, version and signing certificate with those of the installed app. Android checks the signature again. The user starts the installation, and it cannot start during a walk because it ends the app. The switch in **Library → About Bushline** turns the daily check off. Debug and benchmark builds have no updater, as releases have another key.

### Releasing on GitHub

1. Raise `bushline.build` (or `bushline.version`) in `gradle.properties` and `bushline.versionCode` with it, add `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt` (500 characters at most) and commit.
2. Run `tooling/topo/build.sh`, build with `-Pbushline.channel=github` and archive the APK with its `mapping.txt` ([release.md](release.md)).
3. Publish a release tagged `v<version>-build.<build>`, such as `v0.1.0-build.12`, with exactly one `.apk`. The updater and the download page read version, address, size and checksum from it, and ignore anything of another shape.

Publishing offers it to every installed app within a day and deploys the download page. **A pre-release goes to everyone too.** Only a draft is offered to nobody. To withdraw a release, delete it or turn it back into a draft: phones that have not installed it drop it at their next check. Installed copies cannot go back, so fix forward with a higher build.

## Listing

`fastlane/metadata/android/en-US/` holds the title, descriptions, icon, feature graphic, screenshots (on a 1200 × 2400 canvas, as Google Play takes nothing longer than 2:1) and changelogs. F-Droid reads that folder from the repository. For Google Play upload the same files by hand or with `fastlane supply`. The privacy policy is the website's `/privacy` page (`web/privacy.html`): change it in the same commit as anything the app stores or sends.

## Google Play

Ready: the bundle, listing, privacy policy and the answers below. Left, for the account's owner:

1. Create the developer account. Google verifies the identity. For a personal account made after 13 November 2023 it also wants a [closed test with 12 testers for 14 days](https://support.google.com/googleplay/android-developer/answer/14151465) before production.
2. Choose the app signing key when creating the app. This cannot be changed freely later. Bushline's release key lets a phone move between GitHub and Play without losing data. A key made by Google keeps that one out of Google's hands.
3. Upload the AAB to the closed track and fill in the forms: answers below, longer text in [play-text.md](play-text.md).

| Form | Answer |
| --- | --- |
| Category, price, ads | Maps and navigation (or Travel and local), free, no ads |
| App access | Everything is available without an account |
| Target audience | 18 and over, or 13 and over. Not designed for children |
| Government app | No. DOC and LINZ data is used under CC BY 4.0, and the listing says that Bushline is not affiliated |
| Location permission | Precise location in the foreground only. `ACCESS_BACKGROUND_LOCATION` is not requested |
| Foreground service, `location` | Bushline runs a location foreground service only when the user starts recording a walk or following a route. This lets recording and route following continue with the screen off. While active, an ongoing notification stays visible with Pause and End controls. The service stops when the user ends the walk. Google asks for a video: start a recording, turn the screen off and on, show the notification, end it |
| User-initiated data transfer job | Downloads of offline maps that the user starts, with progress in a notification |
| Data safety: collected | None of the listed types is collected by Bushline: position, routes and walks stay on the phone. Review this if the server starts to keep request logs. Requests for map tiles show roughly which area is viewed, are used only to answer them and are described in the privacy policy |
| Data safety: shared | None. Exporting GPX and tile layers that the user adds are the user's own actions |
| Data safety: practices | Encrypted in transit. There is no account. Data is deleted by clearing the app's data or uninstalling |

## F-Droid

F-Droid needs public source under a free licence, and builds the app from it. Ready: the licence, the `fdroid` channel, the listing, no Google libraries, and an APK without Google's encrypted dependency list. [`tooling/fdroid/nz.bushline.app.yml`](../tooling/fdroid/nz.bushline.app.yml) is a draft of the recipe. Left:

1. Fill in the map server's address, which is kept out of this repository.
2. Fork [fdroiddata](https://gitlab.com/fdroid/fdroiddata), add the recipe as `metadata/nz.bushline.app.yml`, run its CI and open a merge request.

What reviewers are likely to ask about:

- **The Blood compiler.** `tooling/blood.sh` downloads a pinned binary of it (MIT licence). F-Droid prefers tools from Debian or built from source, so this may have to be built in the recipe.
- **MapLibre.** `tooling/maplibre/build.py` builds the fork from pinned sources. Nothing prebuilt is in the repository.
- **`TetheredNet`.** The app downloads its maps from one server, whose address is fixed when it is built. The server and the map builders are in this repository. The recipe declares this.
