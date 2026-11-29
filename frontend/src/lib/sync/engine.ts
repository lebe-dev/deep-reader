// Sync engine — pull/push logic, outbox drain, enqueue helpers.
// Spec §6 "Sync engine", §7 "Data flows", §10 "Offline-first".
//
// Named exports only; no default export.

import { db, enqueueOutbox, getSyncState, updateSyncState, type OutboxEntry } from '$lib/db';
import { clearSession } from '$lib/auth/store.svelte';
import {
	addArticle as apiAddArticle,
	addArticleText as apiAddArticleText,
	deleteArticle as apiDeleteArticle,
	getArticle as apiGetArticle,
	getConfig,
	OfflineError,
	ApiError,
	patchSettings,
	pinArticle as apiPinArticle,
	putArticleChat,
	putProgress,
	putThreadCollapse,
	reEnrichArticle as apiReEnrichArticle,
	retryArticle as apiRetryArticle,
	saveLookups,
	deleteVocabEntry,
	translateTerm
} from '$lib/api';
import { addSyncBreadcrumb, captureError } from '$lib/sentry';
import { applyTranslationLocally } from '$lib/vocab/capture';
import { notifyVocabChanged } from '$lib/vocab/changes';
import type {
	ArticleChat,
	ArticlePayload,
	ConfigResponse,
	Progress,
	ProgressUpdate,
	ThreadCollapse,
	ReEnrichMode,
	SettingsPatch,
	LookupEvent
} from '$lib/types';

/**
 * How many lookup events go in one POST /api/lookups. Matches the server's
 * accepted maximum (model.MaxLookupBatch); a larger request is rejected with
 * 413 rather than truncated.
 */
const LOOKUP_BATCH_SIZE = 200;

// ---------------------------------------------------------------------------
// Wire contract: the delta-sync cursor is the server's `server_time` (RFC3339).
// ---------------------------------------------------------------------------
//
// The backend GET /api/config emits `server_time` (its authoritative clock) and
// accepts `?since=<RFC3339>` to narrow the article/progress lists to records
// updated at or after that instant. Historically the client read a non-existent
// `cursor` field, so the cursor was permanently undefined: every pull was a full
// snapshot AND the delete reconciliation (remove local articles absent from the
// response) happened to be correct *because* the response was always complete.
//
// We now read `server_time` as the cursor. That makes pulls true deltas, which
// means absence from a delta response no longer implies server-side deletion —
// so the delete reconciliation must run ONLY on a full (no-`since`) sync. Doing
// one without the other risks mass article deletion (see the project memory note
// "sync-cursor / toDelete coupling").

/**
 * The server's sync cursor lives on the wire as `server_time` (an RFC3339
 * timestamp). The shared `ConfigResponse` type may still carry the legacy
 * optional `cursor`; prefer `cursor` when a future backend supplies it, else
 * fall back to `server_time`.
 */
function readCursor(response: ConfigResponse): string | undefined {
	const withTime = response as ConfigResponse & { server_time?: string };
	return response.cursor ?? withTime.server_time;
}

// Freshness signal stored alongside a cached payload so an out-of-band re-enrich
// (another device) that bumps `updated_at` without changing `enrichment_version`
// still busts the local cache. Stored as an untyped property on the payload row;
// Dexie persists arbitrary fields and the reader ignores unknown ones.
const PAYLOAD_FRESHNESS_KEY = '_synced_updated_at';
type CachedPayload = ArticlePayload & { [PAYLOAD_FRESHNESS_KEY]?: string };

/** Whether a cached payload is still fresh for the given server meta. */
function isPayloadFresh(
	cached: CachedPayload | undefined,
	meta: { enrichment_version: number; updated_at: string }
): boolean {
	if (!cached) return false;
	if (cached.enrichment_version !== meta.enrichment_version) return false;
	// A same-version re-enrich (other device) bumps updated_at but not the
	// version — compare the freshness signal so the stale payload is refetched.
	return cached[PAYLOAD_FRESHNESS_KEY] === meta.updated_at;
}

