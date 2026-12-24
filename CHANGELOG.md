# Changelog

All notable changes to this project are documented here.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [2.15.0] - 2026-12-25

A minor release that lets the notification show the number a server
credits. `notificationCount: 'observed'` takes off what this phone recovered
and flagged, which is a guess at what a server will credit, and a server
that judges the day can answer differently. One that cut steps the phone
kept - a shaken minute its own checks found - left the notification above
the app; one that credited steps the phone flagged - another source it
trusts counted them - left it below. Nothing changes unless an app calls the
new method.

### Added

- **`setServerSteps(date, server)`**: where the app's server stands on a
  day - its figure, and what of this phone's count it already holds, with
  the `suspectSteps` and `recoveredSteps` that upload carried and the share
  of new steps it credits (`rate`, 0 to 1). Under `'observed'` the
  notification then draws the server's figure plus what this phone has
  counted since, less the steps flagged or recovered since, at `rate`:
  6,643 when the phone counted 6,733 and the server verified 6,643, and
  16,122 when the phone flagged 2,743 of 16,114 and the server credited
  16,122. It still counts live between uploads. Other devices' steps are
  not added while it stands; the server's figure has them already. Only the
  notification uses it: no read, event, goal or upload changes. `null`
  clears it, `resetToday()` and `clearHistory()` forget it, and iOS, which
  draws no notification, resolves with `getTodaySteps()`. The Jest mock has
  it. New type: `ServerSteps`.

## [2.14.1] - 2026-12-18

A patch: two options set from JS now reach the Android service, and
`getConfig()` returns every option but the sync headers.

### Fixed

- **`notificationCount` (2.13.0) and `restartOnActivity` (2.12.0) had no
  effect when set from JS.** `initialize()` and `updateConfig()` accepted
  them, but the Android module never passed them on, so the notification
  always drew the `'all'` count and an activity transition could always
  restart a killed service. Both now apply, are kept by a patch that leaves
  them out, and are returned by `getConfig()`.

  **If your app already sets either one, it takes effect with this
  version:** `notificationCount: 'observed'` can draw a smaller number than
  before, and `restartOnActivity: false` leaves a killed service to the
  other recovery paths. With neither set, nothing changes.
- **`getConfig()` left out seven options on Android**, though setting them
  worked: `notificationTitle`, `notificationText`, `notificationIcon`,
  `notificationChannelName`, `notificationThrottleMs`, `eventThrottleMs` and
  `persistEveryNSteps`. A text that was never set is `null`, as
  `privacyPolicyUrl` already was. `remoteSyncHeaders` is still never
  returned: it carries secrets.

A new test fails when an option in `StepTrackerConfig` is missing from what
the Android module applies or returns.

## [2.14.0] - 2026-12-18

A minor release for an app that uploads steps through its own native code.
The service counts with the app closed, but nothing told such an app there
was something to send: it had to poll with WorkManager and start React each
time, or wait to be opened. Nothing changes unless an app opts in.

### Added

- **`stepsDueBroadcast`** (Android, off by default):
  `{ enabled, everySteps?: 500, everyMinutes?: 30, minGapMinutes?: 10 }`.
  With it on, the service broadcasts
  `com.steptrackerpro.action.STEPS_DUE` to the host app's own package, and
  to no other, when either is true since the last broadcast:
  - `everySteps` new steps were counted and `minGapMinutes` have passed;
  - at least one new step was counted and `everyMinutes` have passed.

  The extras are `date`, `steps` and `newSteps`. The day is written to the
  database before the broadcast leaves. `steps` is this device's own count:
  no Health Connect source, no `setOtherDevicesSteps()`, nothing
  `motionGate` holds back or `fraudDetection.mode: 'exclude'` takes out.
  Steps recovered after the service was killed count as new.

  The last broadcast is stored, so a restarted service neither repeats it
  nor forgets steps still waiting. `resetToday()`, `clearHistory()` and a
  `setCountFrom()` that starts today over forget it. A clock set back does
  not hold broadcasts until it catches up. Nothing is sent while paused or
  stopped. A send that fails is logged and tried again a minute later, and
  counting goes on.

  No new permission, no wake lock and no network code: what to do with the
  signal, and when, is the app's. The README has a receiver that enqueues
  the upload. `updateConfig()` patches the option key by key, and a value out
  of range is rejected with `E_INVALID_CONFIG`. iOS ignores the option.

## [2.13.1] - 2026-12-06

A patch: a process killed between a step and the next database commit no
longer leaves the day's stored minutes short of its count. No API change.

### Fixed

- **Steps a process death took out of a day's minutes are put back.** The
  count is persisted with every sample. The per-minute integrity record
  (`getVerificationSnapshot({ include: ['minutes'] })`) is written only on
  the next commit, every `persistEveryNSteps` steps. A process killed in
  between, by an OEM task killer or a swipe from Recents, kept up to
  `persistEveryNSteps - 1` steps in `stepsToday` that no minute held. A
  server checking the minutes against the count saw them as steps with no
  time.

  On the next start, once the new process has written whatever it has
  recorded itself, the core checks the day the last process left off on:

      sum(steps + untimedSteps) + recoveredSteps + gatedSteps == stepsToday

  It puts any shortfall back as `untimedSteps` in the minute of the restart,
  clamped to that day, and logs a warning (`StepTrackerPro`) saying how many
  steps, which day and which minute. Their real minute is no longer known,
  so they are not given a timed one. The check runs once per process, only
  while `fraudDetection.enabled`, and only ever adds.

  Days the equation is not expected to hold for, which the check leaves
  alone:
  - A day on which `fraudDetection.enabled` changed while it had steps.
    Minutes are recorded only while detection is on.
  - A day whose minutes `clearHistory()` deleted under a running count.
  - A closed day still owed late steps. Its minutes run ahead of its stored
    total until the steps are added.
  - A day whose minutes already hold more than its count.
  - A closed day whose process was killed in the moment after midnight,
    before the day's final minutes were written. Only the day the last
    process left off on is checked, so that day stays short.

- **The Health Connect per-minute mirror** needs no repair. A plan's
  residual record already writes the steps that no stored minute holds, so
  the day's Health Connect total still matches the count after a kill.
- **The minutes part of `getVerificationSnapshot()`** now writes its pending
  minutes on the same lane as every other write of minutes. Previously, a
  read of the minutes in between could miss them.

## [2.13.0] - 2026-12-06

A minor release that lets the notification show the count a server
verifies. The notification draws every step the day is credited with,
including steps gap recovery credited in one go after an OEM kill and, in
flag mode, steps the integrity checks flagged; an app that pays only for
steps seen live shows a smaller number, and the two disagreed. Nothing
changes unless an app opts in.

### Added

- **`notificationCount`**: `'all'` (default, unchanged) or `'observed'`.
  Under `'observed'` the notification draws the day's count less
  `recoveredSteps` and, under `fraudDetection.mode: 'flag'`, less
  `suspectSteps` (exclude mode has already taken them out), never below 0.
  It applies only while the day is this device's own count: when a Health
  Connect source wins the day its count is drawn unchanged. Steps from
  `setOtherDevicesSteps()` stay added. Distance, calories and the goal are
  re-derived for the drawn count, and redraws are deduped on that count.
  `getTodaySteps()`, `stepsChanged` and every other read are unchanged.
  Any other value is rejected with `E_INVALID_CONFIG`.

## [2.12.0] - 2026-12-06

A minor release that lets an Activity Recognition transition bring back a
service an OEM killed. On skins that kill the process when the app is swiped
from Recents and then drop both the `START_STICKY` restart and the watchdog's
start, the service stayed dead until the app was opened, and the steps walked
meanwhile came back as one recovered lump.

### Added

- **`restartOnActivity`** (default `true`). Play Services delivers Activity
  Recognition transitions to a killed (not force-stopped) process; the
  transition receiver now also starts the service when the tracker is
  initialised, the user wants tracking on, no service instance exists and
  the permissions to count are still held. Android 12+ allows a
  foreground-service start from a transition, so no battery exemption is
  needed. It only acts when Activity Recognition is on (`motionGate` or
  `fraudDetection.activityRecognition`, with Play Services location in the
  app). A refused start is logged and left to the watchdog and the next app
  foreground; nothing is thrown.
- `'activity'` as a `TrackingHealth.lastRecoveryReason`; it counts towards
  `recoveryCount` and `lastRecoveryAt` like `'watchdog'`, and
  `trackingStateChanged` reports it as `'restored_activity'`.

## [2.11.0] - 2026-11-18

A minor release that lets an iOS implementation plug in. This package still
ships no iOS code: `react-native-step-tracker-pro-ios`, a separate package,
registers the same native module on iOS, and this package's JavaScript -
validation, error mapping, hooks - drives it unchanged. Nothing changes on
Android beyond two new fields.

### Added

- **iOS through a companion package.** `isSupported()`, every method and
  `addListener()` now gate on a native `StepTrackerPro` module being
  registered rather than on `Platform.OS === 'android'`. Android behaves as
  before. On iOS with `react-native-step-tracker-pro-ios` installed the
  module is there and everything works; without it iOS is exactly as inert
  as before - `isSupported()` false, `E_UNSUPPORTED_PLATFORM` (whose message
  now names the companion), no-op subscriptions.
- `VerificationSnapshot.platform` - `'android'`, sent by Android from this
  release; `'ios'` from the companion. Absent means Android.
- `DeviceCapabilities.platform` and `osVersion`, sent by Android from this
  release (`Build.VERSION.RELEASE`); the snapshot's `capabilities` carries
  `osVersion` too.
- Optional types for what the iOS implementation returns:
  `motionWindowsStatus: 'unsupported'`; `DeviceAttestation.securityLevel:
  'secure_enclave'` and `DeviceAttestation.appAttest`;
  `IntegrityToken.provider`; `'healthkit'` as a `DistanceSource` and as
  `ResolvedStepSource.distanceSource`; `HealthConnectStatus.provider`;
  `BackgroundRestrictionStatus.backgroundRefresh`. On iOS
  `IntegrityErrorDetails.playErrorCode` is null and `playError` is
  `APP_ATTEST_<DCError case>`.

### Changed

- `IntegrityTokenOptions.cloudProjectNumber` is optional in the type, and
  `requestIntegrityToken()` / `prepareIntegrity()` require it only on
  Android, where Play Integrity needs it. Android validates exactly as
  before.
- `LINKING_ERROR` mentions `pod install` and the iOS companion.

## [2.10.0] - 2026-11-14

A minor release from a review of 2.9.0 and of the countFrom and Health
Connect paths: a ride is held for as long as Activity Recognition says it
is, calories are written as the type they are, and countFrom covers the
two places it did not.

### Fixed

- **The rest of a ride was counted whenever the gate ended it on its own.**
  2.9.0 ended a ride after five minutes of a still phone, when the
  accelerometer confirmed a walk, or after twelve hours - while Activity
  Recognition, which sends a transition only when its state changes, still
  said the phone was in a vehicle. A train standing at a station, a bus in
  a jam, a walk down a train's corridor: everything after counted.
  Activity Recognition's word now stands until it says otherwise. A walk
  the accelerometer confirms pauses the holding - the walk counts, tagged
  as walked - and holding starts again when it stops (`motion_gate` with
  `reason: 'resumed'`). Confirming a walk still takes 24 seconds of rhythm
  in 30; once confirmed it goes on for as long as 15 show it, so a stride
  that reads poorly for a few seconds is not a walk taken for over. The
  backstops against a report that never comes are three minutes of
  unbroken walking (`'walked_away'`), half an hour of stillness and twelve
  hours.
- **A bicycle ride ended about thirty seconds in.** Pedalling is a rhythm
  the accelerometer cannot tell from a stride, so it confirmed a "walk" and
  ended every ride. On a bicycle the accelerometer now has no say: Activity
  Recognition alone ends the ride and gives its last steps back, and an end
  on "still" gives back nothing on the accelerometer's word. When the same
  ride is next reported as a vehicle, the accelerometer is asked again from
  that moment: what it saw of the pedalling confirms nothing.
- **A process killed in the middle of a ride leaked the rest of it, and
  kept the walk it was about to give back.** The ride, its held steps and
  what Activity Recognition last said were in memory only. They are kept in
  their own preferences file (`step_tracker_pro_vehicle_gate`) and put back
  when the next process starts; a ride past twelve hours and held steps
  past two minutes are dropped. They are believed only while the request
  made of Activity Recognition still stands - its `PendingIntent` exists,
  the permission is held. A reboot, a force stop or an update ends it, and
  with it the only thing that would have said the ride was over: then what
  was saved is dropped and every step counts. A ride the gate ended itself
  is not begun again by a restart. Stopping Activity Recognition, or a
  request that cannot be made at all, clears what was saved.
- **A refused Activity Recognition request showed only in logcat, and was
  never made again.** `getIntegrityReport().motionGate.activityRecognition`
  has `status` - `'not_requested'`, `'unavailable'`, `'no_permission'`,
  `'pending'`, `'registered'` or `'failed'` - and `error`, and the
  integrity checks' own `activityRecognition` has `status` too. A refused
  request is made again every five minutes, and one that waited on
  `ACTIVITY_RECOGNITION` once it is granted, from the service's heartbeat.
- **Calories were written as `TotalCaloriesBurnedRecord`.** What this
  package works out - `0.57 kcal x kg x km` - is the energy of the walking
  alone, which Health Connect calls `ActiveCaloriesBurnedRecord`; written
  as total burn, an app adding up a user's day read the walking as all of
  it, resting burn included. Calories are written as active burn now, under
  `WRITE_ACTIVE_CALORIES_BURNED`, and still read as other apps' total burn.
  An app still holding `WRITE_TOTAL_CALORIES_BURNED` has the old total-burn
  record deleted, by its client id, wherever a record is written again as
  active burn or deleted - a day, or in minute mode each minute as it is
  rewritten - so the walking is not in a day twice and a deleted day leaves
  no twin behind. Only days up to the one 2.10 first writes on can hold
  one; nothing is asked of Health Connect for later days. The Expo plugin
  declares the new permission.
- **On countFrom's day the day record started at midnight.** This phone
  counted nothing before countFrom, but the record it wrote to Health
  Connect - and the residual record in minute mode - told every app reading
  it that the steps were walked from midnight. Both start at countFrom on
  its day.
- **`readHealthConnectSteps()` ignored countFrom.** It is a count like
  every other read, and now counts nothing before countFrom: days that end
  before it are left out, and the day it falls in is read from countFrom
  on, a record straddling it for its share after it. The days stay the
  ones asked for, a day apart from `startIso`.
- **Steps given back were placed on the minutes outside the engine's
  lock.** A commit in between could write Health Connect's minute mirror
  from a held share already lowered and minutes not yet holding the steps,
  for one cycle. Both now happen under the lock.
- **`motion_gate` with `enabled: true` was logged every time a process
  started.** It is logged when the gate is turned on or off.
- **The README linked to `docs/` and `CHANGELOG.md`, which the package
  does not ship.** Its links point at this release's files on GitHub, and
  CI refuses a relative one.

### Changed

- `MotionGateConfig.stillVariance` now ends a ride after half an hour of
  stillness rather than five minutes.
- `motion_gate` with `holding: false, reason: 'walking'` means a walk has
  paused the holding; in 2.9.0 it meant the ride was over.

### Not changed, by decision

- A day's number still comes from one source; the phone's and a watch's
  steps are not merged minute by minute.
- Health Connect records from apps other than this one, taken while
  tracking was stopped, still count under `'auto'`; `setCountFrom()` is the
  way to exclude a stretch.

### Notes

