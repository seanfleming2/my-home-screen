# My Home Screen

A calm, fast, ad-free home screen for Fire TV sticks. It shows what you watched recently, then one row for each streaming app with its featured shows. It's free, and you build and install it yourself.

- **Rows for your apps:** Netflix, Peacock, HBO Max, Disney+, Apple TV, Prime Video, Paramount+ and YouTube TV, plus a row for everything else you've installed
- **Recently watched** across apps, kept on the stick
- **Search** that shows which of your apps has a title, and whether it's included, free, or to rent or buy
- **Live channels** from YouTube TV, with what's on now where the guide knows
- **Light and dark** that follow sunrise and sunset, navigation sounds, and a video screensaver
- **Daily show updates** made by the stick itself

It's one native Java app with no libraries, no ads and no tracking.

> **App icons and channel pictures aren't included.** Logos and show artwork belong to their owners. The scripts fetch most of them from TMDB with your own free key, and installed apps show their own icons. You may need to provide the rest yourself. See [Add your own pictures](#add-your-own-pictures).

## Will it work on my stick?

It needs a stick that runs **Fire OS**, which is based on Android. Newer sticks that run **Vega OS**, such as the Fire TV Stick 4K Select and the 2026 Fire TV Stick HD, can't install Android apps, so it won't work there. AFTVnews keeps [a list of Vega OS models](https://www.aftvnews.com/these-are-the-fire-tvs-that-dont-support-sideloading-or-downloader-due-to-vega-os/).

| Tested on | Home button opens this screen |
|---|---|
| Fire OS 8.1.8.6 (Android 11), model AFTMA08C15 | Yes |
| Fire OS 6.7.1.1 (Android 7.1), first Fire TV Stick 4K, AFTMM | No, Fire OS blocks it. It opens by itself after a restart |

It's made for the US: the services, ratings and TV guide are American.

## Install it

You need a computer with macOS (the steps below) or Linux, on the same network as the stick. Only macOS has been tested.

**1. Get the tools.** Node 22 or newer, a JDK, and the Android SDK. With [Homebrew](https://brew.sh):

```bash
brew install node openjdk@21
brew install --cask android-commandlinetools android-platform-tools
export JAVA_HOME="$(brew --prefix openjdk@21)/libexec/openjdk.jdk/Contents/Home"
export ANDROID_HOME="$(brew --prefix)/share/android-commandlinetools"
sdkmanager "platforms;android-30" "build-tools;35.0.0"
```

On Linux, set `JAVA_HOME` and `ANDROID_HOME` to your own folders, and install `zip` and `rsvg-convert` too.

**2. Get this project.**

```bash
git clone https://github.com/seanfleming2/my-home-screen.git
cd my-home-screen
```

**3. Add a TMDB key.** Shows, artwork and search come from [TMDB](https://www.themoviedb.org/settings/api). A key is free for non-commercial use. Copy the "API Read Access Token", run this, and paste it:

```bash
bash scripts/save-key.sh
```

It's saved in `.env`, which git ignores, and the shows are fetched. If you use YouTube TV, get its channel logos and daytime show pictures too:

```bash
node scripts/fetch-logos.mjs
node scripts/fetch-daytime.mjs
```

**4. Build.**

```bash
bash launcher/build.sh
```

This makes `launcher/build/launcher.apk`. **Your TMDB key is inside that file, so don't share it.** `NO_KEY=1 bash launcher/build.sh` leaves the key out, but then search only covers saved titles and the shows never update.

**5. Install it on the stick.** On the stick, turn on ADB debugging in Settings > My Fire TV > Developer Options ([Amazon's guide](https://developer.amazon.com/docs/fire-tv/connecting-adb-to-device.html)). Find its address under Settings > My Fire TV > About > Network, then:

```bash
adb connect YOUR_STICK_ADDRESS:5555
adb install -r launcher/build/launcher.apk
```

Choose Allow on the TV when it asks. My Home Screen now appears with your apps.

Keep the `launcher/signing/` folder the build made. Updates must be signed with the same key, or you'll have to uninstall first and lose your layout.

## Optional extras

Each of these gives the app more access, so turn on only what you want.

**Make the Home button open it** (Fire OS 8). An accessibility service notices when Amazon's home screen opens, and opens this one instead. It can't read what's on screen or what you type. Amazon's screen may flash first.

```bash
adb shell settings put secure enabled_accessibility_services local.firestick.launcher/local.firestick.launcher.HomeService
adb shell settings put secure accessibility_enabled 1
```

This replaces any accessibility service that's already on, such as a screen reader. To undo it:

```bash
adb shell settings delete secure enabled_accessibility_services
adb shell settings put secure accessibility_enabled 0
```

The house icon at the top always opens Amazon's own home screen.

**Show YouTube TV's channels:**

```bash
adb shell pm grant local.firestick.launcher android.permission.READ_TV_LISTINGS
```

**Know what's playing**, for a more accurate Recently watched row. This uses Android's notification access, but the app disconnects from notifications at once and doesn't receive them. Titles are looked up on TMDB to find a picture.

```bash
adb shell cmd notification allow_listener local.firestick.launcher/local.firestick.launcher.AccessService
```

On Fire OS 6, use `adb shell settings put secure enabled_notification_listeners local.firestick.launcher/local.firestick.launcher.AccessService` instead. Without this access, Recently watched goes by what you open from this screen. Turn it off any time in Customize > About and reset > Track what's playing.

## Add your own pictures

These folders don't exist until you make them, and git ignores them, so your pictures stay on your computer. Build and install again after adding any.

| For | Put it in | Named |
|---|---|---|
| A channel's logo or card | `launcher/logo/` | The channel's name in small letters and digits only, `.png`. "Channel 4 HD" is `channel4hd.png` |
| A live show's picture | `launcher/show/` | The show's title in small letters and digits only, `.jpg` |

A solid picture shaped 16:9 fills the whole card. One with a clear background sits on white. Yours always win over fetched ones, and a channel without any picture shows its name. Only use pictures you're allowed to use.

## Make it yours

Most things change on the TV: open **Customize** at the top, or hold OK on anything. A few are set in the code before you build:

| What | Where |
|---|---|
| Your city, for sunrise and sunset (starts as New York) | `PLACE`, `LAT` and `LON` in `Sun.java` |
| Your local TV stations and their networks | `STATIONS` in `Guide.java`, `NETWORK` in `Listings.java`, and `CHANNELS` in `scripts/fetch-logos.mjs` |
| Channels to leave out for good | `SKIP` in `Listings.java` |
| Which services count as included in each app. Hulu counts as part of Disney+ | `INCLUDED` in both `Titles.java` and `scripts/fetch-details.mjs` |
| How featured shows are picked | `scripts/services.json` |
| The navigation sounds | `scripts/make-sounds.mjs` |

The Java files are in `launcher/src/local/firestick/launcher/`.

`prototype/index.html` is a browser version for trying design changes. Open it directly: arrows move, Enter selects, Esc is Back, M is Menu.

## Good to know

- **Direct links vary.** Most Netflix, Disney+ and Apple TV titles open on their own page, and some HBO Max and Prime Video ones do. The rest just open the app, as do Peacock and Paramount+.
- **"Included" means the service carries it.** The app doesn't know which plan you pay for.
- **The live guide is partial.** It covers mostly national networks and cable news.
- **The screensaver** streams Apple's own Apple TV videos from Apple's servers and uses 2 to 3 GB an hour. It isn't an official Apple feature and could stop working. Turn it off in Customize.
- **Updates to Fire OS or the streaming apps** can break the Home button or the links.
- **What goes online:** searches and title lookups go to TMDB and Wikidata, the guide comes from TVmaze, and videos from Apple. A speed log stays on the stick and holds no titles or searches. Read it with `STICK=YOUR_STICK_ADDRESS:5555 node scripts/speed-report.mjs`.

**To remove it:** undo the Home button first if you turned it on, then run `adb uninstall local.firestick.launcher`.

## License and credits

The code is under the [MIT License](LICENSE): use it, change it and share it, including commercially, as long as you keep the notice. It comes with no warranty. The license covers this code only, not the services it uses or anything the scripts download.

- This product uses the TMDB API but is not endorsed or certified by TMDB. [Its terms](https://www.themoviedb.org/api-terms-of-use) allow free use only for non-commercial purposes.
- Streaming availability comes from JustWatch, through TMDB.
- TV listings come from [TVmaze](https://www.tvmaze.com), CC BY-SA.
- Links to titles come from [Wikidata](https://www.wikidata.org).
- Icons in the app's own buttons are from [Gentleface](https://gentleface.com), MIT. See `launcher/icons-LICENSE.txt`.

This is a personal project. It isn't connected to or endorsed by Amazon, Apple, Google or any streaming service, and their names belong to them.