/** Parse an RFC3339/ISO timestamp to epoch ms; NaN sorts as oldest. */
function instant(ts: string | undefined): number {
	if (!ts) return Number.NEGATIVE_INFINITY;
	const ms = Date.parse(ts);
	return Number.isNaN(ms) ? Number.NEGATIVE_INFINITY : ms;
}

/**
 * Last-writer-wins comparison for progress timestamps. Compares parsed instants
 * rather than lexicographically: server timestamps can be RFC3339Nano while the
 * client emits millisecond ISO strings, and a raw string compare can invert the
 * true order across that precision mismatch.
 */
function isNewer(candidate: string | undefined, existing: string | undefined): boolean {
	return instant(candidate) > instant(existing);
}

// ---------------------------------------------------------------------------
// pull — server → local diff
// ---------------------------------------------------------------------------

/**
 * Fetch a delta from the server and apply it to the local IndexedDB.
 * - Upserts new / changed articles_meta.
 * - Removes articles deleted server-side — ONLY on a full (no-cursor) sync,
 *   where absence from the response truly means deletion. On a delta sync the
 *   response carries only changed records, so absence is not deletion.
 * - Upserts progress rows (LWW: keep whichever updated_at is newer).
 * - Updates settings singleton in sync_state.
 * - Advances the cursor to the server-returned `server_time`.
 * - For enriched articles whose cached payload is stale (version or updated_at
 *   changed) or absent, lazily fetches and caches the full payload.
 */
