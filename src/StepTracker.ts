import { NativeEventEmitter, NativeModules, Platform } from 'react-native';
import NativeStepTrackerPro from './NativeStepTrackerPro';
import type { Spec } from './NativeStepTrackerPro';
import { DEFAULT_CONFIG, MODULE_NAME, STRIDE_COEFFICIENT } from './constants';
import { StepTrackerError, toStepTrackerError } from './errors';
import type {
  AnyHealthConnectRecord,
  BackgroundRestrictionStatus,
  CompanionApp,
  CurrentStepSource,
  DayRecord,
  DeviceAttestation,
  DeviceCapabilities,
  EventSubscription,
  HealthConnectChanges,
  HealthConnectDeleteResult,
  HealthConnectRecord,
  HealthConnectRecordList,
  HealthConnectRecordOptions,
  HealthConnectRecordType,
  HealthConnectStatus,
  HealthConnectVitals,
  HealthConnectVitalsOptions,
  HealthConnectVitalType,
  IntegrityEvent,
  IntegrityReport,
  IntegrityToken,
  IntegrityTokenOptions,
  MotionWindow,
  PermissionStatus,
  RangeOptions,
  RangeStats,
  RequestHealthConnectOptions,
  ResolvedStepSource,
  ServerSteps,
  SnapshotSignature,
  StepMinute,
  StepSnapshot,
  StepSourceList,
  StepTrackerConfig,
  StepTrackerEvent,
  StepTrackerEventMap,
  SyncEvent,
  SyncStatus,
  TrackingHealth,
  TrackingState,
  VerificationSnapshot,
  VerificationSnapshotOptions,
  VerificationSnapshotPart,
} from './types';

const LINKING_ERROR =
  `The native module '${MODULE_NAME}' could not be found.\n` +
  '- Rebuild the app after installing (npx react-native run-android, or pod install and run-ios)\n' +
  '- Make sure autolinking picked up the package\n' +
  '- On iOS, also install react-native-step-tracker-pro-ios, which registers the native module.';

/**
 * The registered native module, or null. Android registers it from this
 * package; iOS only when the companion package `react-native-step-tracker-pro-ios`
 * is installed, which registers a TurboModule under the same name.
 */
function nativeModuleOrNull(): Spec | null {
  return (NativeStepTrackerPro ??
    (NativeModules as Record<string, unknown>)[MODULE_NAME] ??
    null) as Spec | null;
}

function getNativeModule(): Spec {
  const mod = nativeModuleOrNull();
  if (mod) return mod;
  // Android ships the module itself, so a missing one there is a linking
  // problem. Anywhere else nothing registered it: the platform is not
  // supported by what is installed.
  if (Platform.OS === 'android') throw new StepTrackerError('E_UNKNOWN', LINKING_ERROR);
  throw new StepTrackerError(
    'E_UNSUPPORTED_PLATFORM',
    Platform.OS === 'ios'
      ? 'react-native-step-tracker-pro needs react-native-step-tracker-pro-ios on iOS ' +
          '(install it, run pod install and rebuild).'
      : `react-native-step-tracker-pro does not support ${Platform.OS}.`
  );
}

/**
 * Whether a native step tracker is registered on this platform: always on
 * Android once linked, and on iOS once `react-native-step-tracker-pro-ios`
 * is installed. Call this before anything else.
 */
export function isSupported(): boolean {
  return nativeModuleOrNull() != null;
}

let emitter: NativeEventEmitter | null = null;
function getEmitter(): NativeEventEmitter {
  if (!emitter) {
    emitter = new NativeEventEmitter(
      (NativeModules as Record<string, never>)[MODULE_NAME] ?? undefined
    );
  }
  return emitter;
}

const EVENT_PREFIX = 'StepTrackerPro:';

/**
 * The codegen-typed emitter behind each event. On the new architecture the
 * native module exposes these as functions that subscribe and return a
 * subscription; on the old one they do not exist and the event arrives
 * through `NativeEventEmitter` under `StepTrackerPro:<event>` instead.
 */
const TYPED_EMITTERS: Record<StepTrackerEvent, string> = {
  stepsChanged: 'onStepsChanged',
  goalReached: 'onGoalReached',
  goalProgressChanged: 'onGoalProgressChanged',
  trackingStateChanged: 'onTrackingStateChanged',
  dayChanged: 'onDayChanged',
  historyBackfilled: 'onHistoryBackfilled',
  motionWindow: 'onMotionWindow',
  suspiciousActivity: 'onSuspiciousActivity',
  syncCompleted: 'onSyncCompleted',
  syncAuthFailed: 'onSyncAuthFailed',
  stepSourceChanged: 'onStepSourceChanged',
  healthConnectStatusChanged: 'onHealthConnectStatusChanged',
  error: 'onError',
};

type Subscription = { remove(): void };

/**
 * Every subscription made through `addListener`, so `removeAllListeners`
 * can remove exactly those - typed emitters have no "remove everything"
 * of their own.
 */
const subscriptions = new Map<StepTrackerEvent, Set<Subscription>>();

function subscribe(
  event: StepTrackerEvent,
  listener: (payload: never) => void
): EventSubscription {
  const mod = nativeModuleOrNull() as unknown as Record<string, unknown> | null;
  const typed = mod?.[TYPED_EMITTERS[event]];
  const inner: Subscription =
    typeof typed === 'function'
      ? (typed as (handler: (value: never) => void) => Subscription).call(mod, listener)
      : getEmitter().addListener(
          `${EVENT_PREFIX}${event}`,
          listener as (payload: unknown) => void
        );
  let set = subscriptions.get(event);
  if (!set) {
    set = new Set();
    subscriptions.set(event, set);
  }
  const owner = set;
  const entry: Subscription = {
    remove: () => {
      if (owner.delete(entry)) inner.remove();
    },
  };
  owner.add(entry);
  return { remove: () => entry.remove() };
}

let warnedRemoveListener = false;

async function call<T>(fn: () => Promise<T>): Promise<T> {
  try {
    return await fn();
  } catch (error) {
    throw toStepTrackerError(error);
  }
}

/**
 * Decides what to send for `strideLength`. The native side derives stride
 * from its *stored* height and sex whenever the value is 0, so JS never has
 * to guess at values it does not have: an explicit stride is passed through,
 * a change to height or sex sends 0 to switch back to derivation, and a
 * patch touching neither leaves the key alone.
 */
function strideForPatch(config: StepTrackerConfig): number | undefined {
  if (config.strideLength != null) {
    if (!(config.strideLength > 0)) {
      throw new StepTrackerError('E_INVALID_CONFIG', 'strideLength must be > 0');
    }
    return config.strideLength;
  }
  if (config.height != null || config.sex != null) return 0;
  return undefined;
}

/** Stride in metres for a given height and sex, the same formula the native side uses. */
export function estimateStride(
  height: number,
  sex: keyof typeof STRIDE_COEFFICIENT = 'unspecified'
): number {
  return (height * STRIDE_COEFFICIENT[sex]) / 100;
}

const DATE_KEY = /^\d{4}-\d{2}-\d{2}$/;

function assertDate(date: string): void {
  if (!DATE_KEY.test(date)) {
    throw new StepTrackerError('E_INVALID_CONFIG', 'Dates must be yyyy-MM-dd');
  }
}

function assertRange(startDate: string, endDate: string): void {
  if (!DATE_KEY.test(startDate) || !DATE_KEY.test(endDate)) {
    throw new StepTrackerError('E_INVALID_CONFIG', 'Dates must be yyyy-MM-dd');
  }
  if (startDate > endDate) {
    throw new StepTrackerError(
      'E_INVALID_CONFIG',
      `startDate (${startDate}) must be on or before endDate (${endDate})`
    );
  }
}

/** 0 turns a check off; anything else must fall inside the range where it means something. */
function assertThreshold(
  name: string,
  value: number | undefined,
  min: number,
  max = Number.POSITIVE_INFINITY
): void {
  if (value == null) return;
  if (value === 0) return;
  if (!(Number.isInteger(value) && value >= min && value <= max)) {
    const range = Number.isFinite(max) ? `${min}–${max}` : `>= ${min}`;
    throw new StepTrackerError(
      'E_INVALID_CONFIG',
      `fraudDetection.${name} must be 0 (off) or an integer ${range}`
    );
  }
}

