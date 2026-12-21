# SponsorSkip

An app that figures out which YouTube video you're watching, reads the segment data from SponsorBlock, and automatically skips sponsors, ads, self-plugs and whatever.

I made an AI create this after I got really frustrated listening to a video that had a Raid Shadow Legends sponsorship from 2021. I use the SponsorBlock chrome addon all the time, and I didn't find a good free SponsorBlock app. This app is only for Android, since Apple locks their stuff down very hard. There are no ads or monetization, simply because the work isn't really mine but rather the fine people who contribute to SponsorBlock.

## How it works

- It is a notification listener, because Android only gives media sessions to those.
- When the video changes it reads the title, channel and length.
- It searches youtube.com for that title and keeps the result with the same title and the same length.
- It asks SponsorBlock for the segments (only the first 4 hex digits of the video id).
- One timer to the next segment, then it seeks past it. It does not poll.

## Install

1. Download `SponsorSkip-1.0.apk` from [Releases](https://github.com/benedikthth/android-sponsorskip/releases/latest).
2. Open it on the phone, allow installing unknown apps, tap **Install**.
3. Open SponsorSkip, tap **Turn on** and allow notification access.
4. Tap **Keep SponsorSkip on**, then **Allow**.

Alternatively, build it yourself, or have your agent set it up on your phone via ADB, which is how I did it.

## Notes

Segments come from SponsorBlock. Android 14 or newer. The APK is signed with a local key, not a Play Store key.

## Test

- `CoreTest` covers the search parser (with a real search page), the match rule, the SponsorBlock parser and the skip decision.
- The debug build has `TestPlayer`, a fake media session for "8 PC Upgrades That Are Still Cheap". On the emulator:

```sh
adb shell cmd notification allow_listener app.spock.sponsorskip/app.spock.sponsorskip.Listener
adb shell am start -n app.spock.sponsorskip/app.spock.sponsorskip.TestPlayer --el pos 60000
adb logcat -s SponsorSkip SponsorSkipTest
```

On 2026-12-01 SponsorSkip skipped the sponsor at 71.9-98.4 s and the self-promo at 107.5-130.6 s.

## Build

```sh
cd android
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