export async function pull(): Promise<void> {
	const state = await getSyncState();
	// Empty/undefined cursor → a full snapshot request (no ?since). Delete
	// reconciliation is only safe on this full request.
	const isFullSync = !state.cursor;
	addSyncBreadcrumb('pull start', { full: isFullSync });
	const response = await getConfig(state.cursor);

	// The session expired or was revoked server-side — drop it and stop. The
	// layout guard reacts to the cleared auth state and routes to /login.
	if (!response.auth?.authenticated) {
		await clearSession();
		return;
	}

	// The backend (Go) marshals empty slices as JSON `null`, so a delta sync that
	// changed nothing — or an empty library — arrives with `articles`/`progress`
	// as null. Coerce to arrays so the filter/map/iteration below never throws.
	const serverArticles = response.articles ?? [];
	const serverProgress = response.progress ?? [];
	const serverCollapsed = response.collapsed ?? [];
	const serverChats = response.chats ?? [];
	const serverVocab = response.vocab ?? [];

	// Set inside the transaction, announced after it commits: the in-memory
	// vocabulary snapshot must reload from rows that are already durable.
	let vocabChanged = false;

	await db.transaction(
		'rw',
		[
			db.articles_meta,
			db.articles_payload,
			db.progress,
			db.thread_collapse,
			db.article_chats,
			db.sync_state,
			db.outbox,
			db.vocab_entries
		],
		async () => {
			// --- articles_meta ---
			// Exclude articles that are pending deletion in the outbox — a concurrent
			// pull must not re-insert an article the user just deleted optimistically.
			const pendingDeletes = await db.outbox.where('kind').equals('delete_article').toArray();
			const pendingDeleteIds = new Set(pendingDeletes.map((e) => (e.payload as { id: string }).id));

			// Upsert server articles, skipping those pending local deletion.
			const articlesToUpsert = serverArticles.filter((a) => !pendingDeleteIds.has(a.id));
			await db.articles_meta.bulkPut(articlesToUpsert);

			// Remove articles that are no longer on the server — ONLY on a full sync.
			// On a delta sync the response is the set of *changed* records, so an
			// article's absence means "unchanged", not "deleted"; deleting on a delta
			// would wipe the whole untouched library.
			if (isFullSync) {
				const serverIds = new Set(serverArticles.map((a) => a.id));
				const localMetas = await db.articles_meta.toArray();
				// Only delete what was previously synced (not newly locally added
				// pending items, which are not yet on the server).
				const toDelete = localMetas
					.filter((a) => !serverIds.has(a.id) && !pendingDeleteIds.has(a.id))
					.map((a) => a.id);
				if (toDelete.length > 0) {
					await db.articles_meta.bulkDelete(toDelete);
					await db.articles_payload.bulkDelete(toDelete);
					// Per-article reading state goes with the article. Without this the
					// rows outlive every way of reaching them: an article deleted on
					// another device leaves its progress and folded branches behind
					// forever, since nothing else is keyed by a dead article id.
					await db.progress.bulkDelete(toDelete);
					await db.thread_collapse.bulkDelete(toDelete);
					await db.article_chats.bulkDelete(toDelete);
				}
			}

			// --- progress (LWW by parsed updated_at instant) ---
			for (const serverProg of serverProgress) {
				const local = await db.progress.get(serverProg.article_id);
				if (!local || isNewer(serverProg.updated_at, local.updated_at)) {
					await db.progress.put(serverProg);
				}
			}

			// --- folded comment branches (LWW, same rule as progress) ---
			for (const serverFold of serverCollapsed) {
				const local = await db.thread_collapse.get(serverFold.article_id);
				if (!local || isNewer(serverFold.updated_at, local.updated_at)) {
					await db.thread_collapse.put(serverFold);
				}
			}

			// --- article Q&A threads (LWW, empty messages slice clears thread) ---
			for (const serverChat of serverChats) {
				if (pendingDeleteIds.has(serverChat.article_id)) continue;
				const local = await db.article_chats.get(serverChat.article_id);
				if (!local || isNewer(serverChat.updated_at, local.updated_at)) {
					await db.article_chats.put({
						...serverChat,
						messages: serverChat.messages ?? []
					});
				}
			}

			// --- vocabulary (word cache, WORD-CACHE-ARCH.md §7.2) ---
			// Deletions are NEVER inferred from absence here, unlike articles above:
			// removals travel as explicit tombstones, so there is no full-sync
			// special case on either path. bulkPut makes a row re-sent at the
			// inclusive cursor boundary a no-op.
			if (serverVocab.length > 0) {
				const tombstoned = serverVocab.filter((v) => v.deleted_at);
				const alive = serverVocab.filter((v) => !v.deleted_at);
				if (alive.length > 0) await db.vocab_entries.bulkPut(alive);
				if (tombstoned.length > 0) {
					await db.vocab_entries.bulkDelete(tombstoned.map((v) => v.entry_key));
				}
				vocabChanged = true;
			}

			// --- settings + markdown.new budget + server info + cursor ---
			await updateSyncState({
				settings: response.settings,
				markdownBudget: response.markdown_budget,
				serverInfo: response.server_info,
				cursor: readCursor(response)
			});
		}
	);

	if (vocabChanged) notifyVocabChanged();

	// --- lazy payload fetch for enriched articles with a stale/absent cache ---
	// Run outside the transaction so we don't hold it open during network I/O.
	const enrichedMetas = serverArticles.filter((a) => a.status === 'enriched');
	for (const meta of enrichedMetas) {
		const cached = (await db.articles_payload.get(meta.id)) as CachedPayload | undefined;
		if (isPayloadFresh(cached, meta)) continue;

		// Swallow OfflineError mid-pull; the next pull will retry.
		try {
			// Cache-bust by updated_at so a re-enriched article (same
			// enrichment_version) is fetched fresh rather than served from the
			// immutable HTTP cache. Stamp the freshness signal so a later
			// out-of-band re-enrich (other device) is detected by isPayloadFresh.
			const payload = await apiGetArticle(meta.id, undefined, { version: meta.updated_at });
			const stamped: CachedPayload = { ...payload, [PAYLOAD_FRESHNESS_KEY]: meta.updated_at };
			await db.articles_payload.put(stamped);
		} catch (err) {
			if (err instanceof OfflineError) break; // stop trying; no network
			console.warn(`[sync] payload fetch failed for ${meta.id}`, err);
		}
	}
}