function assertFraudDetection(config: StepTrackerConfig): void {
  const fraud = config.fraudDetection;
  if (fraud == null) return;
  if (fraud.mode != null && fraud.mode !== 'flag' && fraud.mode !== 'exclude') {
    throw new StepTrackerError(
      'E_INVALID_CONFIG',
      "fraudDetection.mode must be 'flag' or 'exclude'"
    );
  }
  // The native side clamps as well - config is rebuilt from persisted JSON
  // too - but a value it would silently move is a mistake worth reporting.
  assertThreshold('maxCadenceSpm', fraud.maxCadenceSpm, 100, 400);
  assertThreshold('steadyCadenceMinutes', fraud.steadyCadenceMinutes, 5, 1440);
  assertThreshold('maxContinuousMinutes', fraud.maxContinuousMinutes, 30, 1440);
  assertThreshold('maxDailySteps', fraud.maxDailySteps, 1000);
}

/** Counts and minutes are whole: the native side would cut a fraction off without saying so. */
function assertStepsDueBroadcast(config: StepTrackerConfig): void {
  const due = config.stepsDueBroadcast;
  if (due == null) return;
  if (typeof due !== 'object') {
    throw new StepTrackerError('E_INVALID_CONFIG', 'stepsDueBroadcast must be an object');
  }
  if (due.enabled != null && typeof due.enabled !== 'boolean') {
    throw new StepTrackerError(
      'E_INVALID_CONFIG',
      'stepsDueBroadcast.enabled must be a boolean'
    );
  }
  const atLeast = (name: string, value: number | undefined, min: number): void => {
    if (value == null) return;
    if (!(Number.isInteger(value) && value >= min)) {
      throw new StepTrackerError(
        'E_INVALID_CONFIG',
        `stepsDueBroadcast.${name} must be an integer >= ${min}`
      );
    }
  };
  atLeast('everySteps', due.everySteps, 1);
  atLeast('everyMinutes', due.everyMinutes, 1);
  atLeast('minGapMinutes', due.minGapMinutes, 0);
}

/**
 * A gate threshold the native side would silently move is a mistake worth
 * reporting. Only `stillVariance` is used from 2.9.0; the other four are
 * deprecated, and held to the ranges they always had so that a config
 * written for 2.8 is accepted or refused exactly as it was.
 */
function assertMotionGate(config: StepTrackerConfig): void {
  const gate = config.motionGate;
  if (gate == null) return;
  const range = (
    name: string,
    value: number | undefined,
    min: number,
    max: number
  ): void => {
    if (value == null) return;
    if (!(Number.isFinite(value) && value >= min && value <= max)) {
      throw new StepTrackerError(
        'E_INVALID_CONFIG',
        `motionGate.${name} must be ${min}–${max}`
      );
    }
  };
  if (
    gate.windowSeconds != null &&
    !(
      Number.isInteger(gate.windowSeconds) &&
      gate.windowSeconds >= 1 &&
      gate.windowSeconds <= 15
    )
  ) {
    throw new StepTrackerError(
      'E_INVALID_CONFIG',
      'motionGate.windowSeconds must be an integer 1–15'
    );
  }
  if (
    gate.engageSeconds != null &&
    !(
      Number.isInteger(gate.engageSeconds) &&
      gate.engageSeconds >= 0 &&
      gate.engageSeconds <= 120
    )
  ) {
    throw new StepTrackerError(
      'E_INVALID_CONFIG',
      'motionGate.engageSeconds must be an integer 0–120'
    );
  }
  // A still floor high enough to call a sprint still would end every ride
  // five minutes in.
  range('stillVariance', gate.stillVariance, 0, 1);
  range('minPeakRatio', gate.minPeakRatio, 0, 0.9);
  range('maxZeroCrossingRate', gate.maxZeroCrossingRate, 1, 100);
}

/** UTF-8 byte length without TextEncoder, which older Hermes builds lack. */
function utf8Length(value: string): number {
  return encodeURIComponent(value).replace(/%[0-9A-F]{2}/gi, 'x').length;
}

/** A date, a time and a zone: `Z` or an offset like `+05:30`. */
const ISO_INSTANT =
  /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2}(\.\d+)?)?(Z|[+-]\d{2}:\d{2})$/i;

/**
 * Checks two instants and returns them in UTC, as `toISOString()` writes
 * them. Native parses with `Instant.parse`, which before Android 14 takes
 * only a `Z` time: an offset like `+05:30` failed there as `E_UNKNOWN`. A
 * time with no zone at all names no instant, so it is refused here rather
 * than read in whatever zone the phone is in.
 */
function utcInstantRange(startIso: string, endIso: string): [string, string] {
  const valid = (value: string) =>
    typeof value === 'string' &&
    ISO_INSTANT.test(value) &&
    !Number.isNaN(Date.parse(value));
  if (!valid(startIso) || !valid(endIso)) {
    throw new StepTrackerError(
      'E_INVALID_CONFIG',
      "Instants must be ISO-8601 with a zone, e.g. '2026-09-01T00:00:00Z'"
    );
  }
  if (Date.parse(startIso) >= Date.parse(endIso)) {
    throw new StepTrackerError('E_INVALID_CONFIG', 'startIso must be before endIso');
  }
  return [new Date(startIso).toISOString(), new Date(endIso).toISOString()];
}

/** Rejects a value that is present but not one of `allowed`. */
function assertOneOf(name: string, value: unknown, allowed: readonly string[]): void {
  if (value == null) return;
  if (!allowed.includes(value as string)) {
    throw new StepTrackerError(
      'E_INVALID_CONFIG',
      `${name} must be one of ${allowed.map((v) => `'${v}'`).join(', ')}`
    );
  }
}

/** Rejects a value that is present but not a finite number >= `min`. */
function assertAtLeast(name: string, value: number | undefined, min: number): void {
  if (value == null) return;
  if (!(Number.isFinite(value) && value >= min)) {
    throw new StepTrackerError('E_INVALID_CONFIG', `${name} must be >= ${min}`);
  }
}

/**
 * A list option: an array of known names. Duplicates are harmless and kept;
 * the native side reads a set.
 */
function assertList(
  name: string,
  value: unknown,
  allowed: readonly string[],
  { nonEmpty = false }: { nonEmpty?: boolean } = {}
): void {
  if (value == null) return;
  if (
    !Array.isArray(value) ||
    (nonEmpty && value.length === 0) ||
    !value.every((item) => allowed.includes(item as string))
  ) {
    throw new StepTrackerError(
      'E_INVALID_CONFIG',
      `${name} must be ${nonEmpty ? 'a non-empty' : 'an'} array of ${allowed.join(', ')}`
    );
  }
}

const READ_TYPES = ['steps', 'distance', 'totalCalories'] as const;
const RECORD_TYPES: readonly HealthConnectRecordType[] = ['steps', 'distance'];
/** The longest range `deleteHealthConnectData()` takes - the native side's cap too. */
const MAX_DELETE_DAYS = 3660;
/** The most `setOtherDevicesSteps()` takes for a day - the native side's bound too. */
const MAX_OTHER_DEVICES_STEPS = 1_000_000;

/**
 * `setServerSteps()`'s figures, checked and with their defaults: whole
 * counts from 0 to the same bound as other devices' steps, and a rate from
 * 0 to 1. The native side checks them again.
 */