- **Replayed on recordings**, the Kotlin that ships over the 131 walks and
  the bus, taxi, train and bicycle rides of 2.9.0's validation. Each ride
  reported once at its start and never again, 2.10 holds 100% of the bus,
  taxi and train rides and of a bicycle ride reported as one; 2.9.0's
  rules held 100%, 85-91%, 8-28% and 37-52%. A bicycle reported as a
  vehicle is held for 64-66%: there the pedalling reads as a walk. With a
  vehicle reported for the whole of every walk, all 10,197 steps come back
  when "walking" is reported at its end; with nothing ever reported,
  0.3-0.4% do not (two walks whose rhythm faded and which ended before it
  was confirmed again). A walk down a bus between two stretches of sitting
  loses 0.02-0.06% of its steps, and holding begins again 15 s after
  sitting down.
- **Checked against Health Connect itself**, on the platform provider:
  an aggregate over part of a record's time counts that part of it - a
  1,000-step record half inside the window reads 500 - which is what
  `readHealthConnectSteps()` relies on at countFrom.
- Not verified in a vehicle, as for 2.9.0: what Activity Recognition
  reports on a given phone in a given bus only a ride can show.

### Tests

- JVM 349 (from 336): the gate's pausing and resuming, a faltering walk,
  the three backstops, bicycle rides and one reported as a vehicle, save
  and restore; the witness's lower bar; the calories read and write types.
- Instrumented 105 (from 101): releasing under the engine's lock, a walk
  inside a ride counted and tagged as walked, a ride the gate ended
  staying ended across a restart, a restart picking a ride up only while
  the registration stands, the gate's being on logged once. Opt-in, against
  Health Connect itself (6): the countFrom day's record starting at
  countFrom, a record straddling countFrom read for its share, calories
  written as active burn and the old total-burn record cleared on a write
  and on a delete. Opt-in, against Play Services (3): the registration
  reaches `'registered'`, and is known to be gone when its `PendingIntent`
  is.

## [2.9.0] - 2026-11-14

A minor release that takes back a mistake: the motion gate was hiding real
steps, and the way it decided could not be made not to. It now decides the
way Google Fit does.

### Changed

- **The motion gate holds a step only on Activity Recognition's word.**
  While Google's Activity Recognition says the phone is in a vehicle or on a
  bicycle, the steps that arrive are held - in `deviceSteps`, out of
  `steps`, reported as `gatedSteps`. Nothing else holds a step: not the
  accelerometer, not a cadence, not a guess. This is what Google Fit says it
  does - it "detects when users are doing activities that shouldn't
  contribute to their step count (like cycling, driving or travelling via
  public transport) and removes these from the final step count" - with the
  same detector, a model trained on far more rides than anything that could
  be tuned inside one package.

  **It needs `com.google.android.gms:play-services-location` in the app**,
  which this package declares compile-only. Without it - or on a phone
  without Play Services, or without the `ACTIVITY_RECOGNITION` grant - the
  gate holds nothing and the count is the hardware counter's, exactly what
  the phone's own health app shows. `motionGate.enabled` starts Activity
  Recognition by itself; `fraudDetection.activityRecognition` is not
  needed, and without it no step is tagged or flagged because of it.

- **Held is not gone.** Activity Recognition reports leaving a vehicle about
  a minute late, and that minute is the walk away from the bus stop. So a
  held step waits two minutes in a ledger and is given back - to `steps`,
  and to the minutes it was taken in, with the span the counter first gave
  it - when Activity Recognition says "walking" or "running" (everything
  from the 90 seconds before); when it says anything else that is not a
  vehicle (the steps taken in seconds the accelerometer saw a walking rhythm
  in, the rest staying owed for a minute to a "walking" that follows); and
  when the accelerometer confirms a walk by itself (everything from the last
  minute, and the ride is over until a vehicle is reported afresh). A ride
  cannot outlive its evidence either: five minutes of a phone lying still
  ends it, and so do twelve hours. `gatedSteps` therefore goes down as well
  as up.

- **The accelerometer speaks only for the walker.** It is registered when a
  ride begins and let go when it ends - where 2.8 kept it, and on many
  phones a wake lock with it, for as long as tracking ran - and asked one
  question: is this, beyond doubt, a person walking? A second passes when
  the motion, smoothed to a step's frequencies, stops resembling itself and
  then resembles itself again a step or a stride later; a walk is confirmed
  by 24 such seconds in 30. Run over recordings, the shipped code confirmed
  every one of 131 real walks about thirty seconds in - 27 people, phone in
  a hand, typing, in a front and a back trouser pocket, a shirt pocket, a
  backpack and a handbag, at three paces - and not one minute of 473 on
  buses, 1,102 in taxis or 308 on trains. With a vehicle reported, wrongly,
  for the whole of every one of those walks, it gave back all 10,197 steps.

### Fixed

- **Real steps were being held back as a vehicle's.** 2.8.0-2.8.2 let the
  accelerometer hold steps on its own word: three seconds of movement with
  no walking rhythm in them were called a machine's vibration. That cannot
  be right, for two reasons no threshold fixes. The hardware counter is
  itself an accelerometer gait detector, so the moments it is fooled are the
  moments the signal looks like gait - a second, simpler classifier on the
  same signal has little to add. And no rhythm is not a vehicle: it is also
  a kitchen, a shop floor, a crowd and a phone in a back pocket. The
  classifier was tuned on synthetic traces - sums of sinusoids, which
  repeat exactly, standing in for roads, which do not - and met real walks
  only in the field, where a user walked a thousand steps and was shown
  five hundred. Replayed against the 131 recorded walks:

  | | real steps thrown away | back trouser pocket | walks losing over 10% |
  |---|---|---|---|
  | 2.8.0 | 14.8% | 44.0%, worst walk 94% | 45 of 131 |
  | 2.8.2 | 3.5% | 11.5%, worst walk 46% | 16 of 131 |
  | 2.9.0, a vehicle reported throughout | 0.0% | 0.0% | 0 of 131 |

  while against the recorded bus rides it held back about a third of the
  steps a simple pedometer counts there. It is gone, not retuned.

- **The gate went on holding after it was turned off, until the service was
  next told.** The gate was built and dropped by the service; a config
  change that reached the core alone left the old one in place. It now
  follows `updateConfig()` wherever that is called from, exists from the
  moment the process starts - an Activity Recognition broadcast can be what
  starts it - and lets its accelerometer go when turned off in the middle
  of a ride.

- **Only the last Activity Recognition transition in a broadcast was read,
  and without its time.** "Left the vehicle" and "entered walking" arrive
  together, and it is the pair, in order, that says the user got off and
  walked; the last alone reads the same whether a bus stopped at a light or
  its passenger left. Every event is now applied in turn, at the time Play
  Services says it happened, and an exit only ends the activity it names.

- **`'motion_gate'` was missing from `IntegrityEventType`.** The events have
  been logged since 2.8.0.

- **The engine asked the gate about nothing.** An install's since-boot
  claim and a gap recovered in one go leave no watched steps, and the gate
  was called with zero of them. Harmless, and one of two things the
  instrumented suite said on its first full run since 2.8.0; the other was
  a test that expected 28 where the raw total is 128.

### Deprecated

- `motionGate.windowSeconds`, `minPeakRatio`, `maxZeroCrossingRate` and
  `engageSeconds` do nothing. They tuned the classifier that is gone. They
  are still accepted, validated and read back, so a stored config or one a
  server sends keeps working unchanged. `stillVariance` is still used.

### Added

- `getIntegrityReport().motionGate.holding` - steps are being held as you
  read it - and `.activityRecognition: { available, activity }`, which says
  whether the gate can work at all and what was last reported.
- `motion_gate` events for every time holding begins and ends
  (`detail.holding`, `detail.reason`) and for every release
  (`detail.released`, `detail.reason`).
- `docs/INSTALLATION.md` §10, `docs/MIGRATING.md` "From 2.8 to 2.9", and
  "The app shows fewer steps than the phone walked" in
  `docs/TROUBLESHOOTING.md`.

### Notes

- **What gets through, by design.** The first minute of a ride, before
  Activity Recognition has noticed it; the false steps of the half-minute
  before a "walking"; a bus that sat at a light long enough to read as
  still, until it is reported moving again; pedalling a bicycle with the
  phone in a pocket, which is a rhythm nothing here can tell from a stride.
  Each is a vehicle's step counted. None is a walker's step lost.
- **Not verified in a vehicle.** The registration and everything done with
  a transition are tested against real Play Services on an emulator, and a
  transition was seen to arrive from it once. What Activity Recognition
  reports on a given phone in a moving bus, and how soon, is the one thing
  no test bench shows; `docs/TESTING.md` has the checklist, and
  `getIntegrityEvents()` records what it takes to answer it.
- The recordings are Brajdic & Harle's UbiComp 2013 walk set (GPL) and
  Kaewunruen et al.'s transport vibration set (CC-BY, Zenodo 5140105).
  Neither is in this repository.

### Tests

- JVM: `WalkWitnessTest` (17) and `VehicleGateTest` (25) replace
  `GaitGateTest`; 336 tests. Vehicle traces are built the way roads are -
  noise through a filter, a suspension's resonance at a walker's own
  frequency, an engine's tone, a sway - not as sums of sinusoids.
- Instrumented: the give-back path through the real engine, database and
  core, and the whole suite run on an emulator.
- `ActivityRecognitionGlueTest`, opt-in with `-PstpPlayServicesTests`: a
  real `ActivityTransitionResult` through the real receiver, and this
  package's registration put to real Play Services, which accepted it. In
  a run by hand it then delivered "still" through the real `PendingIntent`
  and the manifest's receiver a second later; on six other runs it sent
  nothing within half a minute, so that is not a test.

## [2.8.2] - 2026-11-12

A patch release: the motion gate was holding back real walks.

### Fixed

- **The motion gate no longer takes a walk for a vehicle when the phone is
  in a trouser pocket.** A phone in a front pocket rides one leg, so the
  strongest line in its accelerometer is the stride - half the step rate,
  0.75-0.9 Hz - below the 1-3.3 Hz band the gate looked for a step in. A
  hard heel strike does the same from above, with more energy in the step's
  harmonic than in the step. Both read as `vibration`, and after
  `engageSeconds` every step of the walk went into `gatedSteps` and out of
  the count, the notification, Health Connect and the upload: the phone's
  number fell behind the platform's own pedometer in Health Connect, which
  reads the same hardware counter. The strongest line is now gait when it
  is a step rate, the stride of one or the harmonic of one, as long as the
  step rate itself is there at a quarter of its strength - which is what
  still keeps a coach's sway from passing as a stride. Every vehicle trace
  the gate was built against still reads as `vibration`.

- A gentle walk sampled fast no longer reads as buzz. Zero crossings were
  counted bare, so sensor noise flickering across the mean on each slow
  slope pushed a walk at 100 Hz over `maxZeroCrossingRate`; a crossing is
  now a swing through a band around the mean.

- The gate judges a phone whose accelerometer delivers faster than 100 Hz.
  Android delivers at the fastest rate any app asked for, and at 200 Hz the
  window never held enough time to form a verdict, so the gate counted
  everything. Samples closer than 8 ms apart are let go.

- Activity Recognition saying "in a vehicle" or "on a bicycle" no longer
  holds back a walk indefinitely. Its word that the phone left the vehicle
  comes a minute or more late, and on some phones not at all, while its
  state was never aged: every step after a missed exit was gated. Ten
  seconds of unbroken walking on the accelerometer now outvotes it.

## [2.8.1] - 2026-11-11

A patch release about what the package weighs and two things 2.8.0 left
out of the tarball.

### Fixed

- `MotionGateConfig` and `MotionVerdict` are exported from the package
  index. They were declared in 2.8.0's types and reachable only through
  `StepTrackerConfig['motionGate']`.

- `react-native.config.js` is in the published package. It names the
  Android source directory and says there is no iOS side; autolinking
  found the module without it, by its own heuristics, so nothing was
  broken, but a file the CLI reads belongs in the tarball.

### Changed

- **The npm package is a third smaller: 378 KB packed, 1.4 MB unpacked,
  down from 578 KB and 2.1 MB.** `docs/`, `CHANGELOG.md`, `SECURITY.md`
  and `CONTRIBUTING.md` no longer ship in the tarball - they are on GitHub,
  which is where the README's links to them already resolve on npm - and
  the compiled output carries no source maps or declaration maps: `src/`
  ships, so there is nothing to map to that is not already there. Nothing
  an app imports has moved.

- The Jest mock's declaration file is 1.8 KB instead of 22 KB: the mock is
  typed as `typeof StepTracker` and `typeof` each hook, so its `.d.ts`
  refers to the real signatures rather than restating every return type
  inline. TypeScript now checks the mock against the real API, where the
  packaging test checked only the method names.

- `androidx.lifecycle:lifecycle-service` is no longer a dependency. Nothing
  in the module imported it.

## [2.8.0] - 2026-11-10

A minor release about the oldest complaint there is: *"I sat in a bus for an
hour and it counted two thousand steps."* It adds `motionGate`, which tells a
walking rhythm from a machine's vibration and keeps the machine's steps out of
every number, and fixes a bug that meant a bicycle could never be flagged at
all.

### Added

- **`motionGate`: steps counted while a vehicle shakes the phone are held
  back.** Android's hardware step counter is a pedometer inside the sensor
  hub, and on most phones a bus seat, a car's floor or a bicycle's frame
  feeds it a rhythm it reports as walking. Nothing this package did
  afterwards could tell those steps from real ones, because by the time a
  step arrives the evidence is gone: the counter hands over a number, not a
  waveform. So with `motionGate: { enabled: true }` the accelerometer is
  watched for as long as tracking runs, and once a second the last three
  seconds are judged - is this a person walking, or a machine vibrating?

  Three numbers decide it, from the gravity-removed accelerometer magnitude,
  so a phone in a pocket, a bag or a hand is judged the same way: the
  variance, which says whether anything is happening at all; the
  zero-crossing rate, which road and engine buzz inflates far past what a
  human cadence can produce; and the strongest frequency between 0.3 and
  6 Hz with its share of that band's energy, found at the samples' own
  timestamps so a batched delivery needs no resampling. Gait is a peak
  between 1 and 3.3 Hz that holds a real share of the band, with a crossing
  rate consistent with it. Everything else that is moving at all is
  vibration.

  Steps that arrive during vibration stay in the raw count, which is what
  `deviceSteps` and the verification snapshot report, and are reported as
  `gatedSteps` - out of `steps` everywhere: the live snapshot, the
  notification, history, stats, what goes into Health Connect, what is
  uploaded, and the device count before Health Connect sources compete.
  Unlike a flag, which is evidence for a policy to weigh, this is the device
  saying it never saw a step, so there is no `fraudDetection.mode` that
  leaves it in. `steps + gatedSteps` is what the hardware counter said.

  It is deliberately lopsided, because losing a real step is worse than
  keeping a false one:

  - A **still** phone is never gated. Holding a phone steady gives the
    counter no vibration to mistake for a step, and - the reason that matters
    - an accelerometer that stopped delivering looks exactly like a still
    one. Gating stillness would have thrown away the first steps of every
    walk out of every pause.
  - Vibration has to hold for `engageSeconds` (2 by default) before a step is
    held back, while a single walking verdict starts counting again at once.
    Get off a bus and the next second counts.
  - Nothing **untimed** is gated - a screen-off walk arriving in one batch
    carries only its arrival time, and there is no window to judge it by.
    Nor is a delta spanning more than one verdict's reach: a dead process's
    worth of steps is not judged by three seconds of accelerometer. Nor is
    anything gap recovery credited in one go, which was never watched.
  - A verdict more than a window old says nothing about now, and steps it
    would cover are counted.

  With `fraudDetection.activityRecognition` also on and Play Services in the
  app, Activity Recognition's "in a vehicle" and "on a bicycle" are taken as
  proof and skip the accelerometer's verdict: it has watched minutes of
  movement where the gate sees seconds. `motionGate.enabled` governs that
  shortcut too, so an app that turns only the detector on has nothing held
  back.

  **It costs battery.** On a phone with a hardware counter - almost every
  phone - the gate needs the accelerometer registered for as long as tracking
  runs, at 25 Hz, batched a second at a time where the hub allows it, and on
  a phone whose accelerometer is not a wake-up sensor a partial wake lock as
  `accelerometerWakeLock` governs. Without the wake lock the gate goes blind
  with the screen off and counts everything, which is the case it exists for.
  On a phone already counting over the accelerometer it rides along for free.
  That is why it is off by default, and why the default has not changed for
  anybody upgrading.

  **It is not perfect.** A smooth ride whose vibration happens to land at a
  walking cadence will still leak steps, and the first second or two of a ride
  is counted before the gate engages. Every threshold is in config, and
  `getIntegrityReport().motionGate.verdict` says what the gate thinks right
  now, so it can be tuned against the devices an app actually ships to -
  sit in a bus with that on screen and watch it.