// ---------------------------------------------------------------------------
// flushOutbox — local → server (FIFO drain)
// ---------------------------------------------------------------------------

/**
 * A redacted, size-only summary of an outbox entry's payload for telemetry.
 * Never includes raw values — article text, URLs, and settings can be
 * sensitive — only the key set and the serialized byte size.
 */
function payloadSummary(entry: OutboxEntry): Record<string, unknown> {
	let bytes: number;
	try {
		bytes = JSON.stringify(entry.payload ?? null).length;
	} catch {
		bytes = -1;
	}
	const keys =
		entry.payload && typeof entry.payload === 'object'
			? Object.keys(entry.payload as Record<string, unknown>)
			: [];
	return { kind: entry.kind, payload_keys: keys, payload_bytes: bytes };
}

/**
 * Drain the outbox FIFO, sending each entry to the server.
 * - Stops on OfflineError (will retry on next sync).
 * - On 401: keeps the entry, clears the session, and stops.
 * - Drops entries that produce permanent 4xx errors (reports to Sentry first —
 *   this is irrecoverable user-write loss — then logs and deletes).
 * - On 5xx: keeps the entry and stops (reports to Sentry; a persistent 500 can
 *   otherwise wedge the whole outbox silently).
 * - LWW for progress: skip if a newer local progress row exists.
 */
export async function flushOutbox(): Promise<void> {
	// Read all pending entries in insertion order.
	const allEntries = await db.outbox.orderBy('id').toArray();

	// Lookup events are drained first, in batches, rather than one request each:
	// they are an independent, commutative, append-only stream with no ordering
	// relationship to progress / add_article / the rest, and a reading session
	// can queue dozens of them (WORD-CACHE-ARCH.md §7.1).
	const lookupEntries = allEntries.filter((e) => e.kind === 'lookup');
	if (lookupEntries.length > 0 && !(await flushLookups(lookupEntries))) return;

	const entries = allEntries.filter((e) => e.kind !== 'lookup');

	for (const entry of entries) {
		addSyncBreadcrumb('outbox dispatch', { id: entry.id, kind: entry.kind });
		try {
			await dispatchEntry(entry);
			// Success — remove from outbox.
			await db.outbox.delete(entry.id!);
		} catch (err) {
			if (err instanceof OfflineError) return; // stop; retry later

			if (err instanceof ApiError && err.status === 401) {
				// Session lost — keep the entry for after re-login and stop draining.
				await clearSession();
				return;
			}

			if (err instanceof ApiError && err.status === 429) {
				// Rate limited. Despite being a 4xx this is transient by definition —
				// the server asked us to slow down, not to give up — so the entry is
				// kept and the drain stops. Dropping it here would silently lose the
				// queued write (an added article, a saved word).
				console.warn(`[sync] rate limited at entry ${entry.id} (${entry.kind}); retrying later`);
				return;
			}

			if (err instanceof ApiError && err.status >= 400 && err.status < 500) {
				// Permanent client error — drop to avoid infinite retry. This is
				// irrecoverable loss of a queued write, so report it before deleting
				// (with a redacted, size-only payload summary — never the raw body).
				captureError(err, {
					area: 'sync',
					extra: { kind: entry.kind, http_status: err.status, ...payloadSummary(entry) }
				});
				console.error(
					`[sync] dropping outbox entry ${entry.id} (${entry.kind}): ${err.status}`,
					err.body
				);
				await db.outbox.delete(entry.id!);
				continue;
			}

			// Transient server error (5xx) — keep the entry and stop; will retry on
			// the next sync. A persistent 500 wedges the whole outbox, so surface it
			// to Sentry rather than only console.warn.
			if (err instanceof ApiError) {
				captureError(err, {
					area: 'sync',
					extra: { kind: entry.kind, http_status: err.status, ...payloadSummary(entry) }
				});
			}
			console.warn(`[sync] outbox flush stopped at entry ${entry.id} (${entry.kind})`, err);
			return;
		}
	}
}

