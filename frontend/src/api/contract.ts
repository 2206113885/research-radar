// 对应 Java WebDto、ScanStatus、RunLedger。存量事件允许缺失字段，未知枚举保留原文。
import { bool, dict, list, nullable, num, object, shape, str, type Reader } from './decode'
const text = nullable(str)
export const problem = shape({ code: str, message: str })
export const health = shape({ status: str, database: str })
export const config = shape({
  keywords: list(str),
  keywordCount: num,
  keywordSource: str,
  windowHours: num,
  sources: list(shape({ channel: str, pageSize: num, maxPages: num })),
  requestTimeoutSeconds: num,
  sourceTimeoutSeconds: num,
  extraAttemptsPerSource: num,
  maxRetriesPerPage: num,
  scanEnabled: bool,
  requiredModelVersion: num
})
export const counts = shape({
  added: nullable(num),
  duplicates: nullable(num),
  changed: nullable(num),
  trackedConfirmed: nullable(num),
  trackedChanged: nullable(num),
  total: nullable(num)
})
export const candidate = shape({
  id: num,
  doi: str,
  title: str,
  sourceCount: num,
  channels: list(str),
  landingPage: text,
  firstSeen: str,
  lastSeen: str,
  latestTitle: str,
  latestTitleEvidence: shape({ channel: str, recordId: str, sourceIndex: num, periodIndex: num, snapshotIndex: num })
})
export const page = <T>(item: Reader<T>) => shape({ page: num, size: num, total: num, items: list(item) })
const identity = shape({ kind: str, name: text, channel: text, id: text })
const snapshot = shape({
  channel: str,
  recordId: str,
  doi: str,
  titles: list(str),
  descriptions: list(str),
  publication: nullable(shape({ field: str, raw: str, precision: str })),
  created: str,
  repository: str,
  landingPage: text,
  conceptDoi: str,
  version: str,
  versionIndex: str,
  relations: list(shape({ type: str, doi: str }))
})
const period = shape({ firstSeen: str, lastSeen: str, snapshots: list(num) })
const source = shape({ channel: str, recordId: str, snapshots: list(snapshot), periods: list(period) })
export const detail = shape({ id: num, identity, sources: list(source), conflicts: list(shape({ local: identity, identities: list(identity) })) })
const coverage = shape({ status: str, reason: str, distinctIds: num, platformTotal: str, ratio: str })
const collection = shape({ status: str, pages: num, attempts: num, retries: num, received: num, valid: num, coverage: nullable(coverage), error: text })
export const task = shape({
  runId: str,
  state: str,
  stage: str,
  startedAt: str,
  endedAt: text,
  sources: dict(collection),
  historyStatus: str,
  counts: nullable(counts),
  reportStatus: str,
  logStatus: str
})
export const tasks = shape({ active: nullable(task), finished: list(task) })
export const accepted = shape({ runId: str, state: str, statusPath: str })
export const recovered = shape({ runId: str, published: bool })
const times = { startedAt: text, observedAt: text, windowStart: text, windowEnd: text }
export const run = shape({ runId: str, published: bool, ...times, counts: nullable(counts) })
const change = shape({
  added: bool,
  group: shape({ identity, rows: list(shape({ row: snapshot, reasons: list(str) })) }),
  newSources: list(identity),
  updates: list(identity)
})
const event = shape({
  ...times,
  keywords: nullable(list(str)),
  sources: nullable(dict(collection)),
  counts: nullable(counts),
  changes: nullable(list(change))
})
export function runDetail(input: unknown) {
  const value = shape({ runId: str, published: bool, event: object })(input)
  return { ...value, raw: value.event, event: event(value.event) }
}
export type Candidate = ReturnType<typeof candidate>
export type CandidateDetail = ReturnType<typeof detail>
export type SourceEvidence = ReturnType<typeof source>
export type Snapshot = ReturnType<typeof snapshot>
export type Task = ReturnType<typeof task>
export type Collections = Task['sources']
export type Counts = ReturnType<typeof counts>
export type Run = ReturnType<typeof run>
export type Event = ReturnType<typeof event>
export type Identity = ReturnType<typeof identity>