function normaliseServerSteps(server: ServerSteps): Required<ServerSteps> {
  if (server == null || typeof server !== 'object') {
    throw new StepTrackerError('E_INVALID_CONFIG', 'server must be an object or null');
  }
  const count = (name: keyof ServerSteps, value: unknown, fallback?: number): number => {
    const given = value ?? fallback;
    if (!(
      Number.isSafeInteger(given) &&
      (given as number) >= 0 &&
      (given as number) <= MAX_OTHER_DEVICES_STEPS
    )) {
      throw new StepTrackerError(
        'E_INVALID_CONFIG',
        `server.${name} must be a whole number from 0 to ${MAX_OTHER_DEVICES_STEPS}`
      );
    }
    return given as number;
  };
  const rate = server.rate ?? 1;
  if (!(typeof rate === 'number' && rate >= 0 && rate <= 1)) {
    throw new StepTrackerError(
      'E_INVALID_CONFIG',
      'server.rate must be a number from 0 to 1'
    );
  }
  return {
    steps: count('steps', server.steps),
    deviceSteps: count('deviceSteps', server.deviceSteps),
    suspectSteps: count('suspectSteps', server.suspectSteps, 0),
    recoveredSteps: count('recoveredSteps', server.recoveredSteps, 0),
    rate,
  };
}
/**
 * 2000-01-01T00:00Z: an earlier `setCountFrom()` is a unit mistake - seconds
 * for milliseconds - and would count everything. The native side's bound too.
 */
const EARLIEST_COUNT_FROM = 946_684_800_000;
/** How far ahead `setCountFrom()` may be: a year. The native side's bound too. */
const MAX_COUNT_FROM_AHEAD_MS = 366 * 24 * 60 * 60 * 1000;

const VITAL_TYPES: readonly HealthConnectVitalType[] = [
  'heartRate',
  'restingHeartRate',
  'oxygenSaturation',
  'respiratoryRate',
  'bloodPressure',
  'bodyTemperature',
  'bloodGlucose',
];
const SNAPSHOT_PARTS: readonly VerificationSnapshotPart[] = [
  'minutes',
  'motionWindows',
  'healthConnectRecords',
];

function isProjectNumber(value: unknown): value is number {
  return Number.isSafeInteger(value) && (value as number) > 0;
}

function assertCloudProjectNumber(value: unknown): void {
  if (!isProjectNumber(value)) {
    throw new StepTrackerError(
      'E_INVALID_CONFIG',
      'cloudProjectNumber must be a positive integer'
    );
  }
}

/**
 * Validates snapshot options and calls native with only the keys that are
 * set, so a 2.0-shaped call sends a 2.0-shaped map.
 */
async function snapshotCall(
  date: string,
  options: VerificationSnapshotOptions & { signedOnly?: boolean }
): Promise<unknown> {
  assertDate(date);
  if (
    options.nonce != null &&
    (typeof options.nonce !== 'string' || options.nonce.length > 512)
  ) {
    throw new StepTrackerError(
      'E_INVALID_CONFIG',
      'nonce must be a string of at most 512 characters'
    );
  }
  assertList('include', options.include, SNAPSHOT_PARTS);
  assertList('healthConnectRecordTypes', options.healthConnectRecordTypes, RECORD_TYPES, {
    nonEmpty: true,
  });
  const native: Record<string, unknown> = {};
  for (const key of [
    'sign',
    'nonce',
    'include',
    'healthConnectRecordTypes',
    'signedOnly',
  ] as const) {
    if (options[key] !== undefined) native[key] = options[key];
  }
  return call(() => getNativeModule().getVerificationSnapshot(date, native));
}

/** `{ recordTypes }` for the native side, steps when absent. */
function recordTypesOption(options: HealthConnectRecordOptions | undefined): {
  recordTypes: HealthConnectRecordType[];
} {
  const recordTypes = options?.recordTypes ?? ['steps'];
  assertList('recordTypes', recordTypes, RECORD_TYPES, { nonEmpty: true });
  return { recordTypes };
}

/**
 * Every step record Health Connect holds between two instants, from every
 * app, as stored: id, client record id, source app, recording method,
 * device, start and end with their zone offsets, last-modified time and
 * count. Up to 10,000 records; `truncated` says to narrow the window.
 * Rejects with `E_HEALTH_CONNECT_UNAVAILABLE` or `E_HEALTH_CONNECT_DENIED`
 * rather than returning an empty list.
 */
async function getHealthConnectRecords(
  startIso: string,
  endIso: string
): Promise<HealthConnectRecordList>;
/**
 * Every record of `options.recordTypes` between two instants, from every
 * app, as stored, in one list oldest first; narrow each on `recordType`.
 * Distance records carry `distanceMeters` where step records carry `count`.
 * Up to 10,000 records of each type. Each type needs its read permission
 * granted, or the call rejects with `E_HEALTH_CONNECT_DENIED` naming it.
 */
async function getHealthConnectRecords(
  startIso: string,
  endIso: string,
  options: HealthConnectRecordOptions
): Promise<HealthConnectRecordList<AnyHealthConnectRecord>>;
async function getHealthConnectRecords(
  startIso: string,
  endIso: string,
  options?: HealthConnectRecordOptions
): Promise<HealthConnectRecordList<AnyHealthConnectRecord>> {
  const [start, end] = utcInstantRange(startIso, endIso);
  const native = recordTypesOption(options);
  return call(() =>
    getNativeModule().getHealthConnectRecords(start, end, native)
  ) as Promise<HealthConnectRecordList<AnyHealthConnectRecord>>;
}

/**
 * Validates a config patch and adds what `initialize` and `updateConfig` both
 * derive. The native side clamps as well - config is also rebuilt from
 * persisted JSON - but a value it would silently move is a mistake to report.
 *
 * @param allowHttp whether a plain `http://` remoteSyncUrl is allowed; the
 *   patch's own `remoteSyncAllowHttp` unless the caller knows the stored one.
 */