- **`gatedSteps`** on `StepSnapshot`, `DayRecord`, the verification snapshot
  and `getIntegrityReport().motionGate`, and a `motion_gate` integrity event
  for every verdict change while `fraudDetection.enabled`.
- `daily_summary.gatedSteps`, database version 7. One `ALTER TABLE` with a
  default of 0, as version 3 added `recoveredSteps`: nothing was held back on
  a day the gate did not run, so every stored day keeps showing exactly the
  total it showed before the upgrade.

### Fixed

- **Steps taken on a bicycle were tagged nowhere at all, so no flag could
  ever cover a ride.** `ON_BICYCLE` transitions were requested from Play
  Services, the state reached the per-minute timeline, and the `when` that
  turns a state into a minute's tag handled `still` and `in_vehicle` and
  dropped everything else on the floor. A cyclist's phone could count steps
  for an hour with `fraudDetection.activityRecognition` on, `mode:
  'exclude'` set and nothing whatsoever to show for it. A bicycle now counts
  towards `vehicleSteps` and the `in_vehicle` flag: it is a machine carrying
  the phone, and its frame feeds the counter the same false rhythm a bus
  does. Only affects apps that ship `play-services-location` and turned
  `activityRecognition` on; for everybody else the tag was never populated
  either way, which is what `motionGate` is for.

### Changed

- The spectral scan behind `motionSampling`'s windows and the one behind the
  gate are now the same tested code (`MotionBand`), evaluated at the samples'
  own timestamps as before. No change to any `MotionWindow` figure.

## [2.7.2] - 2026-10-30

A patch: the dip 2.7.1 stopped counting twice was still counted twice when it
arrived over more than one sample.

### Fixed

- **A batch the sensor hub replays, or delivers out of order, was read as a
  counter that had restarted.** 2.7.1 ignores one reading below the last one
  as a HAL wobble, and takes a *second* one, above the first, as proof the
  counter is climbing from a new, lower base. A hub re-delivering readings it
  has already delivered looks exactly like that: 40,000 then 39,700, 39,800,
  39,900 pinned the anchor at 39,700, and the next genuine reading of 40,050
  put the day at 40,350 - the whole dip counted a second time, which is the
  bug 2.7.1 was written to close, left open for every dip that takes more
  than one sample to come back up. A phone whose hub does this through the
  day read a couple of percent above every other step app on it.

  A second low reading is now taken as a restart base only when it is a *new*
  reading: its event time is later than that of the reading already in hand -
  a re-ordered or replayed sample carries the earlier time it was really
  taken - and the steps the base would credit fit the time since that
  reading, at four steps a second. A counter that restarted while an OEM had
  the process dead passes both and is still picked up one sample later; a
  replayed batch passes neither and is ignored, which loses nothing, because
  the counter is cumulative and the next reading above the last one carries
  every step taken meanwhile. A sample whose own timestamp was unusable
  arrives stamped with the time it arrived, so it leans on the pace test
  alone.

  Only ever lowers a day's count, never raises it.

## [2.7.1] - 2026-10-17

A patch: two ways the day could read higher than the phone actually walked.

### Fixed

- **A counter reading that dipped but stayed high was counted twice.** Some
  HALs report below the previous reading with no restart behind it - float
  rounding, or a hub delivering a batch out of order. 1.3 ignored dips of
  three steps or fewer; anything larger was read as a counter that had
  restarted, the anchor was re-pinned at the low reading, and every step
  between it and the previous high was added to the day a second time. On a
  counter at 40,000 a re-ordered batch dips hundreds of steps, so a day of
  them crept the total up by hundreds. A restart and a wobble are now told
  apart by where the reading landed rather than how far it fell: a counter
  that restarted comes back near zero, or at least below half of what it had
  reached, and anything higher is ignored with the higher reading kept.
  Nothing is lost by ignoring it, because the counter is cumulative. A
  *second* reading below the last one and above the first proves the counter
  is climbing from a new base, so a counter that restarted at a high value is
  picked up one sample later instead of stalling the day.
- **A reboot the counter did not join claimed its whole lifetime total.**
  `TYPE_STEP_COUNTER` is specified to reset on reboot and a handful of OEM
  HALs do not. Uptime going backwards proves the device rebooted, never that
  the counter restarted with it, so the reading - a lifetime total - was
  claimed as steps since boot and landed on the day. The since-boot claim is
  now bounded by what there has been time to walk, four steps a second since
  boot; beyond that the delta since the last reading is claimed instead, as
  for any other gap. The same bound applies to the claim a fresh install
  makes on a device booted earlier the same day.

### Docs

- [TROUBLESHOOTING.md](docs/TROUBLESHOOTING.md) has **Another step app on the
  same phone shows fewer steps**: what steps counted while the process was
  dead, `stepSource: 'auto'`, `setOtherDevicesSteps()` and the install-day
  claim each contribute to the difference, and which of them a knob can turn
  off. Two of them cannot: a gap inside one day arrives through plain anchor
  arithmetic, so `gapRecovery` never sees it and `recoveredSteps` does not
  count it.
- [USAGE_MODES.md](docs/USAGE_MODES.md) has **Counting conservatively**: a
  preset for an app that would rather show fewer steps than too many, a table
  of what each knob costs, and what to measure before changing any of them.

### Tests

- `StepCounterEngineTest` covers a dip that stays high, a counter that
  restarted at a high value, and a reboot that left the counter running.

## [2.7.0] - 2026-10-05

A minor release: it adds `setCountFrom()`, and a start after
`stopTracking()` no longer counts what the phone walked while stopped.

### Fixed

- **Stop did not mean stop.** The hardware counter keeps counting while
  tracking is stopped, and the next `startTracking()` credited those steps
  as gap recovery - as if an OEM had killed the service: to today, spread
  across midnight onto both days, or from boot on after a reboot. A start
  after the user's own `stopTracking()` now counts nothing taken in between;
  recovery stays for a tracker something else stopped.
- **`resetToday()` and `clearHistory()` kept `setOtherDevicesSteps()`.**
  An app handing the phone to the next account had to clear today's figure
  itself, and the other days' - kept a week for their snapshots - stayed for
  the next account's snapshots. `resetToday()` forgets today's now, and
  `clearHistory()` every day's.

### Added

- **`setCountFrom(at)`**: nothing before `at` is counted - not this phone's
  steps, not any Health Connect app's, a watch's included - for a session that
  starts at sign-in, or a phone another account takes over. Health Connect is
  read from `at` on, every day, a record straddling it counted for its share
  after it. This phone cannot tell when the steps it already counted today
  were taken, so an `at` past today's start starts today over at the call,
  as `resetToday()` does, and steps taken before an `at` still to come are
  dropped as they arrive. The same `at` again changes nothing, so an app can
  set it on every launch; `null` clears it. Signed snapshots carry it as
  `countFrom`, next to Health Connect records left as stored for a server
  to apply it to, and the integrity log has a `count_from` event.

### Tests

- `HealthConnectReadsTest` has a third device test: a record across
  countFrom counts its share after it, and stays whole in the snapshot's
  raw records.

## [2.6.0] - 2026-10-04

A minor release: it adds `setOtherDevicesSteps()` and
`useHealthConnect({ readSources })`, and changes which app answers under
`'auto'` when several have steps for the day.

### Fixed

- **Under `'auto'`, a trusted watch could lose to an untrusted app with more
  steps.** The app with the most steps was picked first and its trust
  checked after. An app the coverage rule holds to the part of the day before
  this phone began counting - Google Fit or Samsung Health on the same phone,
  or under `wearableTrust: 'catalog'` an unlisted app that stamps a watch -
  won the pick with its larger total, was then allowed to add nothing, and
  the phone's own count stood while a trusted watch relay that was ahead
  went unused. Each app now competes on what its trust lets it add, and the
  one allowed the most answers; ties go to a trusted one. With one app, or
  with none ahead of the phone, nothing changes.
- **On Android 13 and lower, the permission check kept asking during a
  rate-limit block.** The provider refuses even that check once the app's
  quota is used up. 2.5 kept the last answer when it failed, but did not
  keep it for the next caller, did not wait out the pause and did not count
  the call: every read, every screen and the sensor's refresh asked again
  straight away for something Health Connect would refuse. There the check
  now counts on the read quota and waits out the pause like any read, and an
  answer kept after a failure is reused for five seconds like any other. A
  process that starts during a block falls back on the grants an earlier one
  read, rather than on none - which reported Health Connect as switched off.
- **A verification snapshot with `include: ['healthConnectRecords']` read
  the day twice**: page by page for `sources`, then again for the records,
  every page of it a second time against Health Connect's rate limits. The
  records now come from the sources' own read; only a type that read does
  not cover - distance, when `healthConnectReadTypes` leaves it out - is read
  on its own. `status` and `truncated` mean what they did.

### Added

- **`setOtherDevicesSteps(date, steps)`**: what the user's other devices
  counted on a day, as your server knows it - its total for the day less
  what this phone sent it. The package draws the notification and only knows
  this phone's count (and Health Connect's), so an app could not show the
  user's day across devices there. Now today's figure is shown on top of
  this phone's number - the notification, `stepsChanged`, `getTodaySteps()`
  and the daily goal (`goalProgressChanged`, `goalReached`) - and keeps
  counting live: 72 counted here and 629 set shows 701, then 702 at the next
  step. `StepSnapshot.otherDevicesSteps` says how much of `steps` it is;
  distance and calories include its share, from this profile's stride and
  weight. It never enters this phone's own figures - `deviceSteps`,
  `stepSource`, `resolved`, history, stats, the weekly and monthly goals,
  Health Connect writes, uploads - and a verification snapshot carries it
  apart, as `otherDevicesSteps`, so a server never counts it twice. `0`
  clears it; each day's is kept for a week.
- **`useHealthConnect({ readSources: false })`** reads the status alone:
  no `getStepSources()` and no `getCurrentStepSource()` on every refresh,
  foreground and source change, each of them Health Connect reads. `sources`,
  `hasWearable` and `current` stay empty. For a screen that only connects
  Health Connect.

### Tests

