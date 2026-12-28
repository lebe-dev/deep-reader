<script lang="ts">
	// Reader page — the core reading experience.
	// Spec §6 "Reader UI", §7 "Reading flow", §8 data model.
	//
	// Load strategy (spec §6):
	//   1. Check IndexedDB (articles_payload) — render immediately if cached.
	//   2. If missing and online → fetch from API, cache, render.
	//   3. If missing and offline → "unavailable offline" state.

	import { page } from '$app/state';
	import { browser } from '$app/environment';
	import { onDestroy } from 'svelte';
	import { liveQuery } from 'dexie';
	import { db, SYNC_STATE_ID } from '$lib/db';
	import { getArticle, ApiError } from '$lib/api';
	import {
		enqueueProgress,
		enqueueReEnrich,
		enqueueThreadCollapse,
		enqueueSetRead,
		enqueueResetProgress,
		isReEnrichPending
	} from '$lib/sync/engine';
	import { OfflineError } from '$lib/api';
	import type {
		ArticleMeta,
		ArticlePayload,
		LookupKind,
		Progress,
		ReEnrichMode,
		FontSize,
		LineHeight
	} from '$lib/types';
	import TokenRenderer from '$lib/components/reader/TokenRenderer.svelte';
	import WordPopover from '$lib/components/reader/WordPopover.svelte';
	import SentenceSheet from '$lib/components/reader/SentenceSheet.svelte';
	import SentenceMenu from '$lib/components/reader/SentenceMenu.svelte';
	import ArticleChatSheet from '$lib/components/reader/ArticleChatSheet.svelte';
	import {
		normalizeEnrichment,
		type PopoverContent,
		type SentenceMenuContent,
		type SentenceSheetContent
	} from '$lib/components/reader/reader-utils';
	import { scrollBehavior } from '$lib/a11y';
	import { captureError } from '$lib/sentry';
	import { captureLookup, resetCaptureSession, saveManualTerm } from '$lib/vocab/capture';
	import { triggerSync } from '$lib/sync/engine';
	import { syncStatus } from '$lib/sync/store.svelte';
	import { savedTermMessage } from '$lib/vocab/pending';
	import {
		applyLocalCapture,
		refreshVocab,
		vocabIndex as currentVocabIndex
	} from '$lib/vocab/store.svelte';
	import { emptyVocabIndex } from '$lib/vocab/overlay';
	import { readerFont, getReaderFontCss } from '$lib/reader-font.svelte';
	import { readerWidth, getReaderWidthRem } from '$lib/reader-width.svelte';
	import { readerMarks } from '$lib/reader-marks.svelte';
	import {
		readerFullscreen,
		enterReaderFullscreen,
		exitReaderFullscreen
	} from '$lib/reader-fullscreen.svelte';
	import {
		fontSizeRem,
		lineHeightMultiplier,
		DEFAULT_FONT_SIZE,
		DEFAULT_LINE_HEIGHT
	} from '$lib/reader-typography';
	import CoverageBadge from '$lib/components/CoverageBadge.svelte';
	import { isVideo } from '$lib/components/library/library-utils';
	import { Button, buttonVariants } from '$lib/components/ui/button';
	import { Badge } from '$lib/components/ui/badge';
	import { Skeleton } from '$lib/components/ui/skeleton';
	import * as DropdownMenu from '$lib/components/ui/dropdown-menu';
	import { toast } from 'svelte-sonner';
	import ExternalLinkIcon from '@lucide/svelte/icons/external-link';
	import WifiOffIcon from '@lucide/svelte/icons/wifi-off';
	import AlertCircleIcon from '@lucide/svelte/icons/circle-alert';
	import EllipsisIcon from '@lucide/svelte/icons/ellipsis';
	import Maximize2Icon from '@lucide/svelte/icons/maximize-2';
	import Minimize2Icon from '@lucide/svelte/icons/minimize-2';
	import ChevronDownIcon from '@lucide/svelte/icons/chevron-down';
	import LanguagesIcon from '@lucide/svelte/icons/languages';
	import ListPlusIcon from '@lucide/svelte/icons/list-plus';
	import LoaderCircleIcon from '@lucide/svelte/icons/loader-circle';
	import CheckCheckIcon from '@lucide/svelte/icons/check-check';
	import CircleIcon from '@lucide/svelte/icons/circle';
	import RotateCcwIcon from '@lucide/svelte/icons/rotate-ccw';
	import ArrowUpIcon from '@lucide/svelte/icons/arrow-up';
	import BotIcon from '@lucide/svelte/icons/bot';
	import GlobeIcon from '@lucide/svelte/icons/globe';
	import MessageSquareIcon from '@lucide/svelte/icons/message-square';
	import MessagesSquareIcon from '@lucide/svelte/icons/messages-square';
	import FileTextIcon from '@lucide/svelte/icons/file-text';
	import VideoIcon from '@lucide/svelte/icons/video';
	import PublishDialog from '$lib/components/library/PublishDialog.svelte';
	import { articleAgentJson, articleMarkdown } from '$lib/article-export';
	import CopyIcon from '@lucide/svelte/icons/copy';
	import BracesIcon from '@lucide/svelte/icons/braces';
	import Link2Icon from '@lucide/svelte/icons/link-2';

	// ---------------------------------------------------------------------------
	// Route param
	// ---------------------------------------------------------------------------

	const articleId = $derived(page.params.id);

	// ---------------------------------------------------------------------------
	// State
	// ---------------------------------------------------------------------------

	type LoadState = 'loading' | 'ready' | 'offline' | 'error' | 'not-enriched' | 'reenriching';

	let loadState: LoadState = $state('loading');
	let errorMessage: string | undefined = $state();
	// The mode of an in-flight re-enrichment, for the processing-state copy.
	let reEnrichMode: ReEnrichMode | undefined = $state();

	// Vocabulary (word cache). vocabAssist gates the reader overlay; capture runs
	// regardless so the vocabulary keeps accumulating and re-enabling is instant
	// (WORD-CACHE-ARCH.md §14).
	let vocabAssist = $state(true);
	let targetLang = $state('ru');
	let vocabVersion = $state(0);

	let meta: ArticleMeta | undefined = $state();
	let payload: ArticlePayload | undefined = $state();
	let progress: Progress | undefined = $state();
	let legacyReadBoundary: number | undefined = $state();
	// Folded comment branches of this thread, by author-line token index. Held
	// here rather than in the renderer because the state is persisted locally and
	// synced to the server, which is this page's job (as it is for progress).
	let collapsed: Set<number> = $state(new Set());

	// Live processing info for the "not ready yet" screen, refreshed by the poll
	// loop while an article is still being processed: the current pipeline stage
	// label and the sentence-coverage fraction (0→1) reached so far.
	let processingStage: string | undefined = $state();
	let processingCoverage = $state(0);
	const processingPercent = $derived(Math.round(processingCoverage * 100));

	// Publishing is offered only for a translated article: there is nothing to
	// put on a public page until enrichment has produced the sentence
	// translations the page is built from.
	const isEnriched = $derived((payload?.status ?? meta?.status) === 'enriched');
	let publishOpen = $state(false);

	// only allow http(s) source links to avoid javascript:/data: href injection
	const safeSourceUrl = $derived(
		meta?.source_url && /^https?:\/\//i.test(meta.source_url) ? meta.source_url : null
	);

	// The enrichment with all arrays guaranteed. The backend may send any of the
	// four arrays as JSON `null` (Go nil slices) — or omit the object entirely —
	// so normalise once here and let the renderer rely on the type contract.
	const enrichment = $derived(normalizeEnrichment(payload?.enrichment));

	// Enrichment completeness for the header indicator. The payload is the
	// authoritative source on this page (meta may be absent on a cold network load).
	const coverage = $derived(payload?.enrichment_coverage ?? null);

	// The overlay matcher. vocabVersion is read so a fresh capture rebuilds it;
	// with vocab_assist off it is empty and the reader renders exactly as it did
	// before this feature existed.
	const readerVocabIndex = $derived.by(() => {
		void vocabVersion;
		return vocabAssist ? currentVocabIndex() : emptyVocabIndex();
	});

	// Model that produced the enrichment, shown in the header so the reader can
	// tell which model they're reading. Empty until enriched.
	const llmModel = $derived(payload?.llm_model || meta?.llm_model || null);

	// Reader typography, driven by the synced Appearance settings. Applied to the
	// reader via CSS custom properties so font size / line spacing react live.
	let fontSize = $state<FontSize>(DEFAULT_FONT_SIZE);
	let lineHeight = $state<LineHeight>(DEFAULT_LINE_HEIGHT);
	const readerStyle = $derived(
		`--reader-font-size: ${fontSizeRem(fontSize)};` +
			` --reader-line-height: ${lineHeightMultiplier(lineHeight)};` +
			` font-family: ${getReaderFontCss(readerFont.value)}`
	);

	// Reading measure — constrains the column width to a comfortable line length.
	// Applied to the whole article column (header, body, glossary) so they align.
	const readerMeasureStyle = $derived(`max-width: ${getReaderWidthRem(readerWidth.value)}`);

	// Summary disclosure — collapsed by default; the user expands on demand.
	let summaryOpen = $state(false);

	// Popover / sheet state.
	let wordContent: PopoverContent | null = $state(null);
	let wordAnchor: HTMLElement | null = $state(null);
	let sentenceContent: SentenceSheetContent | null = $state(null);
	let sentenceMenu: SentenceMenuContent | null = $state(null);
	let sentenceMenuAnchor: HTMLElement | null = $state(null);
	let chatOpen = $state(false);
	let chatQuote: string | null = $state(null);
	let chatMessageCount = $state(0);

	// First token of a phrase being picked, or null when not picking one. Held
	// here rather than in TokenRenderer because this page owns both the menu that
	// starts the selection and the toast that explains it (WORD-CACHE-ARCH.md §18).
	let phraseAnchor: number | null = $state(null);

	// ---------------------------------------------------------------------------
	// Load article
	// ---------------------------------------------------------------------------

	function restoreProgress(saved: Progress | undefined, article: ArticlePayload) {
		progress = saved;
		legacyReadBoundary =
			saved && saved.read_boundary === undefined && saved.position > 0
				? article.tokens[saved.position]?.start
				: undefined;
	}

	async function loadArticle(id: string): Promise<void> {
		loadState = 'loading';
		errorMessage = undefined;
		payload = undefined;

		// Always try the local cache first.
		const cached = await db.articles_payload.get(id);
		const cachedMeta = await db.articles_meta.get(id);
		meta = cachedMeta;

		if (cached) {
			payload = cached;
			restoreProgress(await db.progress.get(id), cached);
			collapsed = await loadCollapsed(id);
			loadState = 'ready';
			return;
		}

		// Cache miss — need the network.
		if (!navigator.onLine) {
			loadState = 'offline';
			return;
		}

		try {
			// Cache-bust by updated_at so a re-enrich (same enrichment_version) is
			// fetched fresh rather than served from the immutable HTTP cache.
			const fetched = await getArticle(id, undefined, { version: cachedMeta?.updated_at });

			// Cache for offline use.
			await db.articles_payload.put(fetched);

			payload = fetched;
			restoreProgress(await db.progress.get(id), fetched);
			collapsed = await loadCollapsed(id);
			loadState = 'ready';
		} catch (err) {
			if (err instanceof OfflineError) {
				loadState = 'offline';
				return;
			}
			// A still-processing article comes back as 409 with the payload as its
			// body. Surface the live stage/coverage and poll until it's ready.
			const proc = processingPayloadFrom(err);
			if (proc) {
				processingStage = proc.progress_stage;
				processingCoverage = proc.enrichment_coverage ?? 0;
				loadState = 'not-enriched';
				startPolling(id);
				return;
			}
			// Genuine load failure (500, JSON.parse, unexpected error). Surface it to
			// the user AND report it — these are otherwise console-only and invisible
			// in production. Offline / 409-processing are handled above and excluded.
			captureError(err, { area: 'reader', extra: { article_id: id } });
			errorMessage = err instanceof Error ? err.message : String(err);
			loadState = 'error';
		}
	}

	// processingPayloadFrom extracts the article payload carried by a 409
	// "still processing" response (the getArticle endpoint returns the payload as
	// the 409 body). Returns null for any other error.
	function processingPayloadFrom(err: unknown): ArticlePayload | null {
		if (!(err instanceof ApiError) || err.status !== 409) return null;
		try {
			return JSON.parse(err.body) as ArticlePayload;
		} catch {
			return null;
		}
	}

	// ---------------------------------------------------------------------------
	// Re-enrich (improve translation) + auto-polling
	// ---------------------------------------------------------------------------

	// "Top up" only makes sense while some text is still uncovered.
	const canTopUp = $derived(coverage !== null && coverage < 1);

	const POLL_INTERVAL_MS = 4000;
	const POLL_TIMEOUT_MS = 5 * 60 * 1000;
	let pollTimer: ReturnType<typeof setTimeout> | undefined;

	function stopPolling() {
		if (pollTimer) {
			clearTimeout(pollTimer);
			pollTimer = undefined;
		}
	}

	// Poll the article until it is enriched again, then swap in the fresh payload.
	// Uses no-store to bypass the immutable HTTP cache on the enriched payload.
	function startPolling(id: string) {
		stopPolling();
		const startedAt = Date.now();

		const tick = async () => {
			pollTimer = undefined;
			if (id !== currentId) return; // navigated away
			if (!navigator.onLine) {
				pollTimer = setTimeout(tick, POLL_INTERVAL_MS);
				return;
			}
			try {
				// A re-enrich still queued in the outbox means the server has not yet
				// applied it, so it may still be serving the PRE-re-enrich `enriched`
				// snapshot. Checked BEFORE the fetch: once the request has drained the
				// server has already left `enriched`, so any `enriched` seen below is
				// the fresh result — never the stale one we'd otherwise complete on.
				const pending = await isReEnrichPending(id);
				const fetched = await getArticle(id, undefined, { noStore: true });
				if (fetched.status === 'enriched' && !pending) {
					await db.articles_payload.put(fetched);
					payload = fetched;
					restoreProgress(await db.progress.get(id), fetched);
					meta = (await db.articles_meta.get(id)) ?? meta;
					loadState = 'ready';
					reEnrichMode = undefined;
					return;
				}
				// Still processing (200 with a non-enriched status) — refresh the
				// live stage/coverage so the waiting screen advances. Skip while a
				// re-enrich is pending: the payload may still be the stale snapshot.
				if (!pending) {
					processingStage = fetched.progress_stage;
					processingCoverage = fetched.enrichment_coverage ?? 0;
				}
			} catch (err) {
				// 409 still carries the payload — refresh the live stage/coverage from
				// it. Offline / other errors are expected here; keep polling.
				const proc = processingPayloadFrom(err);
				if (proc) {
					processingStage = proc.progress_stage;
					processingCoverage = proc.enrichment_coverage ?? 0;
				}
			}
			if (id !== currentId) return;
			if (Date.now() - startedAt > POLL_TIMEOUT_MS) {
				errorMessage = 'Re-enrichment is taking longer than expected. Check back later.';
				loadState = 'error';
				reEnrichMode = undefined;
				return;
			}
			pollTimer = setTimeout(tick, POLL_INTERVAL_MS);
		};

		pollTimer = setTimeout(tick, POLL_INTERVAL_MS);
	}

	async function handleReEnrich(mode: ReEnrichMode) {
		if (!articleId) return;
		const id = articleId;
		loadState = 'reenriching';
		reEnrichMode = mode;
		try {
			await enqueueReEnrich(id, mode);
		} catch {
			toast.error('Failed to start re-enrichment.');
		}
		startPolling(id);
	}

	// ---------------------------------------------------------------------------
	// Progress tracking
	// ---------------------------------------------------------------------------

	const PROGRESS_DEBOUNCE_MS = 2000;

	let progressTimer: ReturnType<typeof setTimeout> | undefined;
	let progressWrite = Promise.resolve();
	let updatingReadStatus = false;

	function flushProgress() {
		if (!progressTimer) return;
		clearTimeout(progressTimer);
		progressTimer = undefined;
		void progressWrite.then(triggerSync);
	}

	function saveProgress(
		position: number,
		readBoundary = progress?.read_boundary ?? (legacyReadBoundary === undefined ? -1 : undefined)
	) {
		const id = currentId;
		if (!id || id !== articleId || updatingReadStatus || progress?.is_read) return;
		const previousTime = Date.parse(progress?.updated_at ?? '');
		const updated: Progress = {
			article_id: id,
			position,
			read_boundary: readBoundary,
			is_read: false,
			updated_at: new Date(Math.max(Date.now(), (previousTime || 0) + 1)).toISOString()
		};
		progress = updated;
		progressWrite = enqueueProgress(updated, false).catch(console.warn);
		clearTimeout(progressTimer);
		progressTimer = setTimeout(flushProgress, PROGRESS_DEBOUNCE_MS);
	}

	function handleProgress(tokenIndex: number) {
		if (tokenIndex > (progress?.position ?? 0)) saveProgress(tokenIndex);
	}

	function handleReadBoundary(boundary: number) {
		if (boundary > (progress?.read_boundary ?? -1)) saveProgress(progress?.position ?? 0, boundary);
	}

	// Whether this article is a comment thread, and so gets foldable branches.
	// The library metadata is consulted as well as the payload: a payload cached
	// before source_type existed carries no such field, and it is only refetched
	// when the article's updated_at changes — so reading the meta (which every
	// sync refreshes) is what makes the folds appear without re-adding the
	// article.
	const threaded = $derived((payload?.source_type ?? meta?.source_type) === 'comments');

	// Video transcripts are stored under the audio source type; records created
	// before that type existed are recognised by their YouTube domain.
	const video = $derived(meta ? isVideo(meta) : payload?.source_type === 'audio');

	/** Read the folded branches of an article from the local cache. */
	async function loadCollapsed(id: string): Promise<Set<number>> {
		const row = await db.thread_collapse.get(id);
		return new Set(row?.collapsed ?? []);
	}

	/**
	 * Fold or unfold one branch. The whole set is persisted — locally at once and
	 * through the outbox to the server — so a fold made offline survives and
	 * reaches the other devices on the next sync.
	 */
	function handleToggleCollapse(key: number) {
		const id = articleId;
		if (!id) return;
		const next = new Set(collapsed);
		if (!next.delete(key)) next.add(key);
		collapsed = next;
		enqueueThreadCollapse(id, [...next]).catch(console.warn);
	}

	async function handleToggleRead() {
		await updateReadStatus(!progress?.is_read);
	}

	async function handleResetProgress() {
		await updateReadStatus(false, true);
	}

	async function updateReadStatus(isRead: boolean, reset = false) {
		const id = articleId;
		if (!id || updatingReadStatus) return;
		updatingReadStatus = true;
		clearTimeout(progressTimer);
		progressTimer = undefined;
		try {
			await progressWrite;
			if (reset) await enqueueResetProgress(id);
			else await enqueueSetRead(id, isRead);
			const updated = await db.progress.get(id);
			if (id !== articleId) return;
			progress = updated;
			if (isRead) scrollToTop();
			toast(reset ? 'Reading progress reset.' : isRead ? 'Marked as read.' : 'Marked as unread.');
		} catch {
			toast.error(reset ? 'Failed to reset progress.' : 'Failed to update read status.');
		} finally {
			updatingReadStatus = false;
		}
	}

	// ---------------------------------------------------------------------------
	// Fullscreen toggle
	// ---------------------------------------------------------------------------

	function toggleFullscreen() {
		if (readerFullscreen.active) {
			exitReaderFullscreen();
		} else {
			enterReaderFullscreen();
		}
	}

	function scrollToTop() {
		window.scrollTo({ top: 0, behavior: scrollBehavior() });
	}

	// ---------------------------------------------------------------------------
	// Popover / sheet handlers
	// ---------------------------------------------------------------------------

	function handleWordClick(
		content: PopoverContent | null,
		anchor: HTMLElement | null,
		refresh = false
	) {
		// Close the sentence sheet / menu when opening a word popover.
		if (content !== null) {
			sentenceContent = null;
			closeSentenceMenu();

			// Record the lookup. Fire-and-forget on purpose: a capture failure must
			// never break the popover the user is looking at. Taps on overlay words
			// are captured too — re-encountering a known word is exactly the signal
			// the count measures.
			if (!refresh && payload && currentId) {
				void captureLookup({
					articleId: currentId,
					articleTitle: meta?.title ?? '',
					content,
					tokens: payload.tokens,
					originalText: payload.original_text,
					enrichment,
					targetLang
				}).then(async (event) => {
					if (event && (await applyLocalCapture(event))) vocabVersion++;
				});
			}
		}
		wordContent = content;
		wordAnchor = anchor;
	}

	function handleSentenceSelect(content: SentenceSheetContent | null) {
		// Close word popover when opening sentence sheet.
		if (content !== null) {
			wordContent = null;
			wordAnchor = null;
			closeSentenceMenu();
		}
		sentenceContent = content;
	}

	function handleSentenceMenu(content: SentenceMenuContent | null, anchor: HTMLElement | null) {
		// Opening the menu supersedes any open word popover / sentence sheet.
		if (content !== null) {
			wordContent = null;
			wordAnchor = null;
			sentenceContent = null;
		}
		sentenceMenu = content;
		sentenceMenuAnchor = anchor;
	}

	async function handleSentenceCopy(text: string) {
		closeSentenceMenu();
		try {
			await navigator.clipboard.writeText(text);
			toast('Sentence copied to clipboard.');
		} catch {
			toast.error('Could not copy the sentence.');
		}
	}

	// ---------------------------------------------------------------------------
	// Copy formats
	// ---------------------------------------------------------------------------

	async function handleCopySourceUrl() {
		if (!safeSourceUrl) return;
		try {
			await navigator.clipboard.writeText(safeSourceUrl);
			toast('Original link copied to clipboard.');
		} catch {
			toast.error('Could not copy the link.');
		}
	}

	async function handleCopyMarkdown() {
		if (!payload) return;
		try {
			await navigator.clipboard.writeText(articleMarkdown(meta, payload));
			toast('Article copied as Markdown.');
		} catch {
			toast.error('Could not copy the article.');
		}
	}

	async function handleCopyForAgent() {
		if (!payload) return;
		try {
			await navigator.clipboard.writeText(articleAgentJson(meta, payload, progress));
			toast('Article copied for an agent.');
		} catch {
			toast.error('Could not copy the article.');
		}
	}

	// ---------------------------------------------------------------------------
	// Manual vocabulary saving (WORD-CACHE-ARCH.md §18)
	// ---------------------------------------------------------------------------

	/**
	 * Save a token range to the vocabulary and show what happened.
	 *
	 * The save is recorded locally first — offline included — so the word joins
	 * the overlay at once; its translation is fetched by the outbox drain, which
	 * is why the toast promises it rather than showing it. triggerSync starts
	 * that drain immediately when there is a network.
	 */
	async function saveTerm(kind: LookupKind, startIndex: number, endIndex: number) {
		if (!payload || !currentId) return;

		const result = await saveManualTerm({
			articleId: currentId,
			articleTitle: meta?.title ?? '',
			kind,
			startIndex,
			endIndex,
			tokens: payload.tokens,
			originalText: payload.original_text,
			enrichment,
			targetLang
		});

		if (result.status === 'rejected') {
			toast.error('Could not save that.');
			return;
		}
		if (result.status === 'duplicate') return;
		if (await applyLocalCapture(result.event)) vocabVersion++;

		// The save itself is already durable at this point — it went to the outbox
		// before any network was involved — so the toast leads with that and only
		// then says where the translation stands (WORD-CACHE-ARCH.md §18.3).
		const translated = result.event.translation !== '';
		toast(savedTermMessage(result.event.surface, translated, syncStatus.online));
		if (!translated) triggerSync();
	}

	function handleSaveWord(content: SentenceMenuContent) {
		closeSentenceMenu();
		void saveTerm('word', content.tokenIndex, content.tokenIndex);
	}

	function handleSavePhrase(content: SentenceMenuContent) {
		closeSentenceMenu();
		phraseAnchor = content.tokenIndex;
		toast('Tap the last word of the phrase.', {
			duration: 8000,
			action: { label: 'Cancel', onClick: () => (phraseAnchor = null) }
		});
	}

	/**
	 * Complete a phrase selection. Tapping the anchor again cancels — the same
	 * gesture that started the selection undoes it, so there is no way to get
	 * stuck in the mode without a visible escape.
	 */
	function handlePhraseSelect(tokenIndex: number | null) {
		const anchor = phraseAnchor;
		phraseAnchor = null;
		if (anchor === null || tokenIndex === null || tokenIndex === anchor) return;
		void saveTerm('phrase', Math.min(anchor, tokenIndex), Math.max(anchor, tokenIndex));
	}

	function handleSentenceTranslate(content: SentenceMenuContent) {
		closeSentenceMenu();
		handleSentenceSelect({
			kind: 'sentence',
			original: content.original,
			translation: content.translation
		});
	}

	function openArticleChat(quote?: string) {
		closeWordPopover();
		closeSentenceSheet();
		closeSentenceMenu();
		if (quote !== undefined) {
			chatQuote = quote.trim() || null;
		}
		chatOpen = true;
	}

	function handleSentenceAsk(content: SentenceMenuContent) {
		const quote = (content.quote ?? content.original).trim();
		openArticleChat(quote);
	}

	function closeWordPopover() {
		wordContent = null;
		wordAnchor = null;
	}

	function closeSentenceSheet() {
		sentenceContent = null;
	}

	function closeSentenceMenu() {
		sentenceMenu = null;
		sentenceMenuAnchor = null;
	}

	// ---------------------------------------------------------------------------
	// Lifecycle
	// ---------------------------------------------------------------------------

	let currentId: string | undefined;

	$effect(() => {
		if (!browser) return;
		const id = articleId;
		if (!id || id === currentId) return;
		flushProgress();
		closeWordPopover();
		currentId = id;
		stopPolling();
		reEnrichMode = undefined;
		chatOpen = false;
		chatQuote = null;
		// Per-page capture dedup: the same position in a NEW article is a new
		// occurrence, so the set must not leak across articles.
		resetCaptureSession();
		void refreshVocab().then(() => vocabVersion++);
		loadArticle(id).catch(console.error);
	});

	// Track the synced reader typography so size/spacing changes apply live.
	$effect(() => {
		if (!browser) return;
		const sub = liveQuery(() => db.sync_state.get(SYNC_STATE_ID)).subscribe({
			next(state) {
				if (state?.settings?.font_size) fontSize = state.settings.font_size;
				if (state?.settings?.line_height) lineHeight = state.settings.line_height;
				// vocab_assist gates the overlay AND the LLM exclusion together; a
				// server that predates the field sends undefined, which reads as
				// the documented default (on).
				vocabAssist = state?.settings?.vocab_assist ?? true;
				if (state?.settings?.target_language) targetLang = state.settings.target_language;
			},
			error(err) {
				console.error('[reader] sync_state liveQuery error', err);
				captureError(err, { area: 'reader', extra: { query: 'sync_state' } });
			}
		});
		return () => sub.unsubscribe();
	});

	$effect(() => {
		if (!browser || !articleId) {
			chatMessageCount = 0;
			return;
		}
		const id = articleId;
		const sub = liveQuery(() => db.article_chats.get(id)).subscribe({
			next(chat) {
				chatMessageCount = chat?.messages.length ?? 0;
			},
			error(err) {
				console.error('[reader] article_chats liveQuery error', err);
			}
		});
		return () => sub.unsubscribe();
	});

	onDestroy(stopPolling);
	onDestroy(flushProgress);
	// Immersive mode is reader-only; leave it when navigating away.
	onDestroy(exitReaderFullscreen);
