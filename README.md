# react-native-step-tracker-pro

Android step tracking for React Native that keeps counting when the app is
closed, the screen is locked, the process is killed, or the phone reboots —
and keeps the number moving when a watch or another app is also counting.
Hardware sensor → foreground service → Room → Health Connect.

**Android here; iOS with a companion package.** This package is the Android
implementation and the JavaScript API. On iOS, also install
[`react-native-step-tracker-pro-ios`](https://www.npmjs.com/package/react-native-step-tracker-pro-ios)
(2.11+): it registers the same native module over CMPedometer, Apple Health
and App Attest, so the same JavaScript - the same calls, return shapes,
events and signed snapshot - runs on an iPhone unchanged, with
`isSupported()` true. What differs on iOS is listed in that package's
`docs/IOS_DIFFERENCES.md`.

Without the companion, iOS is inert rather than broken - this package adds no
pod, `isSupported()` returns `false`, every method rejects with
`E_UNSUPPORTED_PLATFORM`, and `addListener` returns a no-op subscription - so
a cross-platform app can import it unconditionally and branch on
`isSupported()`.

```ts
import StepTracker from "react-native-step-tracker-pro";

await StepTracker.initialize({ height: 175, weight: 75, dailyGoal: 10000 });
await StepTracker.requestPermissions();
await StepTracker.startTracking();

StepTracker.addListener("stepsChanged", (data) => console.log(data.steps));
```

## Three ways to use it

| Mode | What counts | Guide |
|---|---|---|
| **Native sensor only** | the phone's hardware step counter, in a foreground service; no Health Connect, no health permissions | [USAGE_MODES.md § A](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/USAGE_MODES.md#mode-a-native-sensor-only) |
| **Health Connect only** | whatever Samsung Health, Google Fit or a watch wrote; nothing runs in the background | [USAGE_MODES.md § B](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/USAGE_MODES.md#mode-b-health-connect-only) |
| **Both** *(default)* | the phone counts, and a source that saw more of the day supplies the number — merged live, never summed | [USAGE_MODES.md § C](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/USAGE_MODES.md#mode-c-both-recommended) |

Each mode has its own manifest entries, permission flow and Play Console
forms; the guide has all three side by side. From 2.0 the library declares
only what sensor counting needs - Health Connect and the battery-exemption
prompt are yours to add, so nothing you do not use needs justifying to Play.
Permissions in one place: [docs/PERMISSIONS.md](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/PERMISSIONS.md).

## What it does

|                |                                                                   |
| -------------- | ----------------------------------------------------------------- |
| Sensor         | `TYPE_STEP_COUNTER` → `TYPE_STEP_DETECTOR` → a software pedometer over the accelerometer on phones with neither |
| Background     | Kotlin foreground service, `health` type, `START_STICKY`          |
| OEM killers    | foreground restart, 15-minute watchdog, boot receiver; every step counted while dead is recovered from the hardware counter, including across midnight |
| Storage        | Room — `step_history` + `daily_summary`, 31–35 day retention      |
| Reboot         | `BootReceiver` restarts the service and re-anchors the counter    |
| Health Connect | availability and features, permissions scoped to config, read, write - per day, or per minute as Health Connect's guidance asks (opt-in) - idempotent batched sync, deletes, opt-in vitals; spends little of Health Connect's rate limits and backs off when they run out |
| Watches        | reads a paired watch through Health Connect and never double-counts |
| Continuity     | Health Connect says 6,000 → the phone keeps it moving: 6,001, 6,005, 6,010 |
| Vehicles       | opt-in `motionGate`: holds back the steps counted while Google's Activity Recognition says "in a vehicle" or "on a bicycle", as Google Fit does, and gives the walk away from the ride back |
| Fraud checks   | opt-in: flags shaken phones, swing gadgets, charging, vehicles and implausible totals; event log; Keystore attestation and signed snapshots |
| Offline        | everything works with no network; remote sync is queued           |
| Bridge         | Turbo Module with an old-architecture shim, full TypeScript types |

## Install

```sh
npm install react-native-step-tracker-pro
cd android && ./gradlew clean
npx react-native run-android
```

Requires `minSdk 26` (React Native's template starts at 24 - raise it),
`compileSdk 35` or higher, RN ≥ 0.77, AGP 8 or 9. From 2.0 the Health Connect
permissions are yours to declare - see [the modes](#three-ways-to-use-it) and
[who declares what](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/PERMISSIONS.md#who-declares-what). Upgrading from
1.x: [docs/MIGRATING.md](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/MIGRATING.md).
Expo: add `"react-native-step-tracker-pro"` to `plugins` and prebuild; the
config plugin declares what you opt into. Full steps:
[docs/INSTALLATION.md](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/INSTALLATION.md).

## Compatibility

What CI builds on every push, by installing the packed library into an app
made from React Native's own template and compiling it there:

| React Native | Architecture | Android Gradle Plugin | Gradle | Kotlin | compileSdk | Kotlin mode | Health Connect client |
|---|---|---|---|---|---|---|---|
| 0.77.3 | new | 8.7.2 | 8.10.2 | 2.0.21 | 35 | Kotlin Android plugin | 1.1.0-beta01 |
| 0.77.3 | old | 8.7.2 | 8.10.2 | 2.0.21 | 35 | Kotlin Android plugin | 1.1.0-beta01 |
| 0.87.2 | new (the only one) | 9.2.1 | 9.4.1 | 2.2.0 | 37 | Kotlin Android plugin (`builtInKotlin=false`, the template default) | 1.1.0 |
| 0.87.2 | new (the only one) | 9.2.1 | 9.4.1 | 2.2.0 | 37 | AGP built-in Kotlin | 1.1.0 |

The new-architecture builds run codegen, typed events included; the old one
covers the legacy event path. The package's own build and
JVM tests run standalone on AGP 8.6 and Kotlin 2.0.21, on the old
architecture; the instrumented tests on an API 37 emulator.

## Configuration

```ts
await StepTracker.initialize({
  height: 175, // cm — drives stride length
  weight: 75, // kg — drives calories
  dailyGoal: 10000,
  historyRetentionDays: 31, // how much history to keep on device
  notificationTitle: "{steps} steps today",
  healthConnectEnabled: true,
  privacyPolicyUrl: "https://example.com/privacy", // required for health permissions
  stepSource: "auto", // phone sensor vs. a paired watch — see below
  healthConnectReadEnabled: true, // false → mirror-only, READ_* never requested
  healthConnectWriteEnabled: true, // false → display-only, WRITE_* never requested
  healthConnectWriteGranularity: "day", // "minute" → a record per walking minute (opt-in)
  gapRecovery: "split", // where steps counted while dead across midnight go
  remoteSyncUrl: "https://api.example.com/steps", // optional
});
```

An app that converts steps into anything of value adds
`healthConnectIgnoreManualEntries: true`, `wearableTrust: "catalog"` and
`remoteSyncPayload: "full"`, and posts `getVerificationSnapshot(date)` to its
server rather than the number on screen — see
[Watches and Health Connect](#watches-and-health-connect) and
[docs/API.md](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/API.md#getverificationsnapshotdate-string-options-promiseverificationsnapshot).
It keeps `gapRecovery: "split"`, the one policy under which every step the
tracker saw is judged on the day it was taken - steps the phone held with
the screen off across midnight included - and a paid day that grows after
the fact says so with `historyBackfilled`. If a paid day must never change,
it uses `"drop"`, which credits nothing it cannot place on the current day.
`"today"` and `"today_capped"` never change a closed day either, but hand
the current day, as recovered steps nobody judged, what belonged to one.

It also turns on the integrity checks, which flag the usual ways a count is
faked — a phone shaken by hand, swung by a gadget, left on a charger,
carried in a car, or a total nobody walks — and attests the device so the
server can verify signed snapshots:

```ts
await StepTracker.initialize({
  fraudDetection: { enabled: true, mode: "flag" }, // "exclude" also takes suspect steps out
  motionSampling: { enabled: true },
});
await StepTracker.attestDevice(challengeFromYourServer);
const snapshot = await StepTracker.getVerificationSnapshot(date, {
  sign: true,
  nonce,
  include: ["minutes", "motionWindows"], // the evidence, under the same signature
});
// snapshot.suspectSteps, snapshot.integrity.flags, snapshot.minutes, snapshot.signature
```

The default `"flag"` mode changes no number; the verdict is evidence for your
server. See [docs/API.md](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/API.md#integrity-checks).

### Steps counted in a bus

Android's hardware step counter is a pedometer inside the sensor hub. It is
not meant to trigger "when the user is biking, driving, or in other
vehicles"; on many phones it does, and the phone's own health app shows
those steps too. `motionGate` keeps them out the way Google Fit does - by
asking Google's Activity Recognition, not by guessing:

```ts
// android/app/build.gradle:
//   implementation "com.google.android.gms:play-services-location:21.3.0"
await StepTracker.initialize({ motionGate: { enabled: true } });
// snapshot.steps excludes a ride; snapshot.gatedSteps says how much
// getIntegrityReport().motionGate — { holding, activityRecognition, ... }
```

While Activity Recognition says "in a vehicle" or "on a bicycle", the steps
that arrive are held: they stay in the raw count - `deviceSteps` - and come
out of everything shown, synced and uploaded, as `gatedSteps`. **Nothing
else holds a step.** Without Activity Recognition - no
`play-services-location` in the app, no Play Services on the phone - the
count is the hardware counter's, to the step.

Held is not gone. Activity Recognition reports leaving a vehicle about a
minute late, and that minute is the walk away from the bus stop, so held
steps are given back when it says "walking", and sooner when the
accelerometer - watched only for the length of a ride - confirms the walk
itself. On recorded walks and rides that confirmation fired for every one
of 131 real walks, thirty seconds in, and for no minute of 473 on buses,
1,102 in taxis or 308 on trains.

What gets through is the first minute of a ride, before Activity
Recognition has noticed it. What 2.8 did instead - letting the
accelerometer hold steps on its own - lost real walks, and is gone: see
[docs/API.md](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/API.md#the-motion-gate).

### Uploading with the app closed

The service counts with the app closed. An app that uploads through its own
native code can be told when there is something to send, with no React
instance alive (Android, from 2.14):

```ts
await StepTracker.initialize({
  stepsDueBroadcast: {
    enabled: true, // default false
    everySteps: 500, // this many new steps, and minGapMinutes passed
    everyMinutes: 30, // or any new step, and this long passed
    minGapMinutes: 10,
  },
});
```

The service then broadcasts `com.steptrackerpro.action.STEPS_DUE` to your
own package, with `date` (`yyyy-MM-dd`), `steps` (this phone's own count for
that day) and `newSteps` (those no earlier broadcast told of). The day is
already in the database. Declare a receiver, closed to other apps:

```xml
<!-- android/app/src/main/AndroidManifest.xml, inside <application> -->
<receiver android:name=".StepsDueReceiver" android:exported="false">
  <intent-filter>
    <action android:name="com.steptrackerpro.action.STEPS_DUE" />
  </intent-filter>
</receiver>
```

A receiver has only seconds to run, so it hands the upload to WorkManager,
which waits for a network:

```kotlin
// android/app/build.gradle: implementation "androidx.work:work-runtime-ktx:2.9.1"
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters

class StepsDueReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != "com.steptrackerpro.action.STEPS_DUE") return
    val upload = OneTimeWorkRequestBuilder<StepUploadWorker>()
      .setConstraints(
        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
      )
      .build()
    // One at a time. REPLACE, not KEEP: an upload already running may have
    // read the day before these steps were in it.
    WorkManager.getInstance(context)
      .enqueueUniqueWork("step-upload", ExistingWorkPolicy.REPLACE, upload)
  }
}

class StepUploadWorker(context: Context, params: WorkerParameters) :
  CoroutineWorker(context, params) {
  // Your own upload. Read the days here, not in the receiver, so it sends
  // what is true when the network is there. Every day your server has not
  // confirmed, not only today: a walk just before midnight is told of by the
  // next day's first broadcast.
  override suspend fun doWork(): Result =
    if (uploadUnsentDays(applicationContext)) Result.success() else Result.retry()
}
```

Make the upload safe to repeat: a replaced one may already have reached your
server. Timing is best effort. There is no wake lock, so the check for a walk
that stopped short of `everySteps` waits while the phone sleeps, and nothing
is sent while tracking is paused or stopped. The package's own uploader,
`remoteSyncUrl`, does not need any of this.

Stride length defaults to `height × 0.415` (male) / `0.413` (female) /
`0.414` (unspecified); pass `strideLength` in metres to override. Calories use
`0.57 kcal × body mass (kg) × distance (km)`, adjustable via
`calorieCoefficient`. Both are estimates, and both match the order of magnitude
Google Fit and Samsung Health report — not their exact numbers, because neither
publishes its model.

## API

```ts
initialize(config)            updateConfig(config)      getConfig()
startTracking()               pauseTracking()           resumeTracking()
stopTracking()                getTrackingState()        isTracking()
getTrackingHealth()

getTodaySteps()               getYesterdaySteps()       getStepsForDate(date)
setOtherDevicesSteps(date, steps)  setServerSteps(date, server)  setCountFrom(at)
getWeeklyStats(options)       getMonthlyStats(options)  getYearlyStats(options)
getStatsForRange(from, to)    getHistory(from, to)      getVerificationSnapshot(date, opts)
getMotionWindows(from, to)    getSignedSnapshot(date, opts)

getIntegrityReport(date)      getIntegrityEvents(from, to)  getStepMinutes(from, to)
attestDevice(challenge)       hasAttestationKey()       getAttestationKeyInfo()
requestIntegrityToken(opts)   prepareIntegrity(projectNumber)

requestPermissions()          checkPermissions()        getDeviceCapabilities()
isBatteryOptimizationEnabled()                          requestDisableBatteryOptimization()
openBatteryOptimizationSettings()                       openManufacturerAutoStartSettings()
getBackgroundRestrictionStatus()                        requestBackgroundPermissions()

getHealthConnectStatus()      enableHealthConnect()     requestHealthConnectPermissions()
installHealthConnect()        openHealthConnectSettings()   revokeHealthConnectPermissions()
readHealthConnectSteps(a, b)  writeHealthConnectSteps(date)   syncWithHealthConnect()
getHealthConnectRecords(a, b, opts)  getHealthConnectChangesToken(opts)  getHealthConnectChanges(token)
readHealthConnectVitals(a, b, opts)  deleteHealthConnectData(from, to)

getStepSources(from, to)      getCurrentStepSource()
setPreferredStepSource(pkg)   getInstalledCompanionApps()

syncNow()                     getPendingSyncCount()     getSyncStatus()
resetToday()                  clearHistory()            pruneHistory(days)
```

Events: `stepsChanged`, `goalReached`, `goalProgressChanged`,
`trackingStateChanged`, `dayChanged`, `historyBackfilled`, `motionWindow`,
`suspiciousActivity`, `syncCompleted`, `syncAuthFailed`, `stepSourceChanged`,
`healthConnectStatusChanged`, `error`. On the new architecture they arrive
through codegen-typed emitters, on the old one through `NativeEventEmitter`;
`addListener` hides the difference.

```ts
const sub = StepTracker.addListener("goalReached", ({ type, goal }) => {});
sub.remove();
// or, for every listener of one event
StepTracker.removeAllListeners("goalReached");
```

Signatures and payload shapes: [docs/API.md](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/API.md).

## Hooks

```tsx
const { snapshot, state, start, pause, requestPermissions } = useStepTracker({
  dailyGoal: 10000,
  autoStart: true,
});

const { stats } = useStepStats("week");

const { status, sources, enable, selectSource } = useHealthConnect();
```

## Watches and Health Connect

If the user walks with a watch, the phone's sensor is not the whole story — a
phone on a desk counts nothing while a worn watch counts everything. Health
Connect is how the watch's number gets to you.

```ts
await StepTracker.initialize({
  privacyPolicyUrl: "https://example.com/privacy",
  stepSource: "auto",
});

// Installs the provider, or asks for permissions, or opens settings —
// whichever step the user is actually on.
const status = await StepTracker.enableHealthConnect();
```

After that, `getTodaySteps()` and the stats calls already report the resolved
number and carry a `stepSource` saying which app it came from.

**Sources are never summed.** The same walk is recorded by both the watch and
the phone, so adding them roughly doubles the count. Each policy picks one:

| `stepSource` | Behaviour |
| ------------ | --------- |
| `"auto"` *(default)* | whichever of the phone and the best external source counted more, **merged live**: the other app's lead becomes a baseline and the phone's sensor keeps counting on top |
| `"device"` | phone sensor only — the pre-1.2 behaviour |
| `"wearable"` | a watch, band or ring wins whenever one has data; its exact number |
| `"health_connect"` | the best external source wins, wearable or not; its exact number |

With no Health Connect grant, `"auto"` is exactly the phone's own sensor —
resolution only engages once the user allows reads. Let the user choose a source
explicitly with `getStepSources()` and `setPreferredStepSource()`.

**Rate limits.** Health Connect meters every call an app makes and refuses
all of them once a quota is used up. The package reads 5,000 records a page,
keeps each day's answer until Health Connect's changes feed says it moved,
writes every pending day in one insert, and backs off after a refusal -
answering from what it read before with `healthConnect: 'rate_limited'` -
see [Rate limits](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/API.md#rate-limits).

**Why `auto` merges.** A watch publishes in batches. Take its number and the
display freezes at 6,000 for the whole walk, then jumps. Instead `auto`
remembers how far ahead it was (its *lead*), shows `phoneSteps + lead`, and
only raises the lead when the other app has genuinely seen more than the
phone — so the user sees 6,001, 6,005, 6,010 as they walk and nothing is ever
counted twice. A wearable is trusted for its whole margin; a phone-side app
(Samsung Health, an aggregator) may only supply the part of the day before
this device started counting, so it can fill in the morning after an
afternoon install but can never inflate a day the phone covered.
`stepSource.merged` and `stepSource.baselineSteps` report it.

**`auto` is a display policy, not a fraud control.** What makes a source "a
wearable" for that trust is, by default, the device type the writing app
stamped on its records — and any app can stamp `TYPE_WATCH`. That is right
for showing a user their watch's number and wrong for an app that pays per
step. `wearableTrust: 'catalog'` changes only the trust decision: a source
gets its whole margin only if its package is one the built-in catalog knows
as a wearable's companion app or one you list in `wearableAllowlist`; an
unlisted package that stamps a watch keeps `kind: 'watch'` for display but is
bound by the coverage rule like any phone-side app. Pair it with
`healthConnectIgnoreManualEntries: true` so a typed-in entry never becomes
the day's number, and verify server-side with `getVerificationSnapshot()`.

**Other devices.** An app whose server adds up a user's phones can show the
whole day where the package draws it: `setOtherDevicesSteps(today,
serverTotal - thisPhoneSent)` puts the others on top of this phone's live
count in the notification, `getTodaySteps()`, `stepsChanged` and the daily
goal - and into nothing this phone stores, mirrors or uploads; a
verification snapshot carries it apart. See
[docs/API.md](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/API.md#setotherdevicesstepsdate-steps-promisestepsnapshot).

**Counting from.** `setCountFrom(signInTime)` counts nothing before it - not
this phone's steps, not a watch's in Health Connect - for a session that
starts at sign-in or a phone another account takes over; signed snapshots
carry it as `countFrom`. And stop means stop: a start after `stopTracking()`
counts nothing walked in between. See
[docs/API.md](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/API.md#setcountfromat-number--null-promisestepsnapshot).

Permission handling, the install and settings fallbacks, and the full source
API: [docs/API.md](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/API.md#health-connect).

## How the count survives things

`TYPE_STEP_COUNTER` reports steps since boot, so the day total is
`anchorSteps + (rawValue − anchorValue)`. The anchor is re-pinned on reboot, on
an OEM counter reset, and at midnight. Counter state lives in SharedPreferences
and is written on every sensor batch, so a process kill costs nothing — the
hardware kept counting while you were dead, and the next sample reconciles.
When the dead period crossed midnight the steps are split between the days by
time (`gapRecovery`), rather than dropped.

Details: [docs/ARCHITECTURE.md](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/ARCHITECTURE.md).

## Low-end and OEM phones

Xiaomi, Oppo, Vivo, Realme, Tecno, Samsung and others kill foreground services
and ignore `START_STICKY`. The package brings itself back — on the next app
open, from a 15-minute watchdog, and on boot — and recovers every step the
hardware counted in between. Stopping the killing is up to the user, and there
is no API for it:

```ts
const health = await StepTracker.getTrackingHealth();   // looksDead, recoveryCount…
if (health.aggressiveOem || health.batteryOptimizationEnabled) {
  await StepTracker.requestBackgroundPermissions();     // battery exemption, then OEM autostart
}
```

Per-manufacturer instructions to show the user: [docs/OEM_BATTERY.md](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/OEM_BATTERY.md).

Phones with no step sensor at all — some entry-level Tecno, itel, Lava and
Redmi A-series — count over the accelerometer instead of refusing to start
(`accelerometerFallback`). It costs a few percent of battery a day and loses
steps while the process is dead; `getDeviceCapabilities().bestSensor` tells
you when a user is on it.

## Before you ship

Read [docs/PLAY_STORE_COMPLIANCE.md](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/PLAY_STORE_COMPLIANCE.md). The three
things that get apps rejected here are the foreground service declaration, the
Health Connect permissions form, and asking for a battery optimisation
exemption without an eligible use case.

## Example app

```sh
cd example && npm install && npm run android
```

## Testing

In your app's Jest tests, mock the whole package in one line:

```ts
jest.mock("react-native-step-tracker-pro", () =>
  require("react-native-step-tracker-pro/jest")
);
```

Every method resolves with an empty-day value and is a `jest.fn`, so a test
overrides one with `mockResolvedValueOnce`; `__emit(event, payload)` fires a
listener; the hooks return settled results. See
[docs/TESTING.md](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/TESTING.md#mocking-the-package-in-your-apps-tests).

This package's own suites:

```sh
npm test                    # Jest: the JS layer against a scripted native module
npm run test:android        # JVM, no device needed
npm run test:android:device # instrumented engine tests on an emulator
```

Two hundred and thirty-eight Jest tests cover config validation, the flows in
the JS layer, the typed and legacy event paths, the hooks' options,
the shipped Jest mock and the Expo plugin. Three hundred and eighty-two JVM tests
cover Health Connect's rate limits - the breaker, the windows, both
providers' refusals, the grants check held back with them - a snapshot's
records taken from its sources' read, countFrom's share of a record, range
reads and vitals summaries, per-minute records -
that they add up to the day and never overlap - step-source resolution, the `auto` merge and its coverage rule,
manual-entry exclusion and wearable trust, gap splitting under all four
policies, the accelerometer pedometer against synthetic gait, motion
signatures against a synthetic walk and shake, the fraud detector against
synthetic days, minute attribution and sensor timestamps, the
notification's distance unit, when Health Connect allows a background read,
when steps are due to be uploaded, and the remote payload — chiefly that a phone and a watch are never added together, that a
phone-side app cannot inflate a covered day, that a typed-in number never
becomes the day's number, that a car is not a walk, that a swing gadget is
flagged while a treadmill is not, and that a walk delivered late in one batch
with the screen off is not a shake, and that the motion gate holds a ride and
never a walk. A hundred and eighteen instrumented tests cover the
reboot, midnight, late-batch, overnight-kill, capped-recovery, sensor-jitter,
pause, stop-and-start, countFrom and counter-reset paths by feeding samples
to the engine directly, the
Room migrations against real rows, and the integrity layer, the motion gate, sync
bookkeeping and other devices' steps end to end through the real core,
database and Keystore, the steps-due broadcast, the sealed remote-sync
headers and the reboot log, so
they run on an emulator with no step hardware; three more run the Health
Connect reads against the platform's own provider when asked to. CI runs all
of it on every push, plus the compatibility builds above.

The device-level QA matrix — force-stop recovery, real reboot, Doze, Health
Connect, OEM battery managers — is in [docs/TESTING.md](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/TESTING.md).

## Changelog

[CHANGELOG.md](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/CHANGELOG.md). Latest release **2.10.0** — a ride is held for as long as Activity
Recognition says it is: a walk during it pauses the holding instead of
ending the ride, a bicycle is not ended by pedalling, and a ride survives
the process being killed; the registration's status is reported and a
refused one retried; calories are written as active burn; and countFrom
covers the day record and `readHealthConnectSteps()`. **2.9.0** — the motion gate no
longer hides real steps. It holds steps back only while Google's Activity
Recognition reports a vehicle or a bicycle, which is how Google Fit does it,
and gives the walk away from a ride back; the accelerometer classifier of
2.8, which threw away 3-15% of real steps on recorded walks and most of a
walk for a phone in a back pocket, no longer holds anything. It needs
`play-services-location` in the app. **2.8.2** taught that classifier about
trouser pockets and heel strikes, which was not enough. **2.8.1** made the npm
package a third smaller (378 KB packed), exported `MotionGateConfig` and
`MotionVerdict` from the index, and shipped `react-native.config.js`. **2.8.0** added
`motionGate`, which keeps steps the hardware counter reports while a bus, a
car or a bicycle shakes the phone out of every number, by watching the
accelerometer and telling a walking rhythm from a machine's vibration;
opt-in, because it costs the accelerometer for the whole session. It also
fixed a bicycle being tagged nowhere at all, so no flag could ever cover a
ride. **2.7.2** stopped a batch
the sensor hub replays, or delivers out of order, being read as a counter that
restarted at a high value, which counted the whole dip a second time and read
a couple of percent high all day. **2.7.1** closed two other ways the day
could read higher than the phone walked: a dip that stayed high was read as a
restart, and a reboot the counter did not join had its lifetime total claimed
as steps since boot. **2.7.0** added `setCountFrom()`, which counts
nothing before an instant, from this phone or any Health Connect app, for a
session that starts at sign-in; a start after
`stopTracking()` no longer counts what was walked while stopped; and
`resetToday()` and `clearHistory()` forget other devices' steps, so the next
account on a phone never sees the last one's. **2.6.0** let a trusted watch
that is ahead win under `'auto'` over an app with more steps that may add
nothing, held the grants check back during a Health Connect rate-limit block
on Android 13 and lower, read a snapshot's day once with its raw records,
let `useHealthConnect({ readSources: false })` read the status alone, and
added `setOtherDevicesSteps()` to show the user's other devices on top of
this phone's live count. **2.5.0** checked Health Connect against Google's
guides: the package spends little of Health
Connect's rate limits and backs off when they run out, can write a record
per walking minute (`healthConnectWriteGranularity: 'minute'`, opt-in),
deletes what it mirrored (`deleteHealthConnectData()`), reads vitals other
apps wrote (`readHealthConnectVitals()`), and reports feature support, work
profiles and the phone's own step tracking in the status. **2.4.0** let the
notification show miles (`notificationDistanceUnit`), read Health Connect
with the app closed while tracking is on, made `readHealthConnectSteps()`
reject when it cannot read instead of answering "no steps", moved the
notification to the new day whatever ended the old one, and stopped a failed
database write in the background from crashing the app. **2.3.7** counted steps the phone
delivers late across midnight on the day they were taken and checked them
there, reported a failed Health Connect read as failed instead of as a day
with no other apps, made a read of yesterday wait for its last steps, and
kept an app that never tracks on its background upload. **2.3.6** stopped
flagging a walk the phone delivers late with the screen off as fraud, sent a
day that grows while it uploads again instead of losing it, ended the day at
midnight without waiting for a step, and kept a stopped tracker's background
work cancelled across launches. **2.3.5** kept `useStepStats` refreshing
live after the phone's clock is set back. **2.3.4** measured every
in-memory interval on the uptime clock, so that setting the phone's clock
back stopped freezing live step events, cached Health Connect sources, grants
and the once-a-minute checks for hours. **2.3.3** did the same for the per-day
refill. **2.3.2** made the refill take only what is left of a
range read's time, so it can no longer push the range past its timeout. **2.3.1** stopped `useStepStats` showing a stale
window when loads overlapped, made raising the goal fire `goalReached` again,
and kept minute evidence with days held back for upload. **2.3.0** fixed a crash when a
command reached the service after stop, a snapshot-made key passing for an
attested one, `stopTracking()` being undone by the next launch, retention
deleting days never uploaded, and signed snapshots with an empty `sources`
that could have been a failed read; the notification is now private on the
lock screen by default. **2.2.1** kept a month of a busy watch from losing its
newest days to the read cap, and made read types and writes an app sets
itself need declaring again.
**2.2.0** stopped counting an unticked distance as refusing Health Connect,
fitted the permission request to the manifest, stopped reporting a partial
distance read as measured, took the clock out of `authFailed`, and added
`getSignedSnapshot()`. **2.1.1** kept a user's watch steps and mirror
when they unticked distance or calories, and labelled distances as measured
or derived. **2.1.0** signed the evidence behind a day's totals
with them (`getVerificationSnapshot(date, { include })`: minutes, motion
windows, raw Health Connect records), kept background upload failures for
`getSyncStatus()`, let an app read steps alone from Health Connect
(`healthConnectReadTypes`), added distance to the raw records and change
tracking, and added `prepareIntegrity()` with retryable Play error codes. **2.0.1** fixed `updateConfig()` (validation, and weekly and monthly
goals following a new daily goal). **2.0.0** brought current toolchains
(AGP 9 with or without built-in Kotlin, Kotlin 2.2, compileSdk 37, React
Native 0.82+ as new-architecture-only), a minimal manifest that declares only
what sensor counting needs, typed codegen events, Play Integrity, raw Health
Connect records and change tracking, sealed remote-sync headers with a
`syncAuthFailed` event, a Jest mock and an Expo config plugin. Breaking
changes and how to move: [docs/MIGRATING.md](https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/blob/release/2.10.0/docs/MIGRATING.md).

## Licence

MIT