- `HealthConnectReadsTest` runs the package's reads against the platform's
  own Health Connect on an Android 14+ emulator - the first test here to
  exercise Health Connect itself - and pins the snapshot's single read.
  Opt-in: `-PstpHealthConnectTests`, on its own; see
  [TESTING.md](docs/TESTING.md#health-connect-on-a-device).

### Docs

- API.md has [`setOtherDevicesSteps()`](docs/API.md#setotherdevicesstepsdate-steps-promisestepsnapshot),
  `readSources`, and how `'auto'` picks among several apps; ARCHITECTURE.md
  the permission check on the read quota, the snapshot's single read and
  where other devices' steps are added; MIGRATING.md what moves from 2.5.

## [2.5.0] - 2026-10-03

Health Connect, checked against Google's guides - availability and
features, data format, writing, reading, aggregating, deleting, syncing,
metadata, rate limiting, on-device step tracking and vitals - starting from
apps running out of Health Connect's rate limits. A minor release: it adds
API, and per-minute records are opt-in.

### Fixed

- **Health Connect's rate limits ran out under ordinary use.** Health
  Connect meters every call an app makes - each page of records, each
  aggregate, each changes call, each insert and delete - over 15 minutes and
  over a day, tighter in the background, and once a quota is used up it
  refuses every call on it, this package's and any other Health Connect
  library's in the app. The package spent it freely: `useStepStats()`
  refreshes a window that includes today every 30 seconds while steps come
  in, and every refresh re-read the whole window, 1,000 records a page - a
  month of a busy watch was up to 60 calls per record type each time; a sync
  made one insert per pending day, and one read per pending day to see
  whether a wearable owned it; a `full` upload read Health Connect once per
  pending day, in the background, where the quota is tightest. And once the
  quota was gone the package kept calling, which kept it gone. Now:
  - pages are 5,000 records, the most Health Connect returns;
  - each day's answer is cached and Health Connect's changes feed - one call
    when nothing moved - says which days to drop, so a range reads only the
    days nothing vouches for: a month's stats refreshing during a walk read
    today alone;
  - a sync writes every pending day in one insert (up to 1,000 records per
    call; a batch that fails costs only its own days), and decides which
    days a wearable owns from one read per run of consecutive pending days
    the cache cannot answer; a `full` upload reads its pending days up front
    the same way;
  - after a refusal no call is made on that quota for 30 seconds, doubling
    to 15 minutes while refusals continue. Reads meanwhile answer the screen
    from what was read before and say `'rate_limited'`, explicit reads
    reject with `E_HEALTH_CONNECT_RATE_LIMITED`, a sync leaves its days
    pending, and evidence - a snapshot's `sources`, a `full` upload - says
    `'rate_limited'` with no sources rather than an old answer;
  - the refresh the step sensor asks for while walking stands down once
    this process has used half of either window.
- **On Android 12 and 13 a read could carry on past its last page.** Health
  Connect's guidance is that the last page's token can come back as an empty
  string rather than null there, and across some IPC boundaries; the package
  took empty for "more to come" and sent it back as the next page's token.
  Empty ends a read now.
- **A permission check that failed switched Health Connect off.** On
  Android 13 and lower the provider refuses even the permission check once
  the app's quota is used up; the failure read as "nothing granted", so
  `getHealthConnectStatus()` reported no grants, `healthConnectStatusChanged`
  fired, and the watch's steps dropped off the screen. A failed check keeps
  the last answer now.
- **`resetToday()` left the old count in Health Connect.** A day with no
  steps has nothing to write, so the mirrored record kept the pre-reset count
  for every other app until the next step's sync. It is deleted with the
  reset now. So is a day's record when exclude mode takes every one of its
  steps out (`fraudDetection.mode: 'exclude'`): it used to keep the flagged
  steps written before.
- **Android 8 was offered a Health Connect it cannot install.** The
  provider app needs Android 9, but on 8 the status said `not_installed`
  and `installable: true`, and `installHealthConnect()` - and
  `enableHealthConnect()` - sent the user to a Play listing that could not
  install it. It says `not_supported` there now.
- **Yearly stats could show today differently from the day view on an
  install day.** The long-window read left out the split of today at the
  moment this device began counting, which lets a phone-side app fill in the
  morning; it reads today the way the day view does now.

### Added

- **`HealthConnectStatus.rateLimit`**: whether reads or writes are held back
  after a refusal and for how long, and the calls this package made in the
  last 15 minutes and 24 hours. `'rate_limited'` joins `HealthConnectRead`
  (`RangeStats.healthConnect`, `StepSourceList.healthConnect`, a snapshot's
  `sourcesStatus`) and a snapshot's `healthConnectRecords.status`;
  `E_HEALTH_CONNECT_RATE_LIMITED` the error codes, with `details.retryAfterMs`
  and `details.quota`, also sent on the `error` event once per refusal;
  `rateLimited` the Health Connect `SyncEvent`. `useHealthConnect()` keeps its
  last sources when a read is refused, as for one that timed out.
- **Per-minute Health Connect records, opt-in:
  `healthConnectWriteGranularity: 'minute'`.** Google's write guide asks
  for steps as interval records - a minute at a time - so other apps can
  tell when they were taken, and Health Connect can weigh them against a
  watch's minute by minute; the package wrote one record per day. Now it
  can write a record for every minute with steps, distance and calories
  going with each minute's share. Steps whose minute is not known - credited
  by gap recovery or after a reboot, or taken before the switch - go into
  one record over the longest stretch of the day no minute covers. The
  records add up to the day's total exactly and never overlap, at any point
  of a write: Health Connect counts only one of two overlapping records from
  the same app. Each sync writes only the minutes that changed, in as few
  inserts as Health Connect allows. Switching back and forth replaces each
  day's records of the other kind at its next write;
  `writeHealthConnectSteps(date)` writes the way the sync does, and
  `deleteHealthConnectData()` takes minute records too. `'day'` stays the
  default for now and is planned to change in 3.0. The minutes live in a
  new table; the database moves to schema version 6 on its own.
- **`deleteHealthConnectData(startDate, endDate)`** deletes what the package
  mirrored into Health Connect for those days - its own day and minute
  records only, by client record id, never anything else the app writes -
  for an in-app "delete my data" or "disconnect".
- **`readHealthConnectVitals(startIso, endIso, { types })`** summarises the
  vitals of Google's vitals guide that other apps wrote - heart rate, resting
  heart rate, blood oxygen, respiratory rate, blood pressure, body
  temperature, blood glucose - per type: count, range, mean and the latest
  measurement. Read-only and opt-in: `healthConnectReadVitals` lists the ones
  to put on the sheet, each one more permission to declare
  (`READ_HEART_RATE` and so on; the Expo plugin's `healthConnect.vitals`),
  and `HealthConnectStatus.grantedVitals` says which the user allowed. Heart
  rate comes from Health Connect's own aggregate, two calls whatever the
  window.
- **Feature checks.** Background and history reads are Health Connect
  features; a provider too old for one cannot grant its permission. It is
  left off the sheet there, and `backgroundReadAvailable` /
  `historyReadAvailable` in the status say so.
- **`HealthConnectStatus.deviceStepTracking`**: whether Health Connect counts
  this phone's steps itself (Android 14 with SDK extension 20), and the
  package name its records carry here, from the platform's
  `getCurrentDeviceDataSource()` where it has it - which also makes an origin
  of any shape the platform gives this phone count as this phone.
- **Work profiles.** Health Connect does not work in one; an app running in
  one gets `availability: 'not_supported'` and `workProfile: true` rather
  than reads that fail and writes that vanish.
- Records the package writes carry the phone's maker and model with the
  phone device type, as Health Connect's metadata guidance asks. Raw records
  name Health Connect's extended device types - `'hearable'`, `'glasses'`,
  `'consumer_medical_device'` and the rest.

### Changed

- `healthConnectSyncIntervalMinutes` defaults to 15, from 30: the longest
  gap between writes Health Connect's guidance allows, and WorkManager's
  floor. Each sync is one insert now. The periodic sync waits while the
  battery is low, as the same guidance asks; a day's close and `syncNow()`
  still write at once.

### Docs

- API.md has a [Rate limits](docs/API.md#rate-limits) section, the new
  calls and per-minute records; TROUBLESHOOTING.md what to do about
  `E_HEALTH_CONNECT_RATE_LIMITED`; PERMISSIONS.md vitals, features, work
  profiles and the 30-day history window, which counts from the first
  grant; ARCHITECTURE.md the quota, the breaker, the source cache and the
  per-minute mirror.

## [2.4.0] - 2026-10-01

Fixes from a review of 2.3.7 and from checking the code around them, and one
addition - see Added.

### Fixed

- **`readHealthConnectSteps()` answered "no steps" when it could not read.**
  Without a Health Connect provider, without `READ_STEPS`, in the background
  without `READ_HEALTH_DATA_IN_BACKGROUND`, or when the read failed, it
  resolved `{ totalSteps: 0, records: [] }` - the same answer as a window
  nobody walked in. It rejects now, like `getHealthConnectRecords()`:
  `E_HEALTH_CONNECT_UNAVAILABLE` without a provider, `E_HEALTH_CONNECT_DENIED`
  without the grant or when Health Connect refuses the read (see below), and
  a failed read with its error.
- **With tracking on and the app closed, Health Connect was not read.** New
  in 2.3.7, which took the tracking service for the background, where Health
  Connect refuses reads without `READ_HEALTH_DATA_IN_BACKGROUND`. Health
  Connect does not: it asks AppOps whether the app is in the foreground, and
  a foreground service is. So without the background grant, a tracking app
  with its screen closed stopped following a watch that synced mid-walk in
  the notification, signed snapshots and `full` uploads with
  `sourcesStatus: 'not_consulted'`, and - in the sync job, which mostly runs
  with the app closed - wrote this phone's count of days a watch owned into
  Health Connect, where every other app reading it found the walk twice.
  The rule matches Health Connect's now, and the raw reads leave it to Health
  Connect: they pass its refusal on as `E_HEALTH_CONNECT_DENIED` rather than
  refusing first. The grant is only needed with tracking off, or while the
  phone's maker has the service killed.
- **The notification could stay on the day before until the first step.**
  The service redrew it when it ended the day itself - a sample, its
  heartbeat, the screen coming on. When something else ended it first - the
  Health Connect sync job in the night, or any read - the shade kept
  yesterday's count all morning, until a step came. It follows every end of
  a day now.
- **A database failure in the background crashed the app.** A save that
  failed - on a full disk, every ten steps, at midnight, when a recovery or
  a late batch was added, when a motion window was stored - threw on a
  background thread with nothing to catch it, taking the app down with it,
  and again at the next save. It is logged now, and the next save writes the
  day's whole total.
- **After the phone's language changed, the notification's counts kept the
  old format** until the service restarted, beside a distance in the new
  one.
- **Under `gapRecovery: 'today_capped'`, late steps from a closed day were
  not capped.** New in 2.3.7: steps the phone held across midnight and
  delivered after the day they were taken on had closed went to the new day
  as recovered steps, in full, however many there were. They count as one
  recovery now, within `gapRecoveryMaxSteps`; the rest is dropped.

### Added

- `notificationDistanceUnit`: `'km'` (the default, as before), `'mi'`, or
  `'auto'` - miles on a phone set up for the United States, the United
  Kingdom, Liberia or Myanmar. The notification always showed kilometres,
  and rewording `stp_notification_text` could not convert them. A
  `{unit}` token joins `notificationTitle`/`notificationText`, and the
  string resources `stp_notification_text_miles`, `stp_unit_km` and
  `stp_unit_mi`. Only the notification: every distance the API returns is
  still in metres.

### Docs

- `healthConnectBackgroundRead` was documented as needed for any read with
  the app closed, whose reads otherwise "return empty". With tracking on, the
  tracking service makes it unnecessary - see Fixed; it covers a Health
  Connect only app, tracking stopped, and a service the phone's maker killed.
- The README recommended `gapRecovery: 'today_capped'` for an app that pays
  per step. It hands the new day, as recovered steps nobody judged, whatever
  belonged to a closed day - an overnight gap's earlier share, and since
  2.3.7 a late batch, which no fraud check sees there. It recommends
  `'split'` now, the one policy that judges every step the tracker saw on
  the day it was taken, and `'drop'` where a paid day must never change.

## [2.3.7] - 2026-09-30

Fixes from a review of 2.3.6.

### Fixed

- **A failed Health Connect read passed for a day with no other apps.** A raw
  read that failed fell back to the aggregate API, whose errors were
  swallowed too, so the read came back empty - and that empty answer was
  cached, for 30 seconds for today and 10 minutes for a past day, as a read
  that found nothing. It was signed into snapshots as `sourcesStatus: 'read'`,
  sent with every day of a `full` upload made in the background without
  background read, and shown by `getStepSources()` and range stats. A failed
  read now reports `'failed'` and is not cached. In the background without
  `READ_HEALTH_DATA_IN_BACKGROUND`, where Health Connect refuses the read, it
  is not tried and reports `'not_consulted'` (raw records in a snapshot:
  `'not_granted'`).
- **A late batch across midnight counted on the wrong day, and escaped both
  days' checks.** New in 2.3.6, which kept a late sample's own time: its
  minutes landed on the day it was taken, but the day it counted towards was
  still chosen when it arrived. The steps counted on the new day, their
  minutes sat on the old one, and neither day's verdict judged them - a
  shaker run from 23:30 on a sleeping phone, woken after midnight, put up to
  half an hour of steps on the new day unflagged. A sample now counts on the
  day it was taken on. That day stays open for samples taken on it until one
  taken after midnight arrives; if the heartbeat, the screen coming on or a
  read closed it first, the steps are added to it afterwards
  (`historyBackfilled`, `reason: 'late'`) and it is judged again with them.
  `gapRecovery: 'today'` and `'today_capped'`, which never change a closed
  day, give them to the new day as recovered steps, and `'drop'` discards
  them. A read of that day adds any still waiting first, so a snapshot of
  yesterday taken the moment the phone wakes has them; the addition waits
  for the day's own close and never runs alongside another, so two verdicts
  for one day are not written at once; and a write that fails leaves them
  owed. An instrumented test runs that shaker: flagged `cadence` on the day
  before, nothing on the new day.
- **A read of yesterday just after midnight could miss its last steps.** The
  day's final save runs in the background, and `getYesterdaySteps()`, a
  signed snapshot of yesterday or its integrity report, read at the first
  open of the morning, could get there first - up to 9 steps short with the
  default `persistEveryNSteps`. Reads of a past day wait for the latest close
  to land now.
- **The notification could show yesterday for up to a minute after the
  screen came on.** The heartbeat that ends the day does not tick while the
  CPU sleeps. The service also ends it on the date-change, clock, zone and
  screen-on broadcasts now.
- **An app that never started tracking got no background sync.** New in
  2.3.6, which scheduled the sync and retention jobs only while tracking was
  on, so that `stopTracking()` would stay done - leaving an app that only
  reads Health Connect, or a user who never allowed activity recognition,
  with nothing but `syncNow()`. Only `stopTracking()` keeps the jobs
  cancelled now, until `startTracking()`.
- **The notification's own words were English only.** The title and the goal
  line were written in code. They are string resources now,
  `stp_notification_title` (a plural) and `stp_notification_goal`, which an
  app translates or rewords in its own resources like the others. The
  distance uses the phone's number format.
- **`resetToday()` just after midnight wiped the day before.** With that day
  not yet ended - no step, heartbeat or read since midnight - it lost the
  steps not yet saved, its final verdict and its `dayChanged`. The day is
  closed first now. Present since 1.0; late batches, which keep a day open
  past midnight, made it likelier.
- **`useStepStats` did not reload when a past day grew.** A
  `historyBackfilled` - a recovery, or now a late batch - left the chart on
  the old number until the next refresh. It reloads quietly.
- **`useStepTracker` kept its error after a later call succeeded.** It clears
  on the next success.
- **Two error codes were listed but never sent.** `E_DATABASE` is sent for a
  database failure - a full disk, a corrupt file - which arrived as
  `E_UNKNOWN`. `E_NOT_INITIALIZED` cannot happen, since every method works
  before `initialize()`; it is deprecated, and stays in the type until 3.0.

### Added

- `historyBackfilled` `reason: 'late'`.

## [2.3.6] - 2026-09-29

Fixes from a review of 2.3.5.

### Fixed

- **Honest walks were flagged as fraud.** A sensor sample more than a minute
  old had its time replaced with the moment it arrived. With the screen off
  and the CPU asleep, the phone's step counter keeps a walk's samples in the
  sensor hub and delivers them in one batch minutes later, so the whole walk
  landed in one minute: hundreds of steps, a strong `cadence` flag, and those
  steps counted in `suspectSteps` - and taken out of every number under
  `mode: 'exclude'`. A sample up to 30 minutes late now keeps the time it was
  taken, read on the elapsed-realtime clock or, for the HALs that stamp it,
  the wall clock. One whose timestamp is unusable or older is parked as
  `untimedSteps` at the minute it arrived in, never as timed steps. A JVM
  test walks five minutes with the screen off and delivers them in one
  batch: stamped with the arrival they make one 550-step minute and a
  cadence flag, placed by their own timestamps six minutes of about 110 and
  no flag.
- **Steps added to a day during an upload were never uploaded.** A
  successful upload marked every day it sent as done, even one that changed
  while the request was in flight. A backfill for yesterday landing then -
  likely on Xiaomi, Oppo and Vivo phones, where the app opens in the morning
  and calls `syncNow()` just as the first sample backfills the night the
  service was killed - never reached the server. Health Connect sync had the
  same race. A day is marked done only if it has not changed since the sync
  read it, so one that grew goes again with its new total.
- **The day changed only on the first step after midnight.** A phone lying
  still kept yesterday's total in the notification, `getStepsForDate(today)`
  and `getCurrentStepSource()` answered with yesterday's date and count, and
  `dayChanged`, the closing day's final save and its end-of-day verdict
  waited for the first step or the app being opened. The service's
  once-a-minute heartbeat and every read of a day now end the day when the
  date has moved on, and `stepsChanged` follows for the new day.
- **`getHealthConnectRecords()` failed with `E_UNKNOWN` on Android 8–13 for
  an instant with an offset** such as `+05:30`: native parses with
  `Instant.parse`, which before Android 14 reads only a `Z` time. It and
  `readHealthConnectSteps()`, which checked nothing, now send UTC, converted
  in JS. A time with no zone names no instant and rejects with
  `E_INVALID_CONFIG`; it failed on every version before.
- **`getPendingSyncCount()` never reached 0 without a remote URL, or with
  Health Connect writes off.** It counted days any target had not taken,
  whether the app used that target or not. It now counts the days a target
  in use has not accepted, and leaves today out for Health Connect, which
  writes it again on every pass.
- **`syncNow()` reported the queued remote upload as `success: true` with an
  `error`.** The entry says `queued: true` instead and carries no error, and
  the upload's `syncCompleted` now fires even when there is nothing to send.
- **The next launch undid `stopTracking()`'s cancelling of background
  work.** It cancels the sync and retention jobs, and `initialize()`
  scheduled them again on every launch. `initialize()` and `updateConfig()`
  schedule them only while tracking is on.
- **A partial `fraudDetection` or `motionSampling` patch failed the type
  check.** `enabled` was required in both types, so
  `updateConfig({ fraudDetection: { mode: 'exclude' } })` did not compile,
  though native patches these objects key by key. It is optional now.

### Added

- `SyncEvent.queued`.

### Docs

- `remoteSyncHeaders` was documented as stored in the clear. It has been
  sealed with an Android Keystore key since 2.0.
- ARCHITECTURE said zero report latency made late samples no practical
  concern. It makes the hub deliver on time only while the CPU is awake; a
  sleeping phone gets its samples in a batch minutes late. What that means
  for the minute buckets and for midnight is now written down: steps taken
  just before midnight on a sleeping phone and delivered after it still
  count towards the new day.

## [2.3.5] - 2026-09-28

### Fixed

- **`useStepStats` stopped live-refreshing after the clock was set back.**
  Its 30-second throttle was worked out from `Date.now()`, so after a
  refresh followed by the clock going back hours, the next refresh waited
  those hours. The wait is clamped to 30 seconds now. Refreshes on
  foreground and at midnight were not affected.

## [2.3.4] - 2026-09-28

Published by hand, without npm provenance.

### Fixed

In-memory intervals were measured on the wall clock. After the user set the
phone's clock back - hours, by hand; automatic time and time zone changes do
not do this - "now minus then" went negative and each interval held until
the clock caught up. All are measured on `SystemClock.elapsedRealtime()`
now:

- **Live step events stopped.** The `stepsChanged` throttle held every step,
  and its trailing event waited as long as the clock had moved, so the
  app's live count - `useStepTracker` included - froze for hours. The
  notification, already on the uptime clock, and `getTodaySteps()` were
  unaffected.
- **The Health Connect grant cache** looked fresh, so a permission granted
  or revoked meanwhile was not seen by reads; `getHealthConnectStatus()`
  reads fresh and was right.
- **Today's cached sources** did not expire, so a watch's steps looked stuck
  in the app. Signed snapshots read fresh.
- **The once-a-minute source refresh** stopped, so the notification stopped
  picking up the watch.
- **The once-a-minute integrity check** stopped; the end-of-day verdict and
  the `clock_changed` event were not affected.
- `getTrackingHealth().heartbeatAgeMs` reads -1 rather than a negative age
  when the stored heartbeat lies in the future of a clock set back.

Wall times stay where a time of day is meant - record and event timestamps,
the clock-change detector, `bootId`.

## [2.3.3] - 2026-09-28

Published by hand, without npm provenance.

### Fixed

- **The per-day refill's time is measured on the uptime clock.** Its
  deadline and budget came from the wall clock, so a clock set back during
  a range read could hand the refill more time than was left and time the
  range out; set forward, less than there was. They now come from
  `SystemClock.elapsedRealtime()`, the clock the range's own timeout runs
  on.

## [2.3.2] - 2026-09-28

Published by hand, without npm provenance.

### Fixed

- **The per-day refill could still push a range past its timeout.** Its 8
  seconds were counted from when it started, not against the range's 15:
  after a slow first read the two together could run over, and the whole
  range fell back to the phone's count. It now takes 8 seconds or what is
  left of the range's time less 2 seconds for the aggregate fill, whichever
  is less, and none at all when too little is left - the gap then comes
  from aggregates straight away.
- A stale doc comment on retention, left above the new one in 2.3.0.

## [2.3.1] - 2026-09-28

Published by hand, without npm provenance.

Fixes from a review of 2.3.0.

### Fixed

- **`useStepStats` could show a stale window.** Loads overlap - a new
  period, midnight, a live refresh - and a slow answer for the old window
  could land after the new one. Only the newest request's answer is shown
  now. Rolling windows still refresh live: they always end today, whatever
  `offset` says.
- **The per-day refill could time out a whole range.** With
  `healthConnectIgnoreManualEntries` on, the days a busy read missed were
  re-read one after another inside the range's 15 seconds. They are read
  four at a time now, within 8 seconds; a day that budget does not reach is
  answered from aggregates, losing only its manual split rather than the
  whole range falling back to the phone's count.
- **Raising the goal did not fire `goalReached` again.** The marker was the
  period alone, so after 5,000 was reached, reaching a new goal of 10,000 the
  same day fired nothing. The goal celebrated is stored with it: a higher
  goal fires again, a lower one does not.
- **Days kept for upload lost their minute evidence.** 2.3.0 kept a day not
  yet uploaded, with its summary and verdict, but still deleted its minutes
  and integrity events, so its `full` upload reported zero minutes. They are
  kept with the day now.

### Docs

- `hasAttestationKey()` means `attestDevice()` ran. On a device that refuses
  attestation it made an unattested key, and this is true for it;
  `getAttestationKeyInfo().attested` says whether the hardware vouched.

## [2.3.0] - 2026-09-28

Published by hand, without npm provenance.

Fixes from a review of 2.2.1. Two defaults change - see Changed.

### Fixed

- **A command after stop crashed the app.** A command reaching the service
  after tracking stopped - a Pause button left on screen, a config change
  racing a stop - made it stop without `startForeground()`, and Android
  killed the app with `ForegroundServiceDidNotStartInTimeException`. It now
  promotes first, as the stop command always did. Reproduced on 2.2.1 on an
  emulator; gone on 2.3.0.
- **A key made by a signed snapshot passed for an attested one.** Signing
  before any `attestDevice()` made an unattested key, and
  `hasAttestationKey()` then returned true: an app that checked it never
  attested, and uploads started carrying signatures from a key no server
  had, which signature auth also accepted. Only a key from `attestDevice()`
  counts now, for all three. `DeviceAttestation.createdBy` says which made
  the current key.
- **An empty `sources` in a snapshot could mean a failed read.** A timeout or
  an error gave `sources: []`, signed. The snapshot now reads sources fresh
  with 15 seconds, and carries `sourcesStatus` (`'read'`, `'not_consulted'`,
  `'timed_out'`, `'failed'`) inside the signature. Each record of a `full`
  upload carries it too.
- **`stopTracking()` could be undone.** It only sent the service a command,
  which Android may refuse while the app is in the background, so
  `shouldAutoStart` stayed on and tracking returned at the next launch or
  reboot; the snapshot it returned still said `running`. The module now
  records the stop itself, and a service that misses the command stops on
  its next heartbeat.
- **Retention deleted days that were never uploaded.** An endpoint down for
  longer than `historyRetentionDays` lost those days for good. Days a sync
  target in use has not accepted are now kept, up to a year.
- **Distance and calories were all-or-nothing.** A range read that hit the
  cap dropped even today's measured distance. They are read newest first
  like steps now, and only the days the read did not reach are derived.
- **With `healthConnectIgnoreManualEntries` on, days filled from aggregates
  kept their manual entries**, so a range could count what the day view
  left out. Those days are read again one at a time instead.
- **Cancellation was swallowed** by the single-day sources read, which then
  carried on in a cancelled coroutine.
- **Steps could be lost on phones that count with the step detector**: the
  non-wake-up detector dropped steps once its buffer filled with the screen
  off. The wake-up variant is used where the phone has one.
- **`useStepStats` only reloaded at midnight.** It now also reloads on
  foreground and, for a window with today in it, at most every 30 seconds
  while steps come in, without flipping `loading`.
- **A custom `notificationIcon` removed by resource shrinking fell back
  silently.** It is logged now, the keep rule is documented, and the Expo
  plugin writes it.

### Changed

- **The notification is private on the lock screen.** Steps are health
  data: on a phone set to hide sensitive content when locked, it shows
  "Counting steps" and no count. `notificationLockScreen: 'public'` restores
  the old behaviour. Existing notification channels are left as they are;
  the setting lives on each notification.
- **`hasAttestationKey()` is false for a key only a snapshot made**, so an
  install that never attested attests once after upgrading.

### Added

- `notificationLockScreen`, `DeviceAttestation.createdBy`,
  `VerificationSnapshot.sourcesStatus`, `STATS_LIVE_REFRESH_MS`.
- Expo plugin: `healthConnect: false` removes the Health Connect
  privacy-policy activity and alias from an app that never uses Health
  Connect; `notificationIcon` writes the keep rule.

### Docs

- The device integrity hints are called what they are: Magisk hides root
  from all of them, so they are hints for review, and Play Integrity and
  key attestation are what a server trusts.
- An older build over a newer one drops the database, unsynced days
  included - documented rather than changed, since the alternative is a
  crash on every launch.

## [2.2.1] - 2026-09-28

Published by hand, without npm provenance.

Fixes from a review of 2.2.0.

### Fixed

- **An incomplete steps read no longer drops the newest days.** A per-source
  read over a range - monthly stats, the sources list - read oldest first and
  stopped at its cap of 60,000 records, which a watch and Health Connect's
  own count writing a record a minute reach in about three weeks: the most
  recent days, today included, lost the watch and showed the phone's count.
  Steps are now read newest first, and the day the read stopped in and every
  day before it are answered from each app's daily totals through the
  aggregate API. On an emulator with 92,160 records over 32 days, 2.2.0
  returned exactly 60,000 steps for a 31-day window; 2.2.1 returns them all.
- **A range read that runs out of time says so.** Range stats and the
  sources list gave up after 4 seconds and fell back to this device without
  a word. They now allow 15, and `RangeStats.healthConnect` and
  `StepSourceList.healthConnect` report `'read'`, `'not_consulted'`,
  `'timed_out'` or `'failed'`; `useHealthConnect` keeps its last sources on a
  read that did not finish.
- **Read types and writes the app set itself must be declared again.** 2.2.0
  skipped any undeclared optional permission quietly, including a
  `healthConnectReadTypes` entry the app listed and writes it turned on
  itself - a mistake that should show at once. Only the defaults are skipped
  now; what the app sets itself rejects with `E_HEALTH_CONNECT_NOT_DECLARED`,
  as before 2.2.
- **Refusing to let the app write is not a refusal.** With reads on,
  `stepsGranted` needed `WRITE_STEPS` too, so a user who allowed reading and
  unticked writing was counted as refusing and asked again. Reading steps is
  enough now; `WRITE_STEPS` counts only for an app with reads off.

## [2.2.0] - 2026-09-28

Published by hand, without npm provenance.

Fixes from a review of 2.1.1, and the additions they needed.

### Fixed

- **Unticking distance is no longer a refusal.** A request after which the
  user allowed steps but not distance counted towards Health Connect's
  two-refusal limit, and `enableHealthConnect()` - waiting for everything
  config asks for - showed the sheet again on every call, then sent the
  user to Health Connect's settings on every call while steps worked. Only
  a refusal of steps counts now, `shouldOpenSettings` is about steps, and
  `enableHealthConnect()` is done once steps are allowed.
- **A partial distance read is not reported as measured.** A per-source read
  that failed part way or stopped at the page cap kept what it had read:
  labelled `health_connect` at the cap, `not_read` with a non-zero value
  after a failure. An incomplete read is now discarded - distance zeroed,
  `not_read`, derived - and the same goes for calories; an incomplete
  active-calories read reports `-1`. The cap is raised from 50 to 60 pages
  so 35 days of a watch writing a record a minute fits.
- **`authFailed` no longer depends on the clock.** It compared wall-clock
  times, so a clock moved between a refusal and new credentials could keep
  or clear it wrongly. It now compares a counter bumped on every credential
  change with the one each attempt read, and the order of attempts.
  Timestamps stay, for display. A refusal stored by 2.1 is not reported
  after the upgrade; the next scheduled upload files it again.

### Added

- **`getSignedSnapshot(date, options)`** returns only the signature block. A
  signed `getVerificationSnapshot()` carries the snapshot twice, as an
  object and as `signedPayload`.
- **`minutesStatus` and `motionWindowsStatus`** on a snapshot that
  `include`s them: `'enabled' | 'disabled'`, so an empty list is not
  ambiguous.
- **`HealthConnectStatus.stepsGranted`**: steps allowed for everything config
  turns on.

### Changed

- **The permission request fits the manifest.** Writes are on by default,
  and an app that declared no `WRITE_*` got `E_HEALTH_CONNECT_NOT_DECLARED`
  from its first request. What the package can do without - the write set,
  distance and calories - is now not asked for when undeclared, and
  `writeRequired` reads `false` without `WRITE_STEPS`. An undeclared
  `READ_STEPS` or explicit opt-in still rejects. `undeclaredPermissions`
  still lists all of them. Turning writes off by default is still planned
  for 3.0.

## [2.1.1] - 2026-09-27

Published by hand, without npm provenance.

### Fixed

- **A partial Health Connect grant no longer turns Health Connect off.** The
  sheet lets the user untick any single permission, and every earlier
  release read only when all three read permissions were granted and wrote
  only when all three write permissions were: a user who allowed steps but
  refused distance got no watch steps and no mirror, with no error. Steps
  alone now suffice for both. Distance and calories are read and written
  when granted and derived from stride when not, and ungranted types are no
  longer asked for on every read.

### Added

- `HealthConnectStatus.canReadSteps`, `grantedReadTypes`, `canWriteSteps`
  and `grantedWriteTypes`: what the user actually allowed. `useHealthConnect`
  loads sources on `canReadSteps`. `granted` and `canRead` keep their
  meaning.
- `distanceSource` on every `StepSource` (`'health_connect' | 'derived' |
  'none' | 'not_read'`) and on the resolved day (`'health_connect' |
  'derived'`), so a server checks distance against steps only where the
  distance was measured.

### Changed

- Cached Health Connect sources are dropped when the grants change, so a
  distance the user allows later shows up at once instead of up to ten
  minutes on for a past day.

## [2.1.0] - 2026-09-27

Published by hand, like 2.0.1, so it carries no npm provenance.

Additive: the evidence a server-side verifier scores, signed with the
totals; background upload failures that survive until the app looks; fewer
Health Connect permissions for apps that read steps alone. Nothing existing
changes shape unless asked.

### Added

- **`getVerificationSnapshot(date, { include })`** puts the evidence behind
  a day's totals inside the signed payload: `'minutes'` (the per-minute
  buckets), `'motionWindows'` and `'healthConnectRecords'` (the raw records,
  of `healthConnectRecordTypes`, default steps). One signature and one Play
  Integrity `requestHash` then cover what a server scores for cadence or
  motion, where before only the totals were signed and a modified app could
  send doctored minutes beside them. `include` is echoed; the records carry
  a `status` that says why they are missing when they are. Without
  `include` the snapshot is the 2.0 shape, and `schemaVersion` stays 2.
- **`getSyncStatus()`** returns what remote uploads last did, stored across
  process deaths: last attempt and success, consecutive failures, the last
  failure with its reason and HTTP status, pending days, and `authFailed` -
  the credentials were refused and nothing has changed since. Uploads run
  in WorkManager, usually with no JS to hear `syncAuthFailed`; the refusal
  used to be lost, and every later run failed the same way unnoticed.
- **`healthConnectReadTypes`** config, default
  `['steps', 'distance', 'totalCalories']`. An app that reads steps alone
  sets `['steps']` and declares and asks for `READ_STEPS` only; distance and
  calories on a day answered from Health Connect are then derived from the
  step count. The Expo plugin takes the same list as `healthConnect.readTypes`.
- **Distance records** in `getHealthConnectRecords(start, end, { recordTypes })`
  and in change tracking through
  `getHealthConnectChangesToken({ recordTypes })`, for per-interval distance
  checks. Records now carry `recordType`; distance ones carry
  `distanceMeters` in place of `count`. Steps alone remains the default, and
  each type needs its own read grant.
- **`prepareIntegrity(cloudProjectNumber)`** prepares Play Integrity's token
  provider ahead of the first `requestIntegrityToken()`, which otherwise pays
  for it.
- **`StepTrackerError.details`.** `E_INTEGRITY_FAILED` carries
  `{ playErrorCode, playError, retryable }`, and the docs list which of
  Play's codes are temporary.

### Changed

- `HealthConnectStatus.canRead` is measured against `healthConnectReadTypes`;
  with the default it is the same three permissions as before.
- A raw Health Connect read whose grant is revoked mid-call rejects with
  `E_HEALTH_CONNECT_DENIED` rather than `E_UNKNOWN`, and the message names
  the missing permission.

## [2.0.1] - 2026-09-27

Fixes from a review of 2.0.0. No API changes.

### Fixed

- **`updateConfig()` re-derives weekly and monthly goals.** `initialize()`
  derived them as the daily goal × 7 and × 30; `updateConfig()` did not, and
  the native side kept the old values. Since 2.0 `useStepTracker` sends every
  config change through `updateConfig()`, so a user who changed their daily
  goal kept weekly and monthly goals from the old one. A patch that sets them
  explicitly keeps its own.
- **`updateConfig()` validates like `initialize()`.** It skipped every check -
  height and weight ranges, the fraud thresholds, the `https` rule for
  `remoteSyncUrl`, `wearableAllowlist` - so bad values were clamped natively
  instead of rejected. An `http://` endpoint is still accepted when an
  earlier call set `remoteSyncAllowHttp`.
- **Both now reject values that were only clamped before:** negative goals,
  throttles and sync intervals, a stride over 3 m, a `NaN` daily goal, and
  unknown `sex`, `stepSource`, `wearableTrust`, `gapRecovery` and
  `remoteSyncPayload` values - all `E_INVALID_CONFIG`.
- **Unknown React Native version builds the new architecture.** When
  `node_modules/react-native` is not where the build looks and
  `newArchEnabled` is not set, 2.0.0 built the old-architecture code, which
  React Native 0.82+ cannot run. An explicit `newArchEnabled=false` still
  builds the old one.
- **The AGP lookup for `com.android.legacy-kapt`** tries every class loader
  that can see the app's AGP, not only the root buildscript's. An app with
  AGP in a `plugins {}` block built with 2.0.0 too in testing - React
  Native's Gradle plugin puts AGP on the root classpath anyway - so this
  covers setups without that plugin.
- **`schemaVersion` docs.** It was described as `2` from 1.5, with "absent"
  meaning the 1.4 shape. No 1.x release sent it: a snapshot without it is
  the 1.5 shape if it carries `integrity`, the 1.4 shape if not, and both
  parse as version 2 with fields missing.

### CI

- A fourth compatibility build: React Native 0.77.3 with the new architecture
  turned off, the path events take on the old architecture.
- The tag workflow stopped at `npm publish` for want of an `NPM_TOKEN`
  secret, so 2.0.1 was published by hand and carries no npm provenance,
  like 2.0.0.

## [2.0.0] - 2026-09-27

Current toolchains, a manifest that declares only what sensor counting
needs, and the pieces a server-side verifier was missing. Breaking changes
are listed first, with what to do about each in
[Migrating from 1.x](#migrating-from-1x).

### Breaking

- **Minimal library manifest.** The library now merges in only
  `ACTIVITY_RECOGNITION`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_HEALTH`,
  `POST_NOTIFICATIONS`, `RECEIVE_BOOT_COMPLETED` and `WAKE_LOCK`. The Health
  Connect permissions and `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` are declared
  by the app, and only when it uses them - no app inherits a permission it
  then has to justify to Play. A config that asks for an undeclared Health
  Connect permission rejects with the new `E_HEALTH_CONNECT_NOT_DECLARED`,
  naming the missing entries, instead of Health Connect silently leaving them
  off its sheet; `HealthConnectStatus.undeclaredPermissions` lists them up
  front. Without the battery permission `requestDisableBatteryOptimization()`
  opens the settings list, and `BackgroundRestrictionStatus.directPromptAvailable`
  says so.
- **Typed events on the new architecture.** Events reach JS through
  codegen-typed emitters (`onStepsChanged` and so on) instead of
  `RCTDeviceEventEmitter`. `StepTracker.addListener` and the hooks handle both
  architectures; code that subscribed to `StepTrackerPro:<event>` through its
  own `NativeEventEmitter` stops receiving events on the new architecture.
- **`useStepTracker` applies config changes.** It used to read config once,
  on mount, and silently drop every later change. It now pushes a change
  through `updateConfig()`, compared by value so a new object literal on each
  render is not a change. An app whose config legitimately changes will now
  see it take effect.
- **Refused uploads are not retried.** A 401 or 403 from `remoteSyncUrl`
  raises `syncAuthFailed` and ends the attempt; retrying the same credentials
  only earned more refusals. Other failures back off and retry as before.
- **The codegen spec changed** (new methods, the emitters, a second argument
  to `getVerificationSnapshot`), so the app's native code has to be rebuilt -
  as for any native module upgrade.

### Build and toolchains

- Builds on **AGP 9** with `android.builtInKotlin` either way. Built-in Kotlin
  refuses the Kotlin Android and kapt plugins, so the library applies AGP's
  `com.android.legacy-kapt` and adds the `gradle-kotlin` artifact that
  provides it - React Native apps do not have it on the classpath - at the
  host's AGP version. The architecture shims are registered as Kotlin
  sources too, which built-in Kotlin needs. `android.newDsl=true` builds as
  well.
- **React Native 0.82+ is new-architecture-only**, detected from the app's
  `react-native` package rather than trusting `newArchEnabled`, which newer
  templates may drop.
- `kotlinOptions {}` replaced with `compilerOptions`; Room's JVM-default
  requirement uses Kotlin 2.2's typed `jvmDefault` where it exists.
  `project.buildDir` replaced with `layout.buildDirectory`.
- The **Health Connect client follows compileSdk**: 1.1.0 stable from
  compileSdk 36, 1.1.0-beta01 below. `ext.healthConnectVersion` still pins.
- The library declares **minSdk 26** whatever the app says, so an app on
  React Native's template default of 24 fails the manifest merge naming this
  package.
- Inside an app the library's buildscript adds no AGP or Kotlin plugin of its
  own; only a standalone build of the package does.
- `getCurrentActivity()` replaced with `reactApplicationContext.currentActivity`
  (deprecated in React Native 0.80), and the three deprecation warnings
  Kotlin 2.2 raised in the package fixed. It compiles warning-free on RN 0.77
  and 0.87.
- **CI builds the packed library in real apps** made from React Native's
  template - 0.77.3 on AGP 8.7, 0.87.2 on AGP 9.2 with built-in Kotlin off
  and on - and checks the merged manifest carries no opt-in permission. The
  README has the compatibility table.

### Added

- **Play Integrity**: `requestIntegrityToken({ requestHash, cloudProjectNumber })`,
  a standard request bound to a signed snapshot's `payloadSha256`. Compile-only,
  like Activity Recognition: the app adds `com.google.android.play:integrity`,
  and without it the call rejects with `E_INTEGRITY_UNAVAILABLE`.
- `hasAttestationKey()` and `getAttestationKeyInfo()`, so an app attests once
  instead of replacing the key on every launch.
- `schemaVersion` and `libraryVersion` on the verification snapshot, first,
  so a server can pick a parser across releases. `schemaVersion` is 2.
- **Sealed remote-sync headers.** `remoteSyncHeaders` are encrypted with an
  AES-GCM key in the Android Keystore before they are stored; 1.x plaintext
  headers are sealed on first read.
- `syncAuthFailed` event and `remoteSyncAuth: 'signature'`, which sends no
  stored headers and authenticates uploads with the device key alone.
- `getHealthConnectRecords(start, end)`: every step record as stored - id,
  client record id, source app, recording method, device, start and end with
  zone offsets, last-modified time, count.
- `getHealthConnectChangesToken()` and `getHealthConnectChanges(token)`:
  inserted, updated and deleted step records since a cursor, with expired
  tokens reported as `tokenExpired` rather than thrown.
- `StepSource.hourlySteps` (24 local hours; every entry -1 on the aggregate
  path) and `StepSource.activeCalories` behind the opt-in
  `healthConnectReadActiveCalories`.
- `removeAllListeners(event?)`.
- **Jest mock** at `react-native-step-tracker-pro/jest`: every method a
  `jest.fn` resolving with an empty-day value, `__emit` to fire listeners,
  static hooks.
- **Expo config plugin**: declares the opt-in permissions and raises
  `android.minSdkVersion` to 26. Checked against `@expo/config-plugins` 57.
- A **publish workflow** that runs `npm publish --provenance` on a version
  tag.

### Fixed

- **Forged reboots.** `BootReceiver` logs a `reboot` integrity event only
  when `Settings.Global.BOOT_COUNT` has moved since the last one it logged,
  so an unprotected `QUICKBOOT_POWERON` from another app - or the duplicate
  some devices send - no longer writes fake reboots. The meaningless
  `priority="1000"` is gone.
- `SECURITY.md` and `CONTRIBUTING.md` are published; the changelog linked to
  both. The `author` field names the author.
- Changelog dates for 1.0.0, 1.3.0 and 1.4.0 now match the npm publish dates.

### Deprecated

- `removeListener()` with no argument. It removes every listener in the app,
  the hooks' included, and now warns once. Use `removeAllListeners()`. The
  no-argument form goes in 3.0; `removeListener(event)` stays.

### Not changed

- **Android only.** iOS stays unsupported, now stated plainly: autolinking
  skips it, `isSupported()` is false, and every method rejects with
  `E_UNSUPPORTED_PLATFORM`.
- The codegen types still come from `react-native/Libraries/Types/CodegenTypes`:
  React Native 0.77, the floor, does not export them from `react-native`.

### Migrating from 1.x

The full guide, with before-and-after examples per mode, is
[docs/MIGRATING.md](docs/MIGRATING.md). In short:

1. **Declare the Health Connect permissions you use** in
   `android/app/src/main/AndroidManifest.xml` - the snippets are in
   [docs/PERMISSIONS.md](docs/PERMISSIONS.md#what-the-library-declares-and-what-you-add).
   Delete any `tools:node="remove"` lines you added for them; they now remove
   nothing. Expo apps list the package under `plugins` instead.
2. **Declare `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`** if you use the direct
   battery dialog; otherwise do nothing and the settings list opens.
3. **Subscribe through `StepTracker.addListener`** (or the hooks), not a
   `NativeEventEmitter` of your own.
4. **Replace `removeListener()` with no argument** by `removeAllListeners()`,
   or better, keep and `remove()` the subscriptions you create.
5. **Handle `syncAuthFailed`** if you set `remoteSyncHeaders`: refresh the
   token with `updateConfig`, then `syncNow()`.
6. **Pass config to `useStepTracker` from one component**, and expect changes
   to it to apply.
7. **Raise `minSdkVersion` to 26** if your app is still on React Native's
   default of 24.
8. Rebuild the native app.

## [1.5.0] - 2026-09-27

Integrity checks for apps that pay for steps: flag the ways a count is
faked, log what happened to the device, and let a server verify where the
numbers came from. Everything is opt-in. With `fraudDetection` left off,
nothing is recorded, every new figure is `0`, and every number is what it
was.

### Added

#### Per-minute step buckets

- With `fraudDetection.enabled`, every step this phone watches being taken
  is placed on the minute it was taken in: a new `step_minute` table,
  counts only, pruned at `historyRetentionDays`. `getStepMinutes(from, to)`
  reads it.
- A new engine hook reports each observed delta with the span it was taken
  in. Steps credited by gap recovery, and paused steps, are never observed.
- A lump after a silence — a sensor batch that overflowed with the screen
  off, or the first sample after a dead process — is parked as
  `untimedSteps` at the minute it arrived in and never judged for cadence.
  Spreading it across the gap would invent exactly the steady count the
  detector looks for.
- Each minute also counts the steps that arrived while charging, and while
  Activity Recognition said still or in a vehicle.

#### A fraud detector

- `FraudDetector` is pure Kotlin and judges a day from its minutes and
  motion windows. Strong flags: `cadence` (a minute over `maxCadenceSpm`,
  default 200), `steady_cadence` (`steadyCadenceMinutes`, default 30, in a
  row that never move by more than one step a minute: a swing gadget or
  motor), `continuous` (the excess past `maxContinuousMinutes`, default
  180), `charging`, `in_vehicle` from three minutes, `shake` (a motion
  window at 3.3 Hz or faster, hard and tonal) and `daily_volume` (the excess
  over `maxDailySteps`, default 50,000). Weak flags, evidence only:
  `activity_still`, `night`, `swing`, and `in_vehicle` under three minutes.
- `suspectSteps` is the strong flags' minutes, each counted once, plus the
  daily excess. It is on `StepSnapshot`, `DayRecord`, the verification
  snapshot and, with the checks on, the `'full'` remote payload.
- Today is re-judged about once a minute, from the sensor path while steps
  arrive and from the service heartbeat after they stop; a closing day gets
  a final verdict at rollover. Verdicts are stored in `integrity_day`.
- `getIntegrityReport(date)`: the flags with their evidence, the day's
  events, minute totals, the rules in force, charging and Activity
  Recognition state, and device hints.
- `suspiciousActivity` event, once per new flag, and an
  `onSuspiciousActivity` option on `useStepTracker`.
- Every threshold turns off at `0`. The defaults stay clear of honest
  walks, treadmill sessions and runs in the JVM tests; they are starting
  points to tune on real data.

#### Exclude mode

- `fraudDetection.mode: 'exclude'` takes `suspectSteps` out of this
  device's count before sources are resolved, and so out of everything the
  package shows or sends: `getTodaySteps()`, `stepsChanged`, the
  notification, goals, stats, the Health Connect mirror and the remote
  upload. `deviceSteps` stays raw, and `ResolvedStepSource.suspectStepsExcluded`
  says how much came out. Changing mode clears the continuity baseline.
  The default, `'flag'`, changes no number.

#### An integrity event log

- `integrity_event`, bounded to 2,000 rows and to retention:
  `clock_changed` (with the jump), `timezone_changed`, `reboot`,
  `reset_today`, `history_cleared`, `config_changed` (the keys that moved,
  logged even when the change turns the checks off), `sensor_changed`,
  `charging_started` / `charging_stopped`, `activity_changed`,
  `service_recovered` and `device_attested`. `getIntegrityEvents(from, to)`
  reads it. `clearHistory()` keeps it and logs the clear.

#### Keystore attestation and signing

- `attestDevice(challenge)` generates an EC P-256 key in the Android
  Keystore bound to your server's challenge and returns its certificate
  chain, so a server can check the device, its boot state and the app
  before trusting anything signed with it.
- `getVerificationSnapshot(date, { sign, nonce })` signs the snapshot. The
  exact JSON that was signed travels as `signature.signedPayload`, so a
  server verifies bytes it never has to rebuild. `payloadSha256` fits Play
  Integrity's `requestHash`.
- Once a key exists, every upload to `remoteSyncUrl` carries a
  `Step-Tracker-Signature` header over the exact body bytes.

#### Activity Recognition, optional

- `fraudDetection.activityRecognition` tags steps with Google's Activity
  Recognition transitions when the host app adds
  `play-services-location`. The package declares it compile-only, probes
  for it before touching it, and ships consumer ProGuard rules so an app
  without it builds and runs unchanged. No new permission; no location.

#### Health Connect late writes

- `StepSource.lateWrittenSteps`: steps from records last modified more
  than a day after they ended. Evidence for a server, never subtracted.

#### Storage

- **Room schema 5**, with `MIGRATION_4_5` creating `step_minute`,
  `integrity_day` and `integrity_event`. Nothing existing is touched, and
  the new tables start empty. Instrumented tests migrate version 2 and
  version 4 databases with real rows.

### Changed

- `getVerificationSnapshot()` takes an optional second argument and always
  carries `suspectSteps` and an `integrity` block. Both are `0` and empty,
  apart from the device hints, with the checks off.
- `initialize()` now tells a running service when it changed config, so
  receivers and schedules follow without waiting for a restart. It only
  does so on a real change, not on every launch.

### Tests

- 36 new JVM tests: the detector against synthetic days, minute
  attribution, config round-trip and clamping, the payload with integrity
  data and exclusion, and the emulator heuristic.
- 8 new instrumented tests, including one that runs the whole layer through
  the real core, database and Keystore and verifies a signed snapshot
  against the attested key.
- 12 new Jest tests for validation, the new methods and the event.

## [1.4.0] - 2026-09-18

The release for apps that pay for steps. Nothing here changes what a
consumer who touches no new config sees: the same resolved numbers, the same
events, the same remote payload. Everything is opt-in or additive.

### Added

#### Health Connect recording method per source

- `StepSource` now splits each origin's `steps` by Health Connect's
  `recordingMethod`, which the writing app stamps on every record:
  `manualSteps` (typed in by the user, `RECORDING_METHOD_MANUAL_ENTRY`),
  `unknownMethodSteps`, and the full `recordingMethods` split
  `{ active, automatic, manual, unknown }`. `steps` is still the full total.
  A hand-entered 20,000 was previously indistinguishable from a watch's
  count, which is the single easiest way to fake steps through a third-party
  app. Windows over 35 days are answered through the aggregate API, which
  carries no per-record metadata, so on those days the new fields are `-1` /
  `null` — the same limitation `stepsBeforeCoverage` has there. Every
  single-day read is exact.
- `healthConnectIgnoreManualEntries` config (default `false`). On, every
  external source competes on `steps - manualSteps` under every policy and
  even when pinned, so a typed-in number can never become the day's number;
  a source with nothing left once its manual entries are out has no count to
  offer and the phone answers. A manual entry's share of the pre-coverage
  steps is taken out too, so a hand-entered morning cannot survive as "steps
  from before install". Distance and calories for a reduced source are
  re-derived from the steps that remain. Turning the flag on or off clears
  the day's continuity baseline, so a baseline taken from a typed-in total
  does not survive until midnight.
- `ResolvedStepSource.manualStepsExcluded`: how much was taken out of the
  source that was evaluated. `externalSteps + manualStepsExcluded` is what
  Health Connect's own screen shows for it, so a UI can explain the
  difference. `0` whenever the flag is off.
- The records are still read — `READ_STEPS` covers them, there is no separate
  permission — and still listed per source; only the resolved number changes.
  [PLAY_STORE_COMPLIANCE.md](docs/PLAY_STORE_COMPLIANCE.md#on-manual-entries)
  says so for the health declaration.

#### Wearable trust under `auto` is opt-in strict

- `wearableTrust` config, `'metadata'` (default, unchanged behaviour) or
  `'catalog'`. Under `auto`, a candidate is trusted for its whole margin over
  the phone when it is a wearable — and by default "is a wearable" comes
  from the `Device.type` the writing app stamped on its records, which any
  app can set to `TYPE_WATCH`. That is fine for display and wrong for an app
  paying per step. Under `'catalog'` only a package the built-in catalog
  knows as a wearable's companion app, or one on the new `wearableAllowlist`
  config, earns that trust; an unlisted package that stamps a wearable type
  keeps `kind: 'watch'` for display and is bound by the coverage rule like a
  phone-side app. Pins, and the `wearable` / `health_connect` policies, are
  unaffected.
- `StepSource.trustedWearable` says which rule applied to each source.
  `isWearable` keeps describing the display classification.
- Changing `wearableTrust` or `wearableAllowlist` clears the day's
  continuity baseline, like a policy change.

#### Gap recovery is auditable and can leave closed days alone

- `recoveredSteps` on `DayRecord` and `StepSnapshot`: of this device's count
  for the day, how many steps gap recovery credited in one go — today's
  share of an overnight kill, a reboot's since-boot steps, an install's
  since-boot claim — rather than observing sample by sample. An
  apportionment is an estimate, and a server judging a day wants it
  separately. Stored as `daily_summary.recoveredSteps`, kept in the engine's
  atomic counter state so it cannot drift from the total, grown by exactly
  what a backfill adds to a past day, and `0` for a day counted live.
- **Room schema 3**, with a real `Migration(2, 3)` that adds the column
  with a default of `0` — the only honest value for a day whose split was
  never recorded. No destructive fallback: users have 35 days of history in
  that table. An instrumented `MigrationTestHelper` test builds version 2
  from the exported schema, migrates real rows and checks every one is
  still there.
- `historyBackfilled` event, `{ date, addedSteps, totalSteps, reason: 'gap'
  | 'reboot' }`, fired once per affected past day after the repository
  write commits. Until now `StepRepository.addToDay()` changed a previous
  day's stored total with no signal to JS; an app that had already paid for
  that day had no way to know its number moved. `dayChanged` is unchanged.
- `gapRecovery: 'today_capped'` and `gapRecoveryMaxSteps` (default 20,000):
  like `'today'`, but a recovery credits at most the cap to the active day
  and drops the rest, so a counter glitch after a week-long kill cannot
  mint 100,000 steps on one day. Closed days never change under it. The
  `GapRecovery` documentation now recommends `'today_capped'` or `'drop'`
  for apps where a settled day must never change after the fact.
- The policy application moved out of the engine into
  `StepGapSplitter.apply()`, pure and JVM-tested for all four values; the
  engine instrumented tests cover `today_capped`, the recovered share
  through a rollover, a reset and a re-seed, and the backfill reason.

#### One verification snapshot for server-side ingest

- `getVerificationSnapshot(date)`: everything a server needs to judge a day,
  with nothing resolved for it — this phone's own `deviceSteps` and
  `recoveredSteps`, the `sensor`, `coverageStartAt`, every Health Connect
  origin unresolved and `self` included (each with `manualSteps`,
  `recordingMethods` and `trustedWearable`), what the policy `resolved` for
  comparison, the device `capabilities`, the service's recovery `health`,
  and a `clock` block that puts the wall clock next to an
  `elapsedRealtime`-derived boot id so a server can spot clock edits. Apps
  that verify server-side were stitching this together from four calls.
  The JS wrapper rejects a malformed date with `E_INVALID_CONFIG` before
  touching native, like the range reads. [API.md](docs/API.md#getverificationsnapshotdate-string-options-promiseverificationsnapshot)
  has a worked example of posting it and a rule set for the other end.

#### Remote sync: idempotent, and optionally richer

- Every upload to `remoteSyncUrl` carries an `Idempotency-Key` header — a
  SHA-256 digest of the package name and each record's date and step count,
  sorted by date — so a batch WorkManager retried, or one `syncNow()` queued
  alongside the periodic job, is recognisable server-side as the same
  content. A day whose count has since grown produces a new key.
- `remoteSyncPayload` config, `'totals'` (default; the 1.3 shape byte for
  byte) or `'full'`, which adds per record this device's `deviceSteps` and
  `recoveredSteps`, the `stepSource` the policy resolved to, and the
  unresolved Health Connect `sources` for the day, read at upload time and
  `[]` when reads are not permitted.
- The body and the key moved into `RemotePayload`, pure and JVM-tested: same
  records → same key, one step changed → different key, and the default body
  has exactly the four fields it had in 1.3. A day whose Health Connect read
  failed uploads as this device's own with no origins, never with an empty
  `stepSource`; and the per-day reads for `'full'` are bounded as a whole,
  so a hanging provider cannot outlast the worker.

#### Motion signature windows (opt-in)

- `motionSampling: { enabled, windowSeconds?: 10, intervalMinutes?: 5 }`
  config, default disabled. While tracking is running and steps have accrued
  since the last window, the service samples the accelerometer for one window
  and stores **features only — never raw traces**: `dominantFrequencyHz`,
  `variance`, `zeroCrossingRate`, `peakRatio`, `stepsDuringWindow`,
  `startedAt`. Enough for a server to tell a 1.8 Hz walk from a 4 Hz shake;
  not enough to reconstruct anything. The last `motionWindowRetention`
  (default 288, a day at five-minute intervals) are kept in a new
  `motion_window` table (Room schema 4, additive migration).
- `getMotionWindows(startDate, endDate)` and the `motionWindow` event.
- Sampling stops while paused, is skipped while the app is in the background
  without the battery exemption, listens in on the pedometer's own samples on
  an accelerometer-only phone rather than registering twice, and on a
  non-wake-up accelerometer holds a timed partial wake lock for the window
  only when `accelerometerWakeLock` allows — the existing wake-lock policy.
- Seven JVM tests feed synthetic walking and shaking traces and assert the
  features separate them on frequency, variance, crossing rate and purity,
  at 20 Hz and 50 Hz alike, and that a still phone reports no frequency.

### Project hygiene

- The published tarball no longer carries `android/.kotlin/`. The Kotlin
  daemon writes crash logs under `android/.kotlin/errors/` during a local
  build, and `*.log` in `.npmignore` does not apply inside a directory that
  `package.json#files` lists, so a stray log shipped with the package.
  `!android/.kotlin` is now in `files`.
- `devDependencies.react-native`, `example/package.json` and the standalone
  Gradle pin in `android/settings.gradle` all say `0.77.0`, the floor
  `peerDependencies` has claimed since 1.1.0. Nothing about the floor moved:
  Room 2.7 needs Kotlin 2.0+, React Native 0.77 is the first release on
  Kotlin 2.0.21, and 0.76 is still on 1.9.24. The package was merely being
  developed and CI-tested against a version it does not claim to support.

## [1.3.0] - 2026-09-12

The release for phones that kill services and users who also wear a watch:
steps counted while the process was dead are recovered instead of dropped, a
Health Connect number keeps moving with the phone's own sensor instead of
freezing between syncs, and the package brings itself back on OEM skins that
ignore `START_STICKY`.

### Added

#### Live continuity between Health Connect and the phone's sensor

- Under `stepSource: 'auto'`, a Health Connect source that is ahead of the
  phone no longer freezes the displayed number at its last upload. Its *lead*
  over the phone becomes the day's baseline and the phone's own sensor keeps
  counting on top: 6,000 from Health Connect becomes 6,001, 6,005, 6,010 as
  the user walks. The next read raises the baseline only when the other app
  has genuinely seen more than the phone, so nothing is counted twice, and
  the baseline never shrinks within a day, so the shown number is monotonic.
  See [USAGE_MODES.md § C](docs/USAGE_MODES.md#mode-c-both-recommended).
- `ResolvedStepSource.merged` and `baselineSteps` report when a number is a
  baseline plus live delta, and by how much.
- The baseline is persisted, so it survives the source cache expiring and
  the process dying; it is cleared at midnight, on `resetToday()`, on a
  policy or pin change and on a revoke.
- The sensor path asks for a fresh Health Connect read of today's sources
  when the cache has expired (throttled to once a minute), so a watch that
  syncs mid-walk reaches the notification and `stepsChanged` without the app
  being opened — given `READ_HEALTH_DATA_IN_BACKGROUND`.
- `'wearable'` and `'health_connect'` are unchanged: they promise the other
  app's exact number.

#### Gap recovery

- Steps the hardware counted while the service was dead are now **claimed**
  after any blank-anchor event — the midnight rollover, `resetToday()`, a
  wall-clock correction, an OEM kill spanning any of them — rather than
  dropped. Inside one day they go to today; across midnight they are spread
  between the days in proportion to time. The rollover now preserves the
  time of the last reading so the split has something to go on.
- `gapRecovery` config: `'split'` (default), `'today'`, `'drop'`. `'drop'`
  restores the pre-1.3 behaviour for apps where an over-credit is worse than
  a loss.
- A proven reboot on a previous day spreads the since-boot steps the same
  way instead of dropping them. A fresh install that has never seen a
  reading still claims since-boot steps only when the boot was today, and
  never invents history.
- Backfilled shares for past days go through a new
  `StepRepository.addToDay()` and are re-queued for sync.

#### OEM and low-end phone handling

- **Foreground restart.** When the app comes to the foreground — or calls
  `initialize()` or `getTrackingHealth()` — and the persisted state says
  tracking is on but no service is alive, the service is started. A
  foregrounded app may always start its own foreground service, so this
  works on every OEM with no exemption.
- **`WatchdogWorker`**, every 15 minutes while tracking, restarts a killed
  service. On Android 12+ this needs the battery-optimisation exemption,
  which is why the OEM guidance asks for it. `watchdogEnabled` config.
- **Heartbeat.** The service stamps a heartbeat every 60 s from its sensor
  thread, so `heartbeatAgeMs` says how long ago it was last known alive even
  when the user is still.
- `getTrackingHealth()`: `serviceAlive`, `looksDead`, `heartbeatAgeMs`,
  `recoveryCount`, `lastRecoveryReason` (`sticky` / `boot` / `watchdog` /
  `foreground` / `initialize`), `aggressiveOem`, `batteryOptimizationEnabled`.
- `getBackgroundRestrictionStatus()`: `aggressiveOem`,
  `batteryOptimizationEnabled`, `autoStartSettingsAvailable`,
  `backgroundStartNeedsExemption`.
- `requestBackgroundPermissions()`: the battery exemption then the OEM
  autostart screen, one per call, returning which was shown.
- `openManufacturerAutoStartSettings()` now covers Xiaomi/Redmi/POCO
  (autostart and power keeper), OPPO/realme/OnePlus, vivo/iQOO, Huawei/Honor,
  Tecno/Infinix/itel, Samsung, ASUS, Meizu, Nokia/HMD, Letv and Lenovo, with
  several component names per skin, and tries the direct start even when
  resolution fails.
- `trackingStateChanged` reasons `restored_sticky`, `restored_boot`,
  `restored_watchdog`, `restored_foreground`, `restored_initialize`.
- [docs/OEM_BATTERY.md](docs/OEM_BATTERY.md) with per-manufacturer
  instructions to show the user.

#### Accelerometer fallback for phones with no step sensor

- `AccelerometerStepDetector`, a software pedometer used only when the device
  exposes neither `TYPE_STEP_COUNTER` nor `TYPE_STEP_DETECTOR`: magnitude,
  gravity removal, jitter smoothing, hysteresis peak detection, cadence
  gating (250 ms – 1.2 s) and a four-step warm-up, all time-based so the
  delivery rate does not matter. Sampled at 25 Hz with one-second batching,
  preferring the wake-up variant of the sensor and holding a partial wake
  lock otherwise. Config: `accelerometerFallback` (default true),
  `accelerometerWakeLock` (default true), `accelerometerThreshold` (0.9 m/s²).
- `SensorSource` gains `'accelerometer'`. `getDeviceCapabilities()` gains
  `hasAccelerometer`, `hasWakeUpAccelerometer` and `bestSensor`, and
  `supported` now honours the fallback flag.
- Eighteen JVM tests against synthetic gait in two shapes — sinusoids and
  impulse-shaped heel strikes with a rebound: walks at 1.2–2 Hz, a shuffle at
  0.9 Hz, a run at 2.8 Hz, 20 / 25 / 50 Hz sampling, a still phone with heavy
  sensor noise, a car's 3–12 Hz vibration and a bus rocking at 0.5–0.7 Hz.

#### Health Connect's own on-device steps

- Health Connect on Android 14 with SDK extension 20+ records the phone's
  steps itself under the `android` origin, or under a per-device, per-app
  `com.android.healthconnect.phone.<hash>` synthetic package after the June
  2026 provider update. Both are now recognised: `kind: 'phone'`, named
  "This phone (Android)", flagged `isPlatform: true` on `StepSource`, and
  never treated as a wearable regardless of the `Device` stamp. Previously
  they surfaced as `unknown`.

#### OEM screen discovery

- When none of the hard-coded autostart components resolves,
  `openManufacturerAutoStartSettings()` scans the OEM manager packages
  present on the device for an exported activity named like an autostart or
  battery screen, so firmware nobody has catalogued still lands on the right
  area instead of app info. `getBackgroundRestrictionStatus().autoStartTarget`
  reports the `package/class` it will open.

#### Runaway and stuck counts

- **Sensor jitter.** A reading a step or two below the previous one, with no
  restart behind it, was treated as a restart: the anchor moved down and the
  next sample added the dip back, so a day of HAL wobble crept the total
  upward. Backwards moves of up to three steps are now ignored.
- **Phone-side sources under `auto` are bound by coverage.** A wearable (or
  a pinned source) is trusted for its whole margin; a phone-side origin —
  Samsung Health, the platform's own count, an aggregator — may only supply
  the steps from before this device started counting today, and on a past
  day only fills a day this device has nothing for. An aggregator that sums
  two origins can no longer double the display, and an algorithm that counts
  5% high can no longer creep the total up sync after sync. New
  `StepSource.stepsBeforeCoverage` and `StepStateStore.coverageStartAt`.
- **Transient sensor failures are retried.** A registration that failed while
  the sensor service was not ready marked the tracker `unsupported`, which no
  recovery path would touch until the user pressed start again. The service
  now stays up and retries at 2, 5, 15 and 30 s, then every minute, emitting
  `E_SENSOR_UNAVAILABLE` meanwhile; only a device with no sensor at all is
  marked unsupported.
- **Health Connect reads are bounded** at four seconds, so a busy provider
  cannot hang `getTodaySteps()`; the phone's count answers and the read is
  retried next time. Granted permissions are cached for five seconds between
  explicit status checks.
- `resetToday()`, `clearHistory()` and `pruneHistory()` run on the serialised
  write lane, so a commit queued just before a reset cannot land after it and
  resurrect the old total.
- Every snapshot handed to JS carries `stepSource`. `initialize()`,
  `startTracking()`, `pauseTracking()`, `resumeTracking()` and
  `stopTracking()` returned one without it, so `snapshot.stepSource.…`
  threw until the first read.
- A continuity baseline taken earlier in the day still applies when Health
  Connect can no longer be read — a grant revoked from Health Connect's own
  settings, a provider mid-update — so `getTodaySteps()` and the notification
  keep agreeing. An explicit revoke through the package still clears it.
- The `eventThrottleMs` window no longer drops the last `stepsChanged` of a
  burst: a trailing emit fires when the window closes.
- Detector-only and accelerometer devices record where the day's coverage
  began on their first sample too, so an afternoon install on such a phone
  takes the morning from a phone-side source; and on those sensors a
  phone-side source is trusted for its whole margin, since steps taken while
  the process was dead are gone.
- Pausing releases the accelerometer and its wake lock; a changed
  `accelerometerThreshold` applies at the next step, not the next start.
- Persisted state carries a version; a continuity baseline written before
  the coverage rule is dropped on upgrade instead of surviving until
  midnight.

#### Security

- `remoteSyncUrl` must be `https://`: rejected at `initialize()` with
  `E_INVALID_CONFIG` and refused by the upload worker. `remoteSyncAllowHttp`
  opts a development server in.
- `HealthPrivacyPolicyActivity` — exported, reachable from the Health Connect
  UI — opens only `http(s)` URLs.
- [SECURITY.md](SECURITY.md): threat model, what is and is not encrypted,
  exported components and their guards, and what a rewards app must verify
  server-side.

#### Project hygiene

- Jest suite for the JS layer (39 tests) against a scripted native module:
  config validation, the `enableHealthConnect()` and
  `requestBackgroundPermissions()` ladders, events, error normalisation.
- ESLint (typescript-eslint, zero warnings), Prettier, `.editorconfig`.
- GitHub Actions: typecheck, lint, format, Jest, build and a pack-content
  check; Kotlin compile, JVM tests and Android lint (must be error-free);
  instrumented engine tests on an emulator on push. Dependabot for npm,
  Gradle and Actions.
- [CONTRIBUTING.md](CONTRIBUTING.md) with the invariants that are not
  negotiable.
- `package.json`: `engines`, `sideEffects: false`, `lint` / `test` /
  `format` scripts; tests and mocks excluded from the published package.

#### Health Connect permissions scoped to config

- `healthConnectReadEnabled` config (default true). With it off the `READ_*`
  permissions are never requested and every policy behaves like `'device'`.
- With `healthConnectWriteEnabled: false` the `WRITE_*` permissions are no
  longer requested either. Previously a display-only app still put six
  permissions on the sheet and had to justify all six to Play.
- `HealthConnectStatus.granted` now means "everything this config needs";
  `readRequired` / `writeRequired` say what that is. `canRead` / `canWrite`
  are unchanged.
- The sync worker is only scheduled when writes are enabled.

#### Docs

- [USAGE_MODES.md](docs/USAGE_MODES.md): native sensor only, Health Connect
  only, and both — config, manifest trims, permissions and Play forms for
  each, side by side.
- [PERMISSIONS.md](docs/PERMISSIONS.md): every permission, the order to ask,
  the denial matrix.
- [PLAY_STORE_COMPLIANCE.md](docs/PLAY_STORE_COMPLIANCE.md) reorganised per
  mode, with accurate guidance on `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`.

### Changed

- Goals now follow the displayed number rather than the phone's raw count.
  Under `'auto'` the displayed number is monotonic for the day and
  `GoalTracker` fires once per period regardless, so the double-fire the old
  rule guarded against cannot happen.
- Long Health Connect windows (over 35 days — yearly stats) are read through
  the aggregate API per origin instead of raw records. A raw read is capped
  at 50,000 records, which a watch writing one record a minute fills in
  about five weeks; past that the old path silently truncated the year.
- Every write to the day tables now runs on one single-threaded dispatcher in
  submission order. A rollover and a backfill for the same day arriving in
  one sample could previously race.
- `initialize()` sends only the keys the caller passed. Spreading the JS
  defaults sent `height: 170` on every `initialize({ dailyGoal })` and reset
  a returning user's stride.
- Stride is derived on the native side from stored height and sex. JS
  passes an explicit `strideLength` through, sends `0` when height or sex
  changes so derivation resumes, and otherwise leaves the key alone.
  `updateConfig({ sex })` no longer needs a `getConfig()` round trip.
  `estimateStride(height, sex)` is exported for UIs that want the number.
- The notification's throttle now schedules a trailing redraw, so the shade
  never sits on the count from one step ago after the user stops walking.
- `initialize()` no longer re-sends `ACTION_START` to a service that is
  demonstrably alive.

### Fixed

- `useHealthConnect` computed its source window with `toISOString()`, which
  is UTC: at 02:00 IST the "today" key was yesterday's and today's sources
  were excluded from the list.
- `openManufacturerAutoStartSettings()` always fell back to the app-info page
  on Android 11+, because the OEM manager packages were not declared in
  `<queries>` and so never resolved.
- Steps between the last sample before midnight and the first after it were
  dropped on every rollover.
- Steps between the last sample and a wall-clock correction larger than 60 s
  were dropped, even though the counter had not restarted.

### Tests

- 41 new JVM tests: `StepGapSplitterTest` (6), `StepContinuityTest` (8) —
  covering the 6,000 → 6,001 → 6,005 → 6,010 scenario, "next sync agrees, no
  double count", "phone on a desk raises the baseline" and "never sums" —
  `AccelerometerStepDetectorTest` (18), and platform-origin classification
  in `StepSourceResolverTest`.
- Instrumented engine tests grown from 11 to 24, now deterministic in wall
  clock; new cases for the overnight kill, the `drop` and `today` policies,
  fresh installs on an old boot, and sensor jitter.
- JVM tests: 56 in total, including the coverage rule for phone-side sources
  and the platform origin.

## [1.2.0] - 2026-09-09

Health Connect goes from "can read and write" to a complete integration —
provider availability, the full permission lifecycle, and the privacy-policy
screen Play requires — and step counts can now come from a paired watch.

### Added

#### Watch and multi-source step tracking

- **`stepSource` config** decides how the phone's sensor and the step data other
  apps publish to Health Connect are reconciled: `'auto'` (default, whichever
  counted more that day), `'device'`, `'wearable'`, `'health_connect'`. See
  [Step sources](docs/API.md#step-sources-watches-and-other-apps).
- **Sources are never summed.** A watch and a phone record the same walk
  independently, so adding them roughly doubles the count. Every policy selects
  exactly one origin per day.
- `getStepSources(startDate, endDate)` lists every app publishing steps, with
  per-source totals and whether it counted on the body. `hasWearable` says
  whether any non-self wearable contributed.
- `getCurrentStepSource()` reports which source is answering for today, plus
  `deviceSteps` and `externalSteps` so a UI can offer the switch without a
  second call.
- `setPreferredStepSource(packageName | null)` pins one origin as the source of
  truth. Stored outside config, so a user's choice survives an `initialize()`
  that does not mention it.
- `getInstalledCompanionApps()` reports wearable companion apps found on the
  phone — useful during onboarding, before Health Connect holds any data.
- Wearable classification reads the `Device` type the writing app stamped on its
  records, with a package-name catalog covering the ~25 companion apps that omit
  it (Wear OS, Samsung Health, Fitbit, Garmin, Huawei, Honor, Mi Fitness, Zepp,
  Amazfit, OPPO, OnePlus, Oura, WHOOP, Polar, Suunto, Withings, COROS and
  others). Unrecognised apps still work as sources, typed `unknown`.
- `stepSourceChanged` event, fired when the app answering for the user's steps
  flips — a watch coming into range mid-morning, or a pin being changed.

#### Health Connect

- `availability` now distinguishes `'available'`, `'update_required'`,
  `'not_installed'` and `'not_supported'`. The previous single `available: false`
  collapsed "one tap from working" with "will never work".
- `enableHealthConnect(options?)` runs the whole flow — install or update the
  provider, otherwise request, otherwise fall back to settings — behind one call.
- `installHealthConnect()` opens the Play Store listing with the onboarding
  referrer, so Health Connect runs setup straight after installing.
- `revokeHealthConnectPermissions()` drops every grant and resets the refusal
  counter.
- **Two-refusal detection.** Health Connect stops showing its permission sheet
  after two refusals, and a third request then resolves normally with nothing
  visible on screen — indistinguishable from an instant denial. `denialCount`
  and `shouldOpenSettings` tell the two apart so the user can be routed to
  Health Connect's own settings instead of a dialog that will never appear.
- Granular status: `canRead` and `canWrite` are reported separately, alongside
  `missingPermissions`, `backgroundReadGranted` and `historyReadGranted`.
- Optional permissions, requested only when opted into via
  `healthConnectBackgroundRead` / `healthConnectHistoryRead` or the
  `requestHealthConnectPermissions(options)` argument. Health Connect shows one
  sheet for the whole set, so asking for a permission the app does not need risks
  the ones it does.
- `healthConnectStatusChanged` event, fired after a request or revoke and on
  every foreground where the status moved — which is how an app notices the user
  granting or revoking from outside it.
- **`HealthPrivacyPolicyActivity` and both of its intent filters now ship with
  the library.** Health Connect requires every app requesting health permissions
  to answer "why do you want this?", and a missing rationale screen is the most
  common Play rejection for health apps. Set `privacyPolicyUrl` in
  `initialize()`; overriding the activity with your own is documented in
  [INSTALLATION.md](docs/INSTALLATION.md#health-connect-rationale-screen).
- `healthConnectWriteEnabled` config, for apps that want to display another
  source's data without adding a second copy of their own.
- `useHealthConnect()` hook wrapping the status, the source list and every
  action a settings screen needs.
- Fourteen JVM unit tests covering source resolution, chiefly that a phone and a
  watch are never added together. Run with `./gradlew test` — no device needed.

### Changed

- `getTodaySteps`, `getStepsForDate`, `getYesterdaySteps`, `getStatsForRange`,
  the weekly/monthly/yearly stats, the `stepsChanged` event and the foreground
  notification all report the resolved step count and carry a `stepSource`
  object naming where it came from. With no Health Connect read grant this is
  exactly the previous behaviour, so nothing changes for an app that does not
  use Health Connect.
- `syncWithHealthConnect()` skips days a wearable already owns rather than
  writing them, and reports them in the new `skippedRecords` field. Writing this
  phone's parallel count of the same walk would leave every other app reading
  Health Connect with both copies of it.
- Health Connect sync now requires only the *write* grants. Previously a user
  who allowed writing but refused reading got no mirror at all, even though every
  call the sync makes was permitted.
- Raw record reads are paged. Health Connect caps a response at 5000 records and
  returns a continuation token; ignoring it truncated busy days, and some watches
  write one record per minute.
- `getHistory()` deliberately still returns this device's stored rows verbatim,
  because its `synced` / `syncedRemote` flags describe local records.
- Goals stay keyed off this device's own count. A wearable's total arrives in
  jumps whenever its companion app syncs and can move backwards between them, so
  driving `goalReached` off it would fire twice for one day.
- `package.json` gained `repository`, `homepage` and `bugs`. Without
  `repository`, npm cannot resolve the README's relative links to `docs/`, so
  they were dead on npmjs.com.

### Fixed

- The rationale intent filter documented for host apps used the wrong action and
  category strings in the library's own manifest during development; the shipped
  entries use `androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE` and
  `android.intent.category.HEALTH_PERMISSIONS`.

### New error codes

`E_HEALTH_CONNECT_NOT_INSTALLED` and `E_HEALTH_CONNECT_UPDATE_REQUIRED`, both
answered by `installHealthConnect()`.

## [1.1.0] - 2026-09-08

### Changed

- **Room annotation processing moved from KSP to kapt.** A KSP plugin version has
  to match the Kotlin plugin version exactly, and a library cannot know which
  Kotlin its host app will bring — pinning one broke every app on a different
  Kotlin, and the KSP suffix cannot be derived from the Kotlin version. kapt
  ships inside the Kotlin Gradle plugin, so it matches the host automatically.
  There is no longer a `kspVersion` to set.
- Default Kotlin raised to 2.0.21, Room to 2.7.2. Room 2.6.1's bundled
  `kotlinx-metadata` rejects anything above Kotlin 2.0, and Room 2.7 itself needs
  Kotlin 2.0+.
- **Breaking:** `react-native` peer dependency raised from `>=0.74.0` to
  `>=0.77.0`, following from the Kotlin 2.0 floor above. On react-native
  0.74–0.76 the package still works if you pin `kotlinVersion = "1.9.24"` and
  `roomVersion = "2.6.1"`.

## [1.0.0] - 2026-09-08

Initial release.

- Hardware step counting via `TYPE_STEP_COUNTER`, falling back to
  `TYPE_STEP_DETECTOR`, with anchor-based reconciliation that survives reboots,
  OEM counter resets, process death and timezone changes in either direction.
- Foreground service (`health` type, `START_STICKY`) that keeps counting with the
  app closed, the screen locked or the process killed.
- Room storage — `step_history` and `daily_summary` — with configurable
  retention.
- Boot recovery via `BootReceiver`.
- Health Connect read, write and idempotent sync, with stable `clientRecordId`s
  so re-syncing a day replaces rather than duplicates.
- Daily, weekly and monthly goals with progress events.
- Optional remote sync to an HTTPS endpoint, queued through WorkManager.
- Battery-optimisation and manufacturer autostart helpers.
- Turbo Module with an old-architecture shim, and full TypeScript types.
- `useStepTracker` and `useStepStats` hooks.

[2.5.0]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v2.5.0
[2.4.0]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v2.4.0
[2.3.7]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v2.3.7
[2.3.6]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v2.3.6
[2.3.5]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v2.3.5
[2.3.4]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v2.3.4
[2.3.3]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v2.3.3
[2.3.2]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v2.3.2
[2.3.1]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v2.3.1
[2.3.0]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v2.3.0
[2.2.1]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v2.2.1
[2.2.0]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v2.2.0
[2.1.1]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v2.1.1
[2.1.0]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v2.1.0
[2.0.1]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v2.0.1
[2.0.0]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v2.0.0
[1.5.0]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v1.5.0
[1.4.0]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v1.4.0
[1.3.0]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v1.3.0
[1.2.0]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v1.2.0
[1.1.0]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v1.1.0
[1.0.0]: https://github.com/SachinDeveloper-React/react-native-step-tracker-pro/releases/tag/v1.0.0