/**
 * POST the queued lookup events in chunks and delete the ones that landed.
 *
 * Returns false when the drain should stop (offline, lost session, or a server
 * error) so the caller leaves the rest of the outbox for the next sync. The
 * endpoint is idempotent, so a batch that was delivered but whose response was
 * lost costs nothing on retry.
 */
async function flushLookups(entries: OutboxEntry[]): Promise<boolean> {
	for (let i = 0; i < entries.length; i += LOOKUP_BATCH_SIZE) {
		const chunk = entries.slice(i, i + LOOKUP_BATCH_SIZE);
		addSyncBreadcrumb('outbox lookups', { count: chunk.length });
		try {
			await saveLookups(chunk.map((e) => e.payload as LookupEvent));
			await db.outbox.bulkDelete(chunk.map((e) => e.id!));
		} catch (err) {
			if (err instanceof OfflineError) return false;

			if (err instanceof ApiError && err.status === 401) {
				await clearSession();
				return false;
			}

			if (err instanceof ApiError && err.status === 429) {
				// Transient by definition — keep the chunk and stop (see flushOutbox).
				console.warn('[sync] rate limited on a lookup batch; retrying later');
				return false;
			}

			if (err instanceof ApiError && err.status >= 400 && err.status < 500) {
				// Permanent rejection — drop the chunk rather than wedge the outbox
				// behind it. Losing lookups is acceptable (they are low-value
				// individually); a stuck outbox would block progress writes too.
				captureError(err, {
					area: 'sync',
					extra: { kind: 'lookup', http_status: err.status, batch: chunk.length }
				});
				await db.outbox.bulkDelete(chunk.map((e) => e.id!));
				continue;
			}

			if (err instanceof ApiError) {
				captureError(err, {
					area: 'sync',
					extra: { kind: 'lookup', http_status: err.status, batch: chunk.length }
				});
			}
			console.warn('[sync] lookup batch flush stopped', err);
			return false;
		}
	}
	return true;
}

/**
 * Fill in the translation of a manually saved term, or decide that the save
 * should go out without one.
 *
 * The failure policy is what makes this safe offline:
 * - offline / 5xx / 429 / 401 → rethrow, so flushOutbox keeps the entry and
 *   retries on the next sync. The word is never lost to a temporary problem.
 * - any other 4xx → the term itself is unacceptable to the server and retrying
 *   would loop forever, so the save proceeds UNTRANSLATED. Losing a translation
 *   is recoverable (delete the entry and save the word again); losing the save
 *   the user asked for is not.
 */
async function resolveManualTranslation(event: LookupEvent): Promise<LookupEvent> {
	if (event.translation !== '') return event;

	try {
		const result = await translateTerm({
			kind: event.kind,
			text: event.surface,
			lemma: event.lemma,
			context: event.context
		});
		return {
			...event,
			translation: result.translation,
			...(result.cefr_level ? { cefr_level: result.cefr_level } : {}),
			...(result.phrase_type ? { phrase_type: result.phrase_type } : {})
		};
	} catch (err) {
		if (err instanceof OfflineError) throw err;
		if (
			err instanceof ApiError &&
			(err.status >= 500 || err.status === 429 || err.status === 401)
		) {
			throw err;
		}
		captureError(err, {
			area: 'vocab',
			extra: { op: 'translateTerm', kind: event.kind, surface_len: event.surface.length }
		});
		return event;
	}
}