function normaliseConfig(
  config: StepTrackerConfig,
  allowHttp: boolean | undefined = config.remoteSyncAllowHttp
): StepTrackerConfig {
  const daily = config.dailyGoal ?? DEFAULT_CONFIG.dailyGoal;
  if (!(daily > 0)) {
    throw new StepTrackerError('E_INVALID_CONFIG', 'dailyGoal must be > 0');
  }
  assertAtLeast('weeklyGoal', config.weeklyGoal, 0);
  assertAtLeast('monthlyGoal', config.monthlyGoal, 0);
  assertAtLeast('notificationThrottleMs', config.notificationThrottleMs, 0);
  assertAtLeast('eventThrottleMs', config.eventThrottleMs, 0);
  assertAtLeast(
    'healthConnectSyncIntervalMinutes',
    config.healthConnectSyncIntervalMinutes,
    0
  );
  if (config.strideLength != null && config.strideLength > 3) {
    throw new StepTrackerError('E_INVALID_CONFIG', 'strideLength must be at most 3 m');
  }
  assertOneOf('sex', config.sex, ['male', 'female', 'unspecified']);
  assertOneOf('stepSource', config.stepSource, [
    'auto',
    'device',
    'wearable',
    'health_connect',
  ]);
  assertOneOf('wearableTrust', config.wearableTrust, ['metadata', 'catalog']);
  assertOneOf('gapRecovery', config.gapRecovery, [
    'split',
    'today',
    'today_capped',
    'drop',
  ]);
  assertOneOf('remoteSyncPayload', config.remoteSyncPayload, ['totals', 'full']);
  assertOneOf('healthConnectWriteGranularity', config.healthConnectWriteGranularity, [
    'day',
    'minute',
  ]);
  assertOneOf('notificationLockScreen', config.notificationLockScreen, [
    'private',
    'public',
  ]);
  assertOneOf('notificationDistanceUnit', config.notificationDistanceUnit, [
    'km',
    'mi',
    'auto',
  ]);
  assertOneOf('notificationCount', config.notificationCount, ['all', 'observed']);
  assertList('healthConnectReadTypes', config.healthConnectReadTypes, READ_TYPES, {
    nonEmpty: true,
  });
  if (
    config.healthConnectReadTypes != null &&
    !config.healthConnectReadTypes.includes('steps')
  ) {
    throw new StepTrackerError(
      'E_INVALID_CONFIG',
      "healthConnectReadTypes must include 'steps'"
    );
  }
  // Empty is allowed: it takes every vital back off the sheet.
  assertList('healthConnectReadVitals', config.healthConnectReadVitals, VITAL_TYPES);
  if (config.height != null && (config.height < 50 || config.height > 260)) {
    throw new StepTrackerError('E_INVALID_CONFIG', 'height must be 50–260 cm');
  }
  if (config.weight != null && (config.weight < 10 || config.weight > 400)) {
    throw new StepTrackerError('E_INVALID_CONFIG', 'weight must be 10–400 kg');
  }
  if (config.persistEveryNSteps != null && config.persistEveryNSteps < 1) {
    // 0 makes the native `pendingCommit >= threshold` check true with nothing
    // pending, which turns every step into a database write.
    throw new StepTrackerError('E_INVALID_CONFIG', 'persistEveryNSteps must be >= 1');
  }
  if (config.calorieCoefficient != null && config.calorieCoefficient < 0) {
    throw new StepTrackerError('E_INVALID_CONFIG', 'calorieCoefficient must be >= 0');
  }
  if (config.historyRetentionDays != null && config.historyRetentionDays < 1) {
    throw new StepTrackerError('E_INVALID_CONFIG', 'historyRetentionDays must be >= 1');
  }
  if (config.remoteSyncUrl) {
    const url = config.remoteSyncUrl.toLowerCase();
    const https = url.startsWith('https://');
    const http = url.startsWith('http://');
    if (!https && !(http && allowHttp)) {
      throw new StepTrackerError(
        'E_INVALID_CONFIG',
        'remoteSyncUrl must be an https:// URL (set remoteSyncAllowHttp for a dev server)'
      );
    }
  }
  if (config.privacyPolicyUrl) {
    const url = config.privacyPolicyUrl.toLowerCase();
    if (!url.startsWith('https://') && !url.startsWith('http://')) {
      throw new StepTrackerError(
        'E_INVALID_CONFIG',
        'privacyPolicyUrl must be a web URL'
      );
    }
  }
  if (config.gapRecoveryMaxSteps != null && !(config.gapRecoveryMaxSteps >= 0)) {
    // Zero is meaningful - "credit nothing from a recovery" - but a negative
    // or NaN cap has no reading, and the native clamp would silently turn
    // it into zero, which is a stricter policy than the caller wrote.
    throw new StepTrackerError('E_INVALID_CONFIG', 'gapRecoveryMaxSteps must be >= 0');
  }
  if (
    config.accelerometerThreshold != null &&
    !(config.accelerometerThreshold >= 0.3 && config.accelerometerThreshold <= 10)
  ) {
    throw new StepTrackerError(
      'E_INVALID_CONFIG',
      'accelerometerThreshold must be 0.3–10 m/s²'
    );
  }
  if (
    config.wearableAllowlist != null &&
    (!Array.isArray(config.wearableAllowlist) ||
      config.wearableAllowlist.some(
        (pkg) => typeof pkg !== 'string' || pkg.trim() === ''
      ))
  ) {
    // Native reads the array with getString(); a non-string entry would
    // reject from the bridge as E_UNKNOWN rather than as bad config.
    throw new StepTrackerError(
      'E_INVALID_CONFIG',
      'wearableAllowlist must be an array of package names'
    );
  }
  const motion = config.motionSampling;
  if (motion != null) {
    // The sampler holds a minute at 50 Hz and does not resample, and an
    // interval under a minute is a poll, not a signature.
    if (
      motion.windowSeconds != null &&
      !(motion.windowSeconds >= 1 && motion.windowSeconds <= 60)
    ) {
      throw new StepTrackerError(
        'E_INVALID_CONFIG',
        'motionSampling.windowSeconds must be 1–60'
      );
    }
    if (motion.intervalMinutes != null && !(motion.intervalMinutes >= 1)) {
      throw new StepTrackerError(
        'E_INVALID_CONFIG',
        'motionSampling.intervalMinutes must be >= 1'
      );
    }
  }
  if (config.motionWindowRetention != null && !(config.motionWindowRetention >= 1)) {
    throw new StepTrackerError('E_INVALID_CONFIG', 'motionWindowRetention must be >= 1');
  }
  assertFraudDetection(config);
  assertMotionGate(config);
  assertStepsDueBroadcast(config);
  if (
    config.remoteSyncAuth != null &&
    config.remoteSyncAuth !== 'headers' &&
    config.remoteSyncAuth !== 'signature'
  ) {
    throw new StepTrackerError(
      'E_INVALID_CONFIG',
      "remoteSyncAuth must be 'headers' or 'signature'"
    );
  }
  // Only the keys the caller supplied cross the bridge. The native side holds
  // the same defaults and, more importantly, holds whatever the user set last
  // session: spreading DEFAULT_CONFIG here sent `height: 170` on every
  // initialize({ dailyGoal }) and silently reset a 190 cm user's stride.
  const normalised: StepTrackerConfig = { ...config };
  if (config.dailyGoal != null) {
    normalised.weeklyGoal = config.weeklyGoal ?? daily * 7;
    normalised.monthlyGoal = config.monthlyGoal ?? daily * 30;
  }

  const stride = strideForPatch(config);
  if (stride === undefined) delete normalised.strideLength;
  else normalised.strideLength = stride;
  return normalised;
}

/**
 * The public API. All methods reject with a `StepTrackerError` carrying a
 * stable `code`, so callers can branch without string matching.
 */