</script>

<svelte:head>
	<title>{meta?.title ?? 'Article'} — Deep Reader</title>
</svelte:head>

<!-- Word/phrase popover -->
<WordPopover
	content={wordContent}
	anchorEl={wordAnchor}
	lang={targetLang}
	onclose={closeWordPopover}
/>

<!-- Sentence sheet -->
<SentenceSheet content={sentenceContent} lang={targetLang} onclose={closeSentenceSheet} />

<!-- Sentence long-press action menu -->
<SentenceMenu
	content={sentenceMenu}
	anchorEl={sentenceMenuAnchor}
	oncopy={handleSentenceCopy}
	ontranslate={handleSentenceTranslate}
	onsaveword={handleSaveWord}
	onsavephrase={handleSavePhrase}
	onask={handleSentenceAsk}
	onclose={closeSentenceMenu}
/>

<ArticleChatSheet
	bind:open={chatOpen}
	articleId={articleId ?? ''}
	articleTitle={meta?.title ?? ''}
	pendingQuote={chatQuote}
	lang={targetLang}
	onDismissQuote={() => (chatQuote = null)}
/>

{#if loadState === 'loading'}
	<!-- Skeleton loader -->
	<div class="flex flex-col gap-4 py-4">
		<Skeleton class="h-8 w-3/4 rounded" />
		<Skeleton class="h-4 w-1/3 rounded" />
		<div class="mt-4 flex flex-col gap-3">
			{#each { length: 8 } as _}
				<Skeleton class="h-4 w-full rounded" />
			{/each}
			<Skeleton class="h-4 w-2/3 rounded" />
		</div>
	</div>
{:else if loadState === 'offline'}
	<div class="flex flex-col items-center gap-4 py-16 text-center">
		<WifiOffIcon class="text-muted-foreground size-12" />
		<h2 class="text-lg font-semibold">Unavailable offline</h2>
		<p class="text-muted-foreground max-w-xs text-sm">
			This article hasn't been cached yet. Connect to the internet to load it.
		</p>
		<Button variant="outline" href="/">Back to library</Button>
	</div>
{:else if loadState === 'not-enriched'}
	<div class="flex flex-col items-center gap-4 py-16 text-center">
		<LoaderCircleIcon class="text-primary size-12 animate-spin" />
		<h2 class="text-lg font-semibold">{processingStage?.trim() || 'Processing…'}</h2>
		<p class="text-muted-foreground max-w-xs text-sm">
			This article is still being processed. The page updates automatically when it's ready.
		</p>
		{#if processingPercent > 0}
			<div class="w-full max-w-xs">
				<div class="text-muted-foreground mb-1.5 text-right text-xs tabular-nums">
					{processingPercent}%
				</div>
				<div
					class="bg-muted h-1.5 w-full overflow-hidden rounded-full"
					role="progressbar"
					aria-valuenow={processingPercent}
					aria-valuemin={0}
					aria-valuemax={100}
					aria-label="Processing progress"
				>
					<div
						class="bg-primary h-full rounded-full transition-[width] duration-500"
						style="width: {processingPercent}%"
					></div>
				</div>
			</div>
		{/if}
		<Button variant="outline" href="/">Back to library</Button>
	</div>
{:else if loadState === 'reenriching'}
	<div class="flex flex-col items-center gap-4 py-16 text-center">
		<LoaderCircleIcon class="text-primary size-12 animate-spin" />
		<h2 class="text-lg font-semibold">
			{reEnrichMode === 'topup' ? 'Filling in missing translation…' : 'Re-translating…'}
		</h2>
		<p class="text-muted-foreground max-w-xs text-sm">
			This usually takes a moment. The page updates automatically when it's ready.
		</p>
		<Button variant="outline" href="/">Back to library</Button>
	</div>
{:else if loadState === 'error'}
	<div class="flex flex-col items-center gap-4 py-16 text-center">
		<AlertCircleIcon class="text-destructive size-12" />
		<h2 class="text-lg font-semibold">Failed to load</h2>
		{#if errorMessage}
			<p class="text-muted-foreground max-w-xs font-mono text-sm">{errorMessage}</p>
		{/if}
		<Button variant="outline" href="/">Back to library</Button>
	</div>
{:else if loadState === 'ready' && payload}
	<!-- Reading column — constrained to a comfortable line length and centered. -->
	<div class="mx-auto w-full" style={readerMeasureStyle}>
		<!-- Article header -->
		<div class="relative mb-6 flex flex-col gap-3">
			<div class="flex items-start justify-between gap-3">
				<h1
					class="text-2xl leading-snug font-semibold sm:text-3xl"
					style="font-family: {getReaderFontCss(readerFont.value)}"
				>
					{meta?.title ?? 'Article'}
				</h1>
				<div class="flex shrink-0 items-center gap-0.5">
					<Button
						variant="ghost"
						size="icon"
						class="relative shrink-0"
						onclick={() => openArticleChat()}
						aria-label="Ask about article"
						title="Ask about article"
					>
						<MessageSquareIcon class="text-muted-foreground size-5" />
						{#if chatMessageCount > 0}
							<span
								class="bg-primary absolute top-1.5 right-1.5 size-2 rounded-full"
								aria-hidden="true"
							></span>
						{/if}
					</Button>
					<Button
						variant="ghost"
						size="icon"
						class="shrink-0"
						onclick={toggleFullscreen}
						aria-label={readerFullscreen.active ? 'Exit fullscreen reading' : 'Fullscreen reading'}
						title={readerFullscreen.active ? 'Exit fullscreen reading' : 'Fullscreen reading'}
					>
						{#if readerFullscreen.active}
							<Minimize2Icon class="text-muted-foreground size-5" />
						{:else}
							<Maximize2Icon class="text-muted-foreground size-5" />
						{/if}
					</Button>
				</div>
			</div>

			<div class="text-muted-foreground flex flex-wrap items-center gap-2 text-sm">
				{#if threaded}
					<span
						class="inline-flex shrink-0 items-center"
						title="Discussion"
						aria-label="Discussion"
					>
						<MessagesSquareIcon class="size-3.5" />
					</span>
				{:else if video}
					<span
						class="inline-flex shrink-0 items-center"
						title="Video transcript"
						aria-label="Video transcript"
					>
						<VideoIcon class="size-3.5" />
					</span>
				{:else}
					<span class="inline-flex shrink-0 items-center" title="Article" aria-label="Article">
						<FileTextIcon class="size-3.5" />
					</span>
				{/if}
				{#if meta?.author}
					<span>{meta.author}</span>
					<span aria-hidden="true">·</span>
				{/if}
				{#if meta?.source_domain && safeSourceUrl}
					<a
						href={safeSourceUrl}
						target="_blank"
						rel="noopener noreferrer"
						class="hover:text-foreground inline-flex items-center gap-1 transition-colors"
					>
						{meta.source_domain}
						<ExternalLinkIcon class="size-3" />
					</a>
				{/if}
				{#if meta?.public_url}
					<!-- Published: the globe opens the public page. target="_blank" is the
						 same affordance the source link uses — a new tab on the desktop,
						 the system browser inside the Capacitor app. -->
					<a
						href={meta.public_url}
						target="_blank"
						rel="noopener noreferrer"
						class="hover:text-foreground inline-flex items-center gap-1 transition-colors"
						title="Open the public page"
						aria-label="Open the public page"
					>
						<GlobeIcon class="size-3.5" />
					</a>
				{/if}
				{#if coverage !== null}
					<CoverageBadge {coverage} showLabel />
				{/if}
				{#if llmModel}
					<span aria-hidden="true">·</span>
					<span class="inline-flex items-center gap-1" title="Process with LLM">
						<BotIcon class="size-3.5" />
						<span class="font-mono text-xs">{llmModel}</span>
					</span>
				{/if}
				<DropdownMenu.Root>
					<DropdownMenu.Trigger
						class={buttonVariants({ variant: 'ghost', size: 'icon-sm' })}
						title="Article options"
						aria-label="Article options"
					>
						<EllipsisIcon class="size-4" />
					</DropdownMenu.Trigger>
					<DropdownMenu.Content align="start" class="w-60">
						<DropdownMenu.Label>Improve translation</DropdownMenu.Label>
						<DropdownMenu.Separator />
						<DropdownMenu.Item onSelect={() => handleReEnrich('full')}>
							<LanguagesIcon class="size-4" />
							Re-translate from scratch
						</DropdownMenu.Item>
						<DropdownMenu.Item onSelect={() => handleReEnrich('topup')} disabled={!canTopUp}>
							<ListPlusIcon class="size-4" />
							Fill in missing parts
						</DropdownMenu.Item>
						<DropdownMenu.Separator />
						<DropdownMenu.Label>Reading</DropdownMenu.Label>
						<DropdownMenu.Item onSelect={() => openArticleChat()}>
							<MessageSquareIcon class="size-4" />
							Ask about article…
						</DropdownMenu.Item>
						<DropdownMenu.Item onSelect={handleToggleRead}>
							{#if progress?.is_read}
								<CircleIcon class="size-4" />
								Mark as unread
							{:else}
								<CheckCheckIcon class="size-4" />
								Mark as read
							{/if}
						</DropdownMenu.Item>
						{#if progress?.is_read || (progress?.position ?? 0) > 0 || (progress?.read_boundary ?? -1) >= 0}
							<DropdownMenu.Item onSelect={handleResetProgress}>
								<RotateCcwIcon class="size-4" />
								Reset reading progress
							</DropdownMenu.Item>
						{/if}
						<DropdownMenu.Separator />
						<DropdownMenu.Label>Copy</DropdownMenu.Label>
						{#if safeSourceUrl}
							<DropdownMenu.Item onSelect={handleCopySourceUrl}>
								<Link2Icon class="size-4" />
								Copy original link
							</DropdownMenu.Item>
						{/if}
						<DropdownMenu.Item onSelect={handleCopyMarkdown}>
							<CopyIcon class="size-4" />
							Copy as Markdown
						</DropdownMenu.Item>
						<DropdownMenu.Item onSelect={handleCopyForAgent}>
							<BracesIcon class="size-4" />
							Copy for agent
						</DropdownMenu.Item>
						{#if isEnriched}
							<DropdownMenu.Separator />
							<DropdownMenu.Label>Sharing</DropdownMenu.Label>
							<DropdownMenu.Item onSelect={() => (publishOpen = true)}>
								<GlobeIcon class="size-4" />
								{meta?.public_url ? 'Public link' : 'Publish…'}
							</DropdownMenu.Item>
						{/if}
					</DropdownMenu.Content>
				</DropdownMenu.Root>
				{#if progress?.is_read}
					<Badge variant="secondary" class="ml-auto text-xs">Read</Badge>
				{/if}
			</div>
		</div>

		<!-- Summary (if any) — collapsed by default, toggled by the header. -->
		{#if payload.summary}
			<div class="bg-muted/40 mb-6 rounded-lg border">
				<button
					type="button"
					onclick={() => (summaryOpen = !summaryOpen)}
					aria-expanded={summaryOpen}
					class="text-muted-foreground flex w-full items-center justify-between gap-2 p-4 text-xs font-semibold tracking-wide uppercase opacity-60 transition-opacity hover:opacity-100"
				>
					Summary
					<ChevronDownIcon class="size-4 transition-transform {summaryOpen ? 'rotate-180' : ''}" />
				</button>
				{#if summaryOpen}
					<p class="px-4 pb-4 text-sm leading-relaxed">{payload.summary}</p>
				{/if}
			</div>
		{/if}

		<!-- Token renderer -->
		<div style={readerStyle} class:reader-marks-hidden={!readerMarks.show}>
			<TokenRenderer
				tokens={payload.tokens}
				originalText={payload.original_text}
				{enrichment}
				format={payload.content_format}
				initialPosition={progress?.position ?? 0}
				vocabIndex={readerVocabIndex}
				activePopover={wordContent}
				sentenceRange={sentenceMenu?.sentenceRange ?? null}
				onProgress={handleProgress}
				readBoundary={progress?.read_boundary ?? legacyReadBoundary}
				isRead={progress?.is_read ?? false}
				onReadBoundary={handleReadBoundary}
				onWordClick={handleWordClick}
				onSentenceMenu={handleSentenceMenu}
				{phraseAnchor}
				onPhraseSelect={handlePhraseSelect}
				{threaded}
				{collapsed}
				onToggleCollapse={handleToggleCollapse}
			/>
		</div>

		<!-- Glossary (if any) -->
		{#if enrichment.glossary.length > 0}
			<div class="mt-10 border-t pt-6">
				<h2 class="mb-4 text-sm font-semibold tracking-wide uppercase opacity-60">Glossary</h2>
				<dl class="flex flex-col gap-4">
					{#each enrichment.glossary as item (item.term)}
						<div class="flex flex-col gap-0.5">
							<dt class="text-sm font-semibold">{item.term}</dt>
							<!-- The definition is written in the target language; tagging it
								 keeps a screen reader from reading it with an English voice. -->
							<dd class="text-muted-foreground text-sm leading-relaxed" lang={targetLang}>
								{item.definition}
							</dd>
						</div>
					{/each}
				</dl>
			</div>
		{/if}

		<!-- End-of-article actions: "mark as read" (only while still unread; the
			 dropdown menu above covers the reverse and reset) and "back to top". -->
		<div class="mt-10 flex justify-center gap-3 border-t pt-6">
			{#if !progress?.is_read}
				<Button variant="outline" onclick={handleToggleRead} class="gap-2">
					<CheckCheckIcon class="size-4" />
					Mark as read
				</Button>
			{/if}
			<Button variant="outline" onclick={scrollToTop} class="gap-2">
				<ArrowUpIcon class="size-4" />
				Back to top
			</Button>
		</div>
	</div>
{/if}

<!-- Publish / manage the article's public link. Mounted unconditionally so the
	 dialog survives the menu closing; it loads the current link when opened. -->
<PublishDialog
	bind:open={publishOpen}
	articleId={articleId ?? ''}
	articleTitle={meta?.title ?? ''}
	articleSummary={meta?.summary ?? payload?.summary ?? ''}
	onChange={(publication) => {
		// Reflect the change in the header immediately; publishing bumps the
		// article's updated_at server-side, so the next delta sync persists it.
		if (meta) meta = { ...meta, public_url: publication?.url };
	}}
/>