/** Dispatch a single outbox entry to the correct API call. */
async function dispatchEntry(entry: OutboxEntry): Promise<void> {
	switch (entry.kind) {
		case 'progress': {
			const p = entry.payload as { article_id: string } & ProgressUpdate;
			// LWW: compare parsed instants with the current local progress row.
			const local = await db.progress.get(p.article_id);
			if (local && isNewer(local.updated_at, p.updated_at)) return; // superseded
			await putProgress(p);
			return;
		}
		case 'collapse': {
			const tc = entry.payload as ThreadCollapse;
			// LWW against the local row: a fold made after this entry was queued
			// already carries the whole set, so the older entry is superseded.
			const local = await db.thread_collapse.get(tc.article_id);
			if (local && isNewer(local.updated_at, tc.updated_at)) return; // superseded
			await putThreadCollapse(tc);
			return;
		}
		case 'chat': {
			const chat = entry.payload as ArticleChat;
			const local = await db.article_chats.get(chat.article_id);
			if (local && isNewer(local.updated_at, chat.updated_at)) return; // superseded
			await putArticleChat(chat);
			return;
		}
		case 'settings': {
			const patch = entry.payload as SettingsPatch;
			const updated = await patchSettings(patch);
			await updateSyncState({ settings: updated });
			return;
		}
		case 'add_article': {
			const { url } = entry.payload as { url: string };
			await apiAddArticle(url);
			return;
		}
		case 'add_text': {
			const { text, title, url } = entry.payload as {
				text: string;
				title: string;
				url?: string;
			};
			await apiAddArticleText(text, title, url);
			return;
		}
		case 'delete_article': {
			const { id } = entry.payload as { id: string };
			await apiDeleteArticle(id);
			return;
		}
		case 'retry': {
			const { id } = entry.payload as { id: string };
			await apiRetryArticle(id);
			return;
		}
		case 'reenrich': {
			const { id, mode } = entry.payload as { id: string; mode: ReEnrichMode };
			await apiReEnrichArticle(id, mode);
			return;
		}
		case 'manual_lookup': {
			// A term the user saved deliberately. It has no translation yet (the
			// LLM never annotated it), so one is fetched first and written back
			// onto the event before it is recorded — see resolveManualTranslation
			// for what happens when that call fails.
			const queued = entry.payload as LookupEvent;
			const event = await resolveManualTranslation(queued);
			await saveLookups([event]);
			await applyTranslationLocally(event);
			// The reader may still be showing this word's popover, which was
			// resolved before the translation existed. Announcing the change is
			// what turns "Translating…" into the translation without a remount.
			notifyVocabChanged();
			return;
		}
		case 'vocab_delete': {
			const { entry_key } = entry.payload as { entry_key: string };
			await deleteVocabEntry(entry_key);
			return;
		}
		case 'pin': {
			const { id, pinned } = entry.payload as { id: string; pinned: boolean };
			await apiPinArticle(id, pinned);
			return;
		}
		default: {
			// Exhaustiveness guard — drop unknown kinds.
			const _exhaustive: never = entry.kind as never;
			console.error('[sync] unknown outbox kind', _exhaustive);
		}
	}
}

// ---------------------------------------------------------------------------
// sync — combined entry point (idempotent)
// ---------------------------------------------------------------------------

// Serialise sync runs. The enqueue* helpers and the sync-status store all call
// sync() directly, so two runs can overlap. Because the cursor is a full-list
// snapshot, pull() reconciles deletions by removing local articles absent from
// the server response. If an earlier pull holding a pre-add snapshot commits
// its transaction *after* a newer pull inserted the just-added article, that
// stale snapshot deletes the new article — the "added article doesn't appear
// until reload" bug. Chaining makes each flush+pull atomic w.r.t. other runs,
// so no pull ever commits against a stale snapshot.
let syncChain: Promise<void> = Promise.resolve();

/** Flush outbox then pull from server. Concurrent calls are serialised. */
export function sync(): Promise<void> {
	syncChain = syncChain.then(runSyncOnce, runSyncOnce);
	return syncChain;
}

async function runSyncOnce(): Promise<void> {
	await flushOutbox();
	await pull();
}

// ---------------------------------------------------------------------------
// Enqueue helpers — write to outbox + optimistic local update + trigger sync
// ---------------------------------------------------------------------------

/** Determine whether the browser currently considers itself online. */
function isOnline(): boolean {
	return typeof navigator === 'undefined' || navigator.onLine;
}