export const StepTracker = {
  /**
   * Loads config into the native layer and restores any persisted state.
   * Safe to call on every app launch — it is idempotent.
   */
  async initialize(config: StepTrackerConfig = {}): Promise<StepSnapshot> {
    const merged = normaliseConfig(config);
    return call(() => getNativeModule().initialize(merged)) as Promise<StepSnapshot>;
  },

  /**
   * Patches config at runtime: only the keys given change. Validated exactly
   * as `initialize` is, and a new `dailyGoal` re-derives `weeklyGoal` and
   * `monthlyGoal` (× 7 and × 30) unless the patch sets them too.
   */
  async updateConfig(config: StepTrackerConfig): Promise<StepTrackerConfig> {
    let allowHttp = config.remoteSyncAllowHttp;
    if (allowHttp == null && config.remoteSyncUrl?.toLowerCase().startsWith('http://')) {
      // The flag may have been set by an earlier call; the stored value decides.
      allowHttp = (await StepTracker.getConfig())?.remoteSyncAllowHttp === true;
    }
    const patch = normaliseConfig(config, allowHttp);
    return call(() =>
      getNativeModule().updateConfig(patch)
    ) as Promise<StepTrackerConfig>;
  },

  async getConfig(): Promise<StepTrackerConfig> {
    return call(() => getNativeModule().getConfig()) as Promise<StepTrackerConfig>;
  },

  /**
   * Starts the foreground service. Requires permissions to be granted first.
   * After `stopTracking()`, nothing taken while tracking was stopped is
   * counted - the counter's gap is dropped, not recovered (2.7).
   */
  async startTracking(): Promise<StepSnapshot> {
    return call(() => getNativeModule().startTracking()) as Promise<StepSnapshot>;
  },

  /** Keeps the service and notification alive but ignores sensor deltas. */
  async pauseTracking(): Promise<StepSnapshot> {
    return call(() => getNativeModule().pauseTracking()) as Promise<StepSnapshot>;
  },

  async resumeTracking(): Promise<StepSnapshot> {
    return call(() => getNativeModule().resumeTracking()) as Promise<StepSnapshot>;
  },

  /**
   * Flushes to the database, unregisters sensors and kills the service. Stop
   * means stop: steps taken until `startTracking()` are never counted, across
   * midnight or a reboot too (2.7).
   */
  async stopTracking(): Promise<StepSnapshot> {
    return call(() => getNativeModule().stopTracking()) as Promise<StepSnapshot>;
  },

  async getTrackingState(): Promise<TrackingState> {
    const result = (await call(() => getNativeModule().getTrackingState())) as {
      state: TrackingState;
    };
    return result.state;
  },

  async isTracking(): Promise<boolean> {
    return call(() => getNativeModule().isTracking());
  },

  /**
   * Whether tracking is actually working, as opposed to merely marked
   * running. `looksDead` means an OEM killed the service; calling this from
   * the foreground also restarts it. `recoveryCount` climbing is the cue to
   * walk the user to `openManufacturerAutoStartSettings()`.
   */
  async getTrackingHealth(): Promise<TrackingHealth> {
    return call(() => getNativeModule().getTrackingHealth()) as Promise<TrackingHealth>;
  },

  // ---- reads -----------------------------------------------------------

  async getTodaySteps(): Promise<StepSnapshot> {
    return call(() => getNativeModule().getTodaySteps()) as Promise<StepSnapshot>;
  },

  /**
   * What the user's other devices counted on `date` (yyyy-MM-dd), as your
   * server knows it - its total for the day less what this phone sent it.
   * Shown on top of this phone's number for today: the notification,
   * `stepsChanged`, `getTodaySteps()` and the daily goal, still counting
   * live, with `otherDevicesSteps` saying how much of `steps` it is. Never
   * part of this phone's own figures - `deviceSteps`, history, stats,
   * Health Connect writes, uploads - and carried apart in a verification
   * snapshot, so your server never counts it twice. `0` clears it.
   * Resolves with today's snapshot as shown.
   */
  async setOtherDevicesSteps(date: string, steps: number): Promise<StepSnapshot> {
    assertDate(date);
    if (!(
      Number.isSafeInteger(steps) &&
      steps >= 0 &&
      steps <= MAX_OTHER_DEVICES_STEPS
    )) {
      throw new StepTrackerError(
        'E_INVALID_CONFIG',
        `steps must be a whole number from 0 to ${MAX_OTHER_DEVICES_STEPS}`
      );
    }
    return call(() =>
      getNativeModule().setOtherDevicesSteps(date, steps)
    ) as Promise<StepSnapshot>;
  },

  /**
   * Where your server stands on `date` (yyyy-MM-dd): its figure for the
   * day, and what of this phone's count it already holds - see
   * {@link ServerSteps}. Under `notificationCount: 'observed'` the
   * notification draws that figure and, on top of it, what this phone has
   * counted since, less the steps flagged or recovered since, at `rate`:
   *
   *     steps + round(max(0, own - deviceSteps - newlyFlagged - newlyRecovered) * rate)
   *
   * where `own` is this phone's count as shown, other devices aside. So the
   * shade shows the number your server credits - smaller than the phone's
   * when it took steps off, larger when another source gave it more - and
   * still counts live between uploads. `setOtherDevicesSteps()` is not added
   * while it stands: your server's figure has the other devices in it.
   *
   * Only the notification draws it, and only today's. No read changes -
   * `stepsChanged`, `getTodaySteps()`, the daily goal, history, uploads -
   * and under `notificationCount: 'all'` it is kept and not drawn. `null`
   * clears it; `resetToday()` and `clearHistory()` forget it. Call it again
   * with each accepted upload. Resolves with today's snapshot as shown.
   *
   * iOS draws no notification: there it keeps nothing and resolves with
   * `getTodaySteps()`.
   */
  async setServerSteps(date: string, server: ServerSteps | null): Promise<StepSnapshot> {
    assertDate(date);
    const native = server === null ? null : normaliseServerSteps(server);
    const mod = getNativeModule() as Partial<Spec>;
    if (typeof mod.setServerSteps !== 'function') {
      // The iOS companion, which has no notification to draw it in.
      return call(() => getNativeModule().getTodaySteps()) as Promise<StepSnapshot>;
    }
    return call(() =>
      getNativeModule().setServerSteps(date, native)
    ) as Promise<StepSnapshot>;
  },

  /**
   * Counts nothing before `at` (epoch ms): not this phone's steps, not any
   * Health Connect app's, a watch's included - for a session that starts
   * when the user signs in, or a phone another account takes over. `null`
   * counts everything again.
   *
   * Health Connect is read from `at` on, whatever the day; a record that
   * straddles it counts its share after it. This phone cannot tell when the
   * steps it already counted today were taken, so an `at` later than today's
   * start - and than the countFrom before it - starts today over at the call,
   * as `resetToday()` does; steps it takes before an `at` still to come are
   * dropped as they arrive. Days it stored before today are history, which
   * `clearHistory()` drops. The same `at` again changes nothing, so it can be
   * set on every launch. Signed snapshots carry it as `countFrom`. Resolves
   * with today's snapshot as shown.
   */
  async setCountFrom(at: number | null): Promise<StepSnapshot> {
    if (
      at !== null &&
      !(
        Number.isSafeInteger(at) &&
        at >= EARLIEST_COUNT_FROM &&
        at <= Date.now() + MAX_COUNT_FROM_AHEAD_MS
      )
    ) {
      throw new StepTrackerError(
        'E_INVALID_CONFIG',
        'at must be epoch milliseconds, no more than a year ahead, or null to clear it'
      );
    }
    return call(() => getNativeModule().setCountFrom(at ?? 0)) as Promise<StepSnapshot>;
  },

  async getYesterdaySteps(): Promise<DayRecord> {
    return call(() => getNativeModule().getYesterdaySteps()) as Promise<DayRecord>;
  },

  /** @param date yyyy-MM-dd */
  async getStepsForDate(date: string): Promise<DayRecord> {
    return call(() => getNativeModule().getStepsForDate(date)) as Promise<DayRecord>;
  },

  async getWeeklyStats(options: RangeOptions = {}): Promise<RangeStats> {
    return call(() => getNativeModule().getWeeklyStats(options)) as Promise<RangeStats>;
  },

  async getMonthlyStats(options: RangeOptions = {}): Promise<RangeStats> {
    return call(() => getNativeModule().getMonthlyStats(options)) as Promise<RangeStats>;
  },

  async getYearlyStats(options: RangeOptions = {}): Promise<RangeStats> {
    return call(() => getNativeModule().getYearlyStats(options)) as Promise<RangeStats>;
  },

  /** Inclusive on both ends. Dates are yyyy-MM-dd, and start must precede end. */
  async getStatsForRange(startDate: string, endDate: string): Promise<RangeStats> {
    assertRange(startDate, endDate);
    return call(() =>
      getNativeModule().getStatsForRange(startDate, endDate)
    ) as Promise<RangeStats>;
  },

  async getHistory(startDate: string, endDate: string): Promise<DayRecord[]> {
    assertRange(startDate, endDate);
    const result = (await call(() =>
      getNativeModule().getHistory(startDate, endDate)
    )) as { records: DayRecord[] };
    return result.records;
  },

  /**
   * Everything a server needs to judge one day, nothing resolved for it:
   * this phone's own count and recovered share, every Health Connect origin
   * unresolved (manual entries marked, wearable trust decided), what the
   * policy chose for comparison, the sensor, the device, the service's
   * recovery history and the clock. Post this, not `steps`.
   *
   * @param date yyyy-MM-dd
   */
  async getVerificationSnapshot(
    date: string,
    options: VerificationSnapshotOptions = {}
  ): Promise<VerificationSnapshot> {
    return snapshotCall(date, options) as Promise<VerificationSnapshot>;
  },

  /**
   * The signed snapshot and nothing else: the signature block, whose
   * `signedPayload` is the whole snapshot as JSON - `include`d evidence too.
   * `getVerificationSnapshot(date, { sign: true })` returns that payload a
   * second time as an object, which doubles what crosses the bridge and
   * what an app uploads; post this instead when only the server reads it.
   * Takes the same options, and always signs.
   */
  async getSignedSnapshot(
    date: string,
    options: Omit<VerificationSnapshotOptions, 'sign'> = {}
  ): Promise<SnapshotSignature> {
    const rest: VerificationSnapshotOptions = { ...options };
    delete rest.sign;
    return snapshotCall(date, {
      ...rest,
      sign: true,
      signedOnly: true,
    }) as Promise<SnapshotSignature>;
  },

  // ---- integrity -------------------------------------------------------

  /**
   * What the integrity checks found for one day: the flags and the numbers
   * behind them, `suspectSteps`, the events logged that day, the per-minute
   * totals and the device hints. Today is judged afresh on every call; a
   * past day reads its stored verdict. Everything is zero or empty unless
   * `fraudDetection.enabled`, except the device hints.
   *
   * @param date yyyy-MM-dd
   */
  async getIntegrityReport(date: string): Promise<IntegrityReport> {
    assertDate(date);
    return call(() =>
      getNativeModule().getIntegrityReport(date)
    ) as Promise<IntegrityReport>;
  },

  /** The integrity event log between two dates, inclusive, oldest first. */
  async getIntegrityEvents(
    startDate: string,
    endDate: string
  ): Promise<IntegrityEvent[]> {
    assertRange(startDate, endDate);
    const result = (await call(() =>
      getNativeModule().getIntegrityEvents(startDate, endDate)
    )) as { events: IntegrityEvent[] };
    return result.events;
  },

  /**
   * This phone's steps minute by minute between two dates, inclusive,
   * oldest first. Only minutes with steps are listed. Recorded only while
   * `fraudDetection.enabled`, and kept for `historyRetentionDays`.
   */
  async getStepMinutes(startDate: string, endDate: string): Promise<StepMinute[]> {
    assertRange(startDate, endDate);
    const result = (await call(() =>
      getNativeModule().getStepMinutes(startDate, endDate)
    )) as { minutes: StepMinute[] };
    return result.minutes;
  },

  /**
   * Generates a fresh Keystore key bound to a challenge from your server and
   * returns its attestation chain for the server to verify. Snapshots signed
   * afterwards, and every remote upload, carry signatures from this key.
   * Calling it again replaces the key.
   *
   * @param challenge 1–128 bytes of UTF-8, random and single-use, from your server.
   */
  async attestDevice(challenge: string): Promise<DeviceAttestation> {
    const bytes = typeof challenge === 'string' ? utf8Length(challenge) : 0;
    if (bytes < 1 || bytes > 128) {
      throw new StepTrackerError(
        'E_INVALID_CONFIG',
        'challenge must be 1–128 bytes of UTF-8'
      );
    }
    return call(() =>
      getNativeModule().attestDevice(challenge)
    ) as Promise<DeviceAttestation>;
  },

  /**
   * Whether the install has a key from `attestDevice()` - the one your server
   * has the chain of. Attest once - when this is false, or when your server
   * has no key on file for the install - rather than on every launch:
   * `attestDevice()` replaces the key each time, because a challenge can
   * only be bound when a key is generated. A key a signed snapshot made
   * before any attestation does not count (2.3); before 2.3 it did, and an
   * app that checked this skipped attesting for good.
   *
   * True means `attestDevice()` ran, not that the hardware vouched for the
   * key: on a device that refuses attestation - some emulators, some old
   * phones - `attestDevice()` makes an unattested key instead, and this is
   * true for it. `getAttestationKeyInfo().attested` says which.
   */
  async hasAttestationKey(): Promise<boolean> {
    return call(() => getNativeModule().hasAttestationKey());
  },

  /**
   * The current key's id, public key, certificate chain and security level,
   * without replacing it; `null` when there is none. Its chain still carries
   * the challenge it was generated with.
   */
  async getAttestationKeyInfo(): Promise<DeviceAttestation | null> {
    return call(() =>
      getNativeModule().getAttestationKeyInfo()
    ) as Promise<DeviceAttestation | null>;
  },

  /**
   * A device-integrity token bound to `requestHash`. Pass a signed snapshot's
   * `signature.payloadSha256`.
   *
   * On Android it is a Play Integrity token (standard request) and needs
   * your Google Cloud project number. Your server decrypts it with Google
   * and checks the app, device and account verdicts and that the hash
   * matches. Needs your app to add `com.google.android.play:integrity`;
   * rejects with `E_INTEGRITY_UNAVAILABLE` otherwise, and
   * `E_INTEGRITY_FAILED` with Play's error code when Play refuses.
   *
   * On iOS (with `react-native-step-tracker-pro-ios`) it is an App Attest
   * assertion over the hash, `provider: 'app_attest'`, and
   * `cloudProjectNumber` is not needed - it is ignored when given. Rejects
   * with `E_INTEGRITY_UNAVAILABLE` before `attestDevice()` has made an App
   * Attest key.
   */
  async requestIntegrityToken(options: IntegrityTokenOptions): Promise<IntegrityToken> {
    const { requestHash, cloudProjectNumber } = options ?? ({} as IntegrityTokenOptions);
    if (
      typeof requestHash !== 'string' ||
      requestHash.length < 1 ||
      requestHash.length > 500
    ) {
      throw new StepTrackerError(
        'E_INVALID_CONFIG',
        'requestHash must be a string of 1–500 characters'
      );
    }
    // A Play concept: required where Play answers, ignored elsewhere.
    if (Platform.OS === 'android') assertCloudProjectNumber(cloudProjectNumber);
    const native: Record<string, unknown> = { requestHash };
    if (Platform.OS === 'android' || isProjectNumber(cloudProjectNumber)) {
      native.cloudProjectNumber = cloudProjectNumber;
    }
    return call(() =>
      getNativeModule().requestIntegrityToken(native)
    ) as Promise<IntegrityToken>;
  },

  /**
   * Prepares Play Integrity's token provider for `cloudProjectNumber`, so
   * the first `requestIntegrityToken()` does not pay for it - preparing
   * warms Play's side up and can take seconds. Call it at app start or
   * before the screen that will need a token. Idempotent: a provider already
   * prepared is reused. Rejects like `requestIntegrityToken()`; on
   * `E_INTEGRITY_FAILED`, `error.details.retryable` says whether backing off
   * and calling again can succeed.
   *
   * On iOS there is nothing to prepare: it resolves at once, and
   * `cloudProjectNumber` is optional and ignored.
   */
  async prepareIntegrity(cloudProjectNumber?: number): Promise<void> {
    if (Platform.OS === 'android') assertCloudProjectNumber(cloudProjectNumber);
    // The spec takes a number; 0 stands for "none" where it is not required.
    const project = isProjectNumber(cloudProjectNumber) ? cloudProjectNumber : 0;
    await call(() => getNativeModule().prepareIntegrity(project));
  },

  /**
   * Motion signature windows that opened on the days between the two dates,
   * inclusive, oldest first. Empty unless `motionSampling.enabled`. Features
   * only — the samples were discarded on device.
   */
  async getMotionWindows(startDate: string, endDate: string): Promise<MotionWindow[]> {
    assertRange(startDate, endDate);
    const result = (await call(() =>
      getNativeModule().getMotionWindows(startDate, endDate)
    )) as { windows: MotionWindow[] };
    return result.windows;
  },

  // ---- writes ----------------------------------------------------------

  /**
   * Zeroes today's counter without touching history, and forgets what
   * `setOtherDevicesSteps()` said for today (2.7). Useful in QA builds.
   */
  async resetToday(): Promise<boolean> {
    return call(() => getNativeModule().resetToday());
  },

  /**
   * Deletes every stored day, and every day's `setOtherDevicesSteps()`
   * figure (2.7) - what another account or user left is not shown on top
   * of the next one's.
   */
  async clearHistory(): Promise<boolean> {
    return call(() => getNativeModule().clearHistory());
  },

  /** Deletes rows older than `retentionDays`; returns rows removed. */
  async pruneHistory(retentionDays?: number): Promise<number> {
    return call(() =>
      getNativeModule().pruneHistory(retentionDays ?? DEFAULT_CONFIG.historyRetentionDays)
    );
  },

  // ---- permissions -----------------------------------------------------

  async checkPermissions(): Promise<PermissionStatus> {
    return call(() => getNativeModule().checkPermissions()) as Promise<PermissionStatus>;
  },

  /** Shows the Android runtime dialogs. Must be called with an Activity attached. */
  async requestPermissions(): Promise<PermissionStatus> {
    return call(() =>
      getNativeModule().requestPermissions()
    ) as Promise<PermissionStatus>;
  },

  async getDeviceCapabilities(): Promise<DeviceCapabilities> {
    return call(() =>
      getNativeModule().getDeviceCapabilities()
    ) as Promise<DeviceCapabilities>;
  },

  async openAppSettings(): Promise<boolean> {
    return call(() => getNativeModule().openAppSettings());
  },

  // ---- battery ---------------------------------------------------------

  /** True when the OS is still applying doze restrictions to this app. */
  async isBatteryOptimizationEnabled(): Promise<boolean> {
    return call(() => getNativeModule().isBatteryOptimizationEnabled());
  },

  /**
   * Shows the system exemption dialog. Play policy requires an eligible use
   * case — see docs/PLAY_STORE_COMPLIANCE.md before shipping this.
   */
  async requestDisableBatteryOptimization(): Promise<boolean> {
    return call(() => getNativeModule().requestDisableBatteryOptimization());
  },

  /** Policy-safe alternative: opens the settings list, no direct prompt. */
  async openBatteryOptimizationSettings(): Promise<boolean> {
    return call(() => getNativeModule().openBatteryOptimizationSettings());
  },

  /**
   * Best-effort deep link into the OEM's autostart / background-launch screen
   * (Xiaomi, Oppo, Realme, OnePlus, Vivo, Huawei, Honor, Tecno, Infinix, itel,
   * Samsung, Asus and others), falling back to the app-info page.
   */
  async openManufacturerAutoStartSettings(): Promise<boolean> {
    return call(() => getNativeModule().openManufacturerAutoStartSettings());
  },

  /**
   * Which background restrictions apply on this device and which screens
   * exist to lift them. Drives an onboarding step that only appears on phones
   * that need it.
   */
  async getBackgroundRestrictionStatus(): Promise<BackgroundRestrictionStatus> {
    return call(() =>
      getNativeModule().getBackgroundRestrictionStatus()
    ) as Promise<BackgroundRestrictionStatus>;
  },

  /**
   * The whole "keep tracking alive on this phone" flow behind one call, for
   * an onboarding screen. Returns what was shown so the UI can explain it:
   *
   * - `'none'` — stock Android, nothing needed
   * - `'battery'` — the Doze exemption dialog (or settings list) was opened
   * - `'autostart'` — an OEM autostart / background screen was opened
   *
   * Only one screen opens per call; call again on next foreground until the
   * status comes back clean. Pass `directPrompt: false` to use the settings
   * list instead of the `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` dialog.
   */
  async requestBackgroundPermissions(
    options: { directPrompt?: boolean } = {}
  ): Promise<'none' | 'battery' | 'autostart'> {
    const status = await StepTracker.getBackgroundRestrictionStatus();
    if (status.batteryOptimizationEnabled) {
      const opened =
        options.directPrompt === false
          ? await StepTracker.openBatteryOptimizationSettings()
          : await StepTracker.requestDisableBatteryOptimization();
      if (opened) return 'battery';
    }
    if (status.aggressiveOem && status.autoStartSettingsAvailable) {
      await StepTracker.openManufacturerAutoStartSettings();
      return 'autostart';
    }
    return 'none';
  },

  // ---- health connect --------------------------------------------------

  async getHealthConnectStatus(): Promise<HealthConnectStatus> {
    return call(() =>
      getNativeModule().getHealthConnectStatus()
    ) as Promise<HealthConnectStatus>;
  },

  /**
   * Shows the Health Connect permission sheet and resolves with the status
   * afterwards. A denial is not a rejection — check `granted` on the result.
   *
   * Rejects with `E_HEALTH_CONNECT_NOT_INSTALLED` or
   * `E_HEALTH_CONNECT_UPDATE_REQUIRED` when there is no usable provider; both
   * are answered by `installHealthConnect()`.
   *
   * Health Connect stops showing the sheet after two refusals, so a call that
   * resolves with `shouldOpenSettings: true` did nothing visible — route the
   * user to `openHealthConnectSettings()` from there.
   */
  async requestHealthConnectPermissions(
    options: RequestHealthConnectOptions = {}
  ): Promise<HealthConnectStatus> {
    return call(() =>
      getNativeModule().requestHealthConnectPermissions(options)
    ) as Promise<HealthConnectStatus>;
  },

  /**
   * Runs the whole "turn Health Connect on" flow and reports where it got to.
   *
   * Install or update first when the provider is missing, then request, then
   * fall back to the settings screen once the sheet has stopped appearing.
   * Callers that want to drive each step themselves can use the individual
   * methods instead.
   */
  async enableHealthConnect(
    options: RequestHealthConnectOptions = {}
  ): Promise<HealthConnectStatus> {
    let status = await StepTracker.getHealthConnectStatus();
    if (status.availability === 'not_supported') return status;

    if (status.installable) {
      await StepTracker.installHealthConnect();
      // The Play Store is a separate task, so the user is gone for an unknown
      // length of time. Returning here rather than waiting lets the caller
      // re-run this on next foreground, where `healthConnectStatusChanged`
      // will already have fired.
      return status;
    }

    // Steps are what matters. A user who allowed them and unticked distance
    // or calories has turned Health Connect on; asking again on every call
    // - and, after two sheets, sending them to settings - would nag them for
    // something optional. Ask for the rest with
    // requestHealthConnectPermissions() when the app wants it.
    if (!(status.stepsGranted ?? status.granted)) {
      if (status.shouldOpenSettings) {
        await StepTracker.openHealthConnectSettings();
        return status;
      }
      status = await StepTracker.requestHealthConnectPermissions(options);
    }
    return status;
  },

  async openHealthConnectSettings(): Promise<boolean> {
    return call(() => getNativeModule().openHealthConnectSettings());
  },

  /**
   * Opens the Play Store listing for Health Connect. The right answer to
   * `availability: 'not_installed'` or `'update_required'`.
   */
  async installHealthConnect(): Promise<boolean> {
    return call(() => getNativeModule().installHealthConnect());
  },

  /** Drops every Health Connect grant this app holds. */
  async revokeHealthConnectPermissions(): Promise<boolean> {
    return call(() => getNativeModule().revokeHealthConnectPermissions());
  },

  /**
   * Steps per day across every app Health Connect knows about, between two
   * ISO-8601 instants with a zone - '2026-09-01T00:00:00Z' or
   * '2026-09-01T00:00:00+05:30'. Rejects with `E_INVALID_CONFIG` for a time
   * with no zone, or a start not before the end; and, like
   * `getHealthConnectRecords()`, with `E_HEALTH_CONNECT_UNAVAILABLE` or
   * `E_HEALTH_CONNECT_DENIED` when Health Connect cannot be read - no
   * provider, no `READ_STEPS`, or Health Connect refusing a read from the
   * background (no activity on screen and tracking off) without
   * `READ_HEALTH_DATA_IN_BACKGROUND` - rather than resolving with no records.
   *
   * Nothing before `setCountFrom()`'s instant is counted (2.10): days
   * before its day are left out, and its day counts from it on.
   */
  async readHealthConnectSteps(
    startIso: string,
    endIso: string
  ): Promise<{ totalSteps: number; records: DayRecord[] }> {
    const [start, end] = utcInstantRange(startIso, endIso);
    return call(() => getNativeModule().readHealthConnectSteps(start, end)) as Promise<{
      totalSteps: number;
      records: DayRecord[];
    }>;
  },

  /**
   * Writes one day's steps, distance and calories into Health Connect now,
   * the way the periodic sync does - one record, or per-minute records
   * under `healthConnectWriteGranularity: 'minute'` - and resolves true
   * once all of it landed.
   */
  async writeHealthConnectSteps(date: string): Promise<boolean> {
    return call(() => getNativeModule().writeHealthConnectSteps(date));
  },

  /**
   * Deletes what this package mirrored into Health Connect for the days
   * from `startDate` to `endDate`, inclusive (yyyy-MM-dd): its own day and
   * minute records only, matched by their client record ids, so nothing
   * else your app writes to Health Connect is touched. Steps always; distance and
   * calories where their write permission is granted. Rejects with
   * `E_HEALTH_CONNECT_DENIED` without `WRITE_STEPS`, which deleting needs.
   *
   * Nothing local changes. A day already mirrored is not written again,
   * but today is, at the next sync - set `healthConnectWriteEnabled: false`
   * first to stop mirroring for good, or call `clearHistory()` as well to
   * erase the days everywhere.
   */
  async deleteHealthConnectData(
    startDate: string,
    endDate: string
  ): Promise<HealthConnectDeleteResult> {
    assertRange(startDate, endDate);
    // Ten years: past that it is thousands of deletes against a write quota
    // of a thousand per 15 minutes.
    const days = (Date.parse(endDate) - Date.parse(startDate)) / 86_400_000 + 1;
    if (!(days <= MAX_DELETE_DAYS)) {
      throw new StepTrackerError(
        'E_INVALID_CONFIG',
        `deleteHealthConnectData covers at most ${MAX_DELETE_DAYS} days per call`
      );
    }
    return call(() =>
      getNativeModule().deleteHealthConnectData(startDate, endDate)
    ) as Promise<HealthConnectDeleteResult>;
  },

  /**
   * Heart rate, blood pressure and the other vitals other apps wrote to
   * Health Connect between two ISO-8601 instants with a zone, summarised
   * per type: how many measurements, their range, their mean and the
   * latest. `options.types` defaults to `healthConnectReadVitals`; each
   * needs its read permission declared, listed there, and granted. A type
   * not granted is listed in `notGranted` rather than failing the rest.
   *
   * Heart rate is summarised by Health Connect's own aggregate - a
   * workout carries a sample a second - so it costs two calls whatever the
   * window; every other type is read record by record, newest first.
   * Rejects with `E_HEALTH_CONNECT_UNAVAILABLE`, `E_HEALTH_CONNECT_DENIED`
   * when no type asked for is granted (or Health Connect refuses a read
   * from the background), or `E_HEALTH_CONNECT_RATE_LIMITED`.
   */
  async readHealthConnectVitals(
    startIso: string,
    endIso: string,
    options: HealthConnectVitalsOptions = {}
  ): Promise<HealthConnectVitals> {
    const [start, end] = utcInstantRange(startIso, endIso);
    assertList('types', options.types, VITAL_TYPES, { nonEmpty: true });
    const native: Record<string, unknown> = {};
    if (options.types !== undefined) native.types = options.types;
    return call(() =>
      getNativeModule().readHealthConnectVitals(start, end, native)
    ) as Promise<HealthConnectVitals>;
  },

  async syncWithHealthConnect(): Promise<SyncEvent> {
    return call(() => getNativeModule().syncWithHealthConnect()) as Promise<SyncEvent>;
  },

  // Overloaded, so it is declared as a function above; documented there.
  getHealthConnectRecords,

  /**
   * A change-tracking cursor, starting now, for `options.recordTypes` -
   * step records by default. Valid for 30 days.
   */
  async getHealthConnectChangesToken(
    options?: HealthConnectRecordOptions
  ): Promise<string> {
    const native = recordTypesOption(options);
    return call(() => getNativeModule().getHealthConnectChangesToken(native));
  },

  /**
   * Records inserted, updated or deleted since `token`, and the cursor to
   * use next - of the types the token was taken for, step records by
   * default. `tokenExpired: true` means Health Connect no longer has the
   * changes since that cursor: take a new token and re-read the window with
   * `getHealthConnectRecords()`. `hasMore: true` means call again with
   * `nextToken` straight away.
   *
   * A token taken with `recordTypes: ['steps', 'distance']` returns both;
   * say so to the type checker with
   * `getHealthConnectChanges<AnyHealthConnectRecord>(token)`.
   */
  async getHealthConnectChanges<R extends AnyHealthConnectRecord = HealthConnectRecord>(
    token: string
  ): Promise<HealthConnectChanges<R>> {
    if (typeof token !== 'string' || token.length === 0) {
      throw new StepTrackerError('E_INVALID_CONFIG', 'token must be a non-empty string');
    }
    return call(() => getNativeModule().getHealthConnectChanges(token)) as Promise<
      HealthConnectChanges<R>
    >;
  },

  // ---- step sources ----------------------------------------------------

  /**
   * Every app that published steps to Health Connect over the range, with what
   * each one contributed.
   *
   * The totals do not add up to the range's step count and are not meant to:
   * a watch and a phone covering the same walk each report all of it. Use this
   * to show the user their options, then pin one with
   * `setPreferredStepSource()`.
   *
   * Returns an empty list when Health Connect is unavailable or reads are not
   * granted.
   */
  async getStepSources(startDate: string, endDate: string): Promise<StepSourceList> {
    assertRange(startDate, endDate);
    return call(() =>
      getNativeModule().getStepSources(startDate, endDate)
    ) as Promise<StepSourceList>;
  },

  /**
   * Which source is answering for today, what this phone counted, and what the
   * best external source counted.
   */
  async getCurrentStepSource(): Promise<CurrentStepSource> {
    return call(() =>
      getNativeModule().getCurrentStepSource()
    ) as Promise<CurrentStepSource>;
  },

  /**
   * Pins one Health Connect origin as the source of truth, or clears the pin
   * with `null`. Stored separately from config, so it survives an
   * `initialize()` that does not mention it.
   */
  async setPreferredStepSource(packageName: string | null): Promise<ResolvedStepSource> {
    return call(() =>
      getNativeModule().setPreferredStepSource(packageName)
    ) as Promise<ResolvedStepSource>;
  },

  /**
   * Wearable companion apps installed on this phone — Galaxy Wearable, Fitbit,
   * Garmin Connect and so on. Useful during onboarding, before Health Connect
   * has any data to look at.
   */
  async getInstalledCompanionApps(): Promise<CompanionApp[]> {
    const result = (await call(() => getNativeModule().getInstalledCompanionApps())) as {
      apps: CompanionApp[];
    };
    return result.apps;
  },

  // ---- sync ------------------------------------------------------------

  /**
   * What remote uploads last did, kept across process deaths: when they
   * ran, whether they were accepted, the last failure, and `authFailed` -
   * the credentials were refused and nothing has changed since. Uploads run
   * in the background, usually with no JS alive to hear `syncAuthFailed`,
   * so read this when the app comes up.
   */
  async getSyncStatus(): Promise<SyncStatus> {
    return call(() => getNativeModule().getSyncStatus()) as Promise<SyncStatus>;
  },

  /**
   * Days a sync target in use has not accepted yet: not uploaded, when
   * `remoteSyncUrl` is set; not mirrored into Health Connect, when writes
   * are on and granted - today aside, which every pass writes again. 0 with
   * neither in use.
   */
  async getPendingSyncCount(): Promise<number> {
    return call(() => getNativeModule().getPendingSyncCount());
  },

  /**
   * Runs Health Connect sync now and queues the remote upload, which waits
   * for a network. The remote entry comes back `queued: true`; its outcome
   * arrives on the `syncCompleted` event.
   */
  async syncNow(): Promise<SyncEvent[]> {
    const result = (await call(() => getNativeModule().syncNow())) as {
      results: SyncEvent[];
    };
    return result.results;
  },

  // ---- events ----------------------------------------------------------

  /**
   * Subscribes to an event. On the new architecture this goes through the
   * module's codegen-typed emitter; on the old one through
   * `NativeEventEmitter`. The subscription behaves the same either way.
   */
  addListener<E extends StepTrackerEvent>(
    event: E,
    listener: (payload: StepTrackerEventMap[E]) => void
  ): EventSubscription {
    // Android subscribes as it always has. Elsewhere only a registered
    // module has events to give; without one the subscription is a no-op.
    if (Platform.OS !== 'android' && !nativeModuleOrNull()) return { remove: () => {} };
    return subscribe(event, listener as (payload: never) => void);
  },

  /**
   * Removes every listener subscribed through `addListener` for `event` -
   * or, with no argument, for every event, including the ones this
   * package's own hooks hold. Prefer keeping the subscription `addListener`
   * returns and calling `remove()` on it.
   */
  removeAllListeners(event?: StepTrackerEvent): void {
    const events = event ? [event] : Array.from(subscriptions.keys());
    events.forEach((name) => {
      Array.from(subscriptions.get(name) ?? []).forEach((sub) => sub.remove());
    });
  },

  /**
   * Removes every listener for one event.
   *
   * @deprecated Without an argument this removes every listener in the app,
   *   the hooks' included. Call `removeAllListeners()` when that is really
   *   what you want; the no-argument form will be removed in 3.0.
   */
  removeListener(event?: StepTrackerEvent): void {
    if (event === undefined && !warnedRemoveListener) {
      warnedRemoveListener = true;
      // A one-time deprecation notice is the point of this branch.
      // eslint-disable-next-line no-console
      console.warn(
        'react-native-step-tracker-pro: removeListener() with no argument is deprecated ' +
          "and removes every listener, the hooks' included. Use removeAllListeners()."
      );
    }
    StepTracker.removeAllListeners(event);
  },
};

export default StepTracker;
