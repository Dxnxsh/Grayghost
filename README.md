<div align="center">

<img src="./.github/readme-images/app-icon.png" alt="Grayghost icon" width="128"/>

# Grayghost

### Comic and manga reader for Android, with reading orders

Follow big comic events issue by issue, keep track of what you read, and read manga the way you're used to.<br/>
Based on [TachiyomiJ2K](https://github.com/Jays2Kings/tachiyomiJ2K).

[![License: Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-0877d2?labelColor=27303D)](./LICENSE)
![Android 8.0 or higher](https://img.shields.io/badge/Android-8.0%2B-3ddc84?labelColor=27303D)

<img src="./.github/readme-images/reading-orders.webp" alt="Reading orders in progress" width="31%"/>
<img src="./.github/readme-images/discover.webp" alt="Well-known events to discover" width="31%"/>
<img src="./.github/readme-images/reading-order.webp" alt="Page of a reading order" width="31%"/>

</div>

## Download

Get the app from the [releases page](https://github.com/Dxnxsh/Grayghost/releases/latest).

| File | For |
|---|---|
| `grayghost-arm64-v8a` | Most phones and tablets |
| `grayghost-armeabi-v7a` | Older devices |
| `grayghost` | Any device, if you're not sure |

*Requires Android 8.0 or higher.*

## Features

Grayghost adds reading orders and comic tracking to TachiyomiJ2K. Finding issues automatically and comic tracking rely on a third-party extension for BatCave, which is not part of this project. With other extensions, you choose the comics yourself.

### Reading orders

* Events, creator runs and character histories from the [CBL-ReadingLists](https://github.com/DieselTech/CBL-ReadingLists) project, without an account
* Suggestions for what is popular, on screen now, or coming to screen
* All issues in one list, in the right order, even when the story runs through many series
* Pick up where you left off, from the reading order or from Recents
* Issues you've already read are ticked off, and each comic's page shows the reading orders it's in
* Make your own reading lists, with comics or manga from any extension
* Open your own `.cbl` files

### Comic tracking

* **BatCave account:** syncs read issues and pages in both directions
* **[Metron](https://metron.cloud) and [VerseDB](https://versedb.com):** add the issues you read in Grayghost to your collection, marked as read
* **[League of Comic Geeks](https://leagueofcomicgeeks.com):** export what you read in Grayghost to a file for the site's Bulk Import, with a preview first

<details>
<summary><b>Features from TachiyomiJ2K</b></summary>

* Online reading from a variety of sources, and local reading of downloaded content
* A configurable reader with multiple viewers, reading directions and other settings
* Trackers: [MyAnimeList](https://myanimelist.net/), [AniList](https://anilist.co/), [Kitsu](https://kitsu.app/), [MangaUpdates](https://www.mangaupdates.com/), [Shikimori](https://shikimori.one), [Bangumi](https://bgm.tv/), [MangaBaka](https://mangabaka.org) and Hikka, plus Komga, Kavita and Suwayomi for your own server
* Categories, and dynamic categories that group your library by tag, tracking status, source and more
* Library as a single list, with a staggered grid and drag & drop sorting
* Details pages themed by their covers
* Two pages combined into one, for tablets
* Recents page with new chapters and where you left off
* Batch migration between sources
* Light and dark themes, and a stats page
* Scheduled library updates
* Backups of your library, made by hand or automatically

</details>

## Building

You need JDK 21 and the Android SDK, with `ANDROID_HOME` set to the folder of the SDK.

```bash
git clone https://github.com/Dxnxsh/Grayghost.git
cd Grayghost
./gradlew :app:assembleStandardRelease
```

The app files are then in `app/build/outputs/apk/standard/release`. If you're not sure which one you need, take `app-standard-universal-release.apk`. Your own build is signed with another key, so it can't be installed over a released version.

## Privacy

Grayghost has no ads and collects no usage statistics. The released version asks once whether it may send crash reports to the developer through Google Firebase. Nothing is sent unless you agree, and you can change this in **Settings > Security and privacy**.

## Problems and ideas

Found a bug or have an idea? [Open an issue](https://github.com/Dxnxsh/Grayghost/issues/new/choose), and check first that it isn't [already there](https://github.com/Dxnxsh/Grayghost/issues).

For a bug, please include:

* What you did, and what happened instead of what you expected
* The app version, your device and your Android version
* The crash log, if the app crashed: **Settings > Advanced > Dump crash logs**

Please don't report problems with Grayghost to TachiyomiJ2K or Mihon. Problems with an extension belong with the people who make that extension. For help with the app in general, see the [Mihon guides](https://mihon.app/docs/faq/general).

## Credits

* [TachiyomiJ2K](https://github.com/Jays2Kings/tachiyomiJ2K) by Jays2Kings, which this app is built on
* [Tachiyomi](https://github.com/tachiyomiorg), the original app, and [Mihon](https://github.com/mihonapp/mihon), which continues it
* [CBL-ReadingLists](https://github.com/DieselTech/CBL-ReadingLists) and the sites named with each list, for the reading orders
* [Wikipedia](https://www.wikipedia.org), for descriptions ([CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/)) and some of the covers
* [Grand Comics Database](https://www.comics.org) and [Metron](https://metron.cloud), for release dates

## Disclaimer

Grayghost is an independent, open source project. It is not affiliated with, endorsed by or sponsored by TachiyomiJ2K, Mihon, any content provider, any tracking service or any publisher.

This application does not host or distribute any content. Content is accessed through third-party extensions, which are not part of this project. Users are responsible for complying with the laws that apply to them and with the terms of the services they use.

All trademarks, characters and cover images are the property of their respective owners.

## License

    Copyright 2015 Javier Tomás

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.