/**
 * Kick a sync when the network is there, ignoring the failure of a background
 * attempt. It is what the enqueue helpers below do after every write; callers
 * that queue an outbox entry themselves (the reader's manual vocabulary save)
 * use it so their write does not sit until the next scheduled sync.
 */
export function triggerSync(): void {
	if (isOnline()) sync().catch(console.warn);
}

/** Enqueue a progress update and optimistically update local db. */
export async function enqueueProgress(progress: Progress): Promise<void> {
	// Optimistic update. Write on newer-or-equal (parsed instants), so a same-
	// instant update from this device still applies.
	const local = await db.progress.get(progress.article_id);
	if (!local || !isNewer(local.updated_at, progress.updated_at)) {
		await db.progress.put(progress);
	}

	await enqueueOutbox('progress', {
		article_id: progress.article_id,
		position: progress.position,
		is_read: progress.is_read,
		updated_at: progress.updated_at
	});

	if (isOnline()) sync().catch(console.warn);
}

/**
 * Mark an article read/unread and reset the reading position to the start.
 * Marking read clears the position so a re-opened article starts fresh; the
 * library hides the progress bar for read articles regardless.
 */
export async function enqueueSetRead(articleId: string, isRead: boolean): Promise<void> {
	await enqueueProgress({
		article_id: articleId,
		position: 0,
		is_read: isRead,
		updated_at: new Date().toISOString()
	});
}

/** Reset reading progress for an article (position to start, clears read flag). */
export async function enqueueResetProgress(articleId: string): Promise<void> {
	await enqueueProgress({
		article_id: articleId,
		position: 0,
		is_read: false,
		updated_at: new Date().toISOString()
	});
}

/** Enqueue a settings patch and optimistically merge into sync_state.settings. */
export async function enqueueSettings(patch: SettingsPatch): Promise<void> {
	// Optimistic merge.
	const state = await getSyncState();
	if (state.settings) {
		await updateSyncState({
			settings: {
				...state.settings,
				...patch
			}
		});
	}

	await enqueueOutbox('settings', patch);

	if (isOnline()) sync().catch(console.warn);
}

/** Enqueue adding an article by URL. */
export async function enqueueAddArticle(url: string): Promise<void> {
	await enqueueOutbox('add_article', { url });
	if (isOnline()) sync().catch(console.warn);
}

/** Enqueue adding an article from pasted raw text (title and source URL optional). */
export async function enqueueAddArticleText(text: string, title = '', url = ''): Promise<void> {
	await enqueueOutbox('add_text', { text, title, url });
	if (isOnline()) sync().catch(console.warn);
}

/**
 * Enqueue the folded comment branches of an article and update the local row
 * optimistically. `collapsed` is the complete set, so an empty array means the
 * reader is fully unfolded.
 */
export async function enqueueThreadCollapse(articleId: string, collapsed: number[]): Promise<void> {
	const record: ThreadCollapse = {
		article_id: articleId,
		collapsed,
		updated_at: new Date().toISOString()
	};

	const local = await db.thread_collapse.get(articleId);
	if (!local || !isNewer(local.updated_at, record.updated_at)) {
		await db.thread_collapse.put(record);
	}

	await enqueueOutbox('collapse', {
		article_id: record.article_id,
		collapsed: record.collapsed,
		updated_at: record.updated_at
	});

	if (isOnline()) sync().catch(console.warn);
}

/** Enqueue deleting an article and optimistically remove it locally. */
export async function enqueueDelete(id: string): Promise<void> {
	// Optimistic delete. Everything keyed by the article id goes with it —
	// nothing can reach these rows once the article is gone, and the server
	// drops its own copies through the FK cascade.
	await db.articles_meta.delete(id);
	await db.articles_payload.delete(id);
	await db.progress.delete(id);
	await db.thread_collapse.delete(id);
	await db.article_chats.delete(id);

	await enqueueOutbox('delete_article', { id });

	if (isOnline()) sync().catch(console.warn);
}

/** Clear an article's Q&A conversation locally and queue LWW sync to the server. */
export async function enqueueClearChat(articleId: string): Promise<void> {
	const local = await db.article_chats.get(articleId);
	const localMs = local?.updated_at ? Date.parse(local.updated_at) : NaN;
	const stampMs = Number.isNaN(localMs) ? Date.now() : Math.max(Date.now(), localMs + 1000);
	const record: ArticleChat = {
		article_id: articleId,
		messages: [],
		updated_at: new Date(stampMs).toISOString()
	};

	await db.article_chats.put(record);
	await enqueueOutbox('chat', record);

	if (isOnline()) sync().catch(console.warn);
}

/**
 * Enqueue a stage-aware retry and optimistically reset the local status to the
 * queue state for the failed stage: enrich_failed re-enriches from `fetched`
 * (content is kept), everything else re-fetches from `queued`. The server routes
 * on whether the content is actually stored (which the local meta does not
 * carry), so a fetch_failed article that already has content resolves to
 * `fetched` there; the authoritative status is reconciled on the next sync.
 */
export async function enqueueRetry(id: string): Promise<void> {
	// Optimistic status update.
	const meta = await db.articles_meta.get(id);
	if (meta) {
		const status = meta.status === 'enrich_failed' ? 'fetched' : 'queued';
		await db.articles_meta.put({ ...meta, status });
	}

	await enqueueOutbox('retry', { id });

	if (isOnline()) sync().catch(console.warn);
}

/**
 * Enqueue a user-triggered re-enrichment and optimistically reflect the
 * processing state. `full` re-translates the whole article (status → fetched),
 * `topup` fills only the uncovered spans (status → topup_queued / enriching).
 *
 * The cached payload is deleted so the reader re-fetches the fresh translation
 * once it completes: the server keeps the same enrichment_version on a re-run,
 * so the version-based cache check in pull() would otherwise keep the stale
 * payload. The authoritative status is reconciled on the next sync.
 */
export async function enqueueReEnrich(id: string, mode: ReEnrichMode): Promise<void> {
	// Optimistic status update + cache-bust so the stale translation is not shown.
	const meta = await db.articles_meta.get(id);
	if (meta) {
		const status = mode === 'topup' ? 'enriching' : 'fetched';
		await db.articles_meta.put({ ...meta, status });
	}
	await db.articles_payload.delete(id);

	await enqueueOutbox('reenrich', { id, mode });

	if (isOnline()) sync().catch(console.warn);
}

/**
 * True while a re-enrich request for `id` is still queued (or in flight) in the
 * outbox — i.e. the server has NOT yet applied it.
 *
 * The reader's completion poll keys off `status === 'enriched'`, but until the
 * re-enrich request reaches the server the article is still in its PRE-re-enrich
 * `enriched` state. Completing on that snapshot shows the stale translation and a
 * stale coverage %. The poll must therefore treat `enriched` as "done" only once
 * this returns false: the outbox entry is dropped after `apiReEnrichArticle`
 * resolves, by which point the server has already moved the article out of
 * `enriched` (→ `fetched` / `topup_queued`), so any later `enriched` is fresh.
 */
export async function isReEnrichPending(id: string): Promise<boolean> {
	const entries = await db.outbox.where('kind').equals('reenrich').toArray();
	return entries.some((e) => (e.payload as { id: string }).id === id);
}

/**
 * Enqueue a pin/unpin toggle and optimistically update the local article meta.
 * The server stamps updated_at on the change, so the authoritative pinned state
 * is reconciled on the next pull. flushOutbox runs before pull in each sync(),
 * so the optimistic value is confirmed rather than overwritten in the online case.
 */
export async function enqueuePin(id: string, pinned: boolean): Promise<void> {
	// Optimistic update.
	const meta = await db.articles_meta.get(id);
	if (meta) {
		await db.articles_meta.put({ ...meta, pinned });
	}

	await enqueueOutbox('pin', { id, pinned });

	if (isOnline()) sync().catch(console.warn);
}
