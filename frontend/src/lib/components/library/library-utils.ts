// Pure helpers for the library view: reading-progress percentage and the
// pinned-first / unread-first ordering. Kept framework-agnostic so they can be
// unit-tested without IndexedDB or a DOM (see library-utils.test.ts).
//
// Named exports only; no default export.

import type { ArticleMeta } from '$lib/types';

/**
 * Reading-progress percentage [0,100] for the furthest-seen token `position`
 * (0-based index, as persisted in Progress.position) within an article of
 * `tokenCount` tokens. Returns 0 when the token count is unknown/zero, and
 * clamps an out-of-range position to the [0,100] band.
 *
 * `position` is the furthest token index the reader has scrolled past, so the
 * count of tokens seen is `position + 1`; at the last token this yields 100%.
 */
export function readingProgressPercent(position: number, tokenCount: number): number {
	if (tokenCount <= 0 || position < 0) return 0;
	const seen = Math.min(position + 1, tokenCount);
	return Math.min(100, Math.max(0, Math.round((seen / tokenCount) * 100)));
}

function isProcessing(status: ArticleMeta['status']): boolean {
	return (
		status === 'queued' || status === 'fetching' || status === 'fetched' || status === 'enriching'
	);
}

/**
 * Comparator ordering the library: in-progress articles first, then pinned,
 * then unread before read. Articles that compare equal keep their incoming
 * relative order (the caller pre-sorts by created_at descending), so newest
 * stays first within each group. `readSet` holds the ids of articles marked read.
 */
export function compareLibrary(a: ArticleMeta, b: ArticleMeta, readSet: Set<string>): number {
	const processingDiff = (isProcessing(b.status) ? 1 : 0) - (isProcessing(a.status) ? 1 : 0);
	if (processingDiff !== 0) return processingDiff;

	const pinnedDiff = (b.pinned ? 1 : 0) - (a.pinned ? 1 : 0);
	if (pinnedDiff !== 0) return pinnedDiff;

	const aRead = readSet.has(a.id) ? 1 : 0;
	const bRead = readSet.has(b.id) ? 1 : 0;
	return aRead - bRead;
}

/**
 * Return a new array ordered for the library view. The input should already be
 * sorted by created_at descending; this applies the pinned-first / unread-first
 * grouping on top with a stable sort.
 */
export function sortLibrary(articles: ArticleMeta[], readSet: Set<string>): ArticleMeta[] {
	return [...articles].sort((a, b) => compareLibrary(a, b, readSet));
}

/**
 * Which slice of the library the user is looking at. `'all'` is the default;
 * the switch is only offered once the library actually holds content of more
 * than one kind.
 */
export type LibraryFilter = 'all' | 'articles' | 'discussions' | 'videos';

/**
 * Whether the record is a comment thread rather than an article. The field is
 * optional on the wire (and absent on everything ingested before comment
 * sources existed), so anything that is not explicitly a thread is an article.
 */
export function isDiscussion(article: ArticleMeta): boolean {
	return article.source_type === 'comments';
}

const VIDEO_HOSTS = new Set([
	'youtu.be',
	'youtube.com',
	'www.youtube.com',
	'm.youtube.com',
	'music.youtube.com'
]);

export function isYouTubeVideoUrl(raw: string): boolean {
	let url: URL;
	try {
		url = new URL(raw.trim());
	} catch {
		return false;
	}
	if (
		(url.protocol !== 'http:' && url.protocol !== 'https:') ||
		url.port ||
		url.username ||
		!VIDEO_HOSTS.has(url.hostname.toLowerCase())
	)
		return false;
	const parts = url.pathname.split('/').filter(Boolean);
	let id = '';
	if (url.hostname.toLowerCase() === 'youtu.be' && parts.length === 1) id = parts[0];
	else if (parts.length === 1 && parts[0] === 'watch') id = url.searchParams.get('v') ?? '';
	else if (parts.length === 2 && ['shorts', 'live', 'embed', 'v', 'e'].includes(parts[0]))
		id = parts[1];
	return /^[A-Za-z0-9_-]{11}$/.test(id);
}

/**
 * Whether the domain belongs to YouTube. Transcripts produced before the
 * `audio` source type existed were saved as ordinary articles, so the domain
 * is what still identifies them.
 */
function isVideoDomain(domain: string): boolean {
	return VIDEO_HOSTS.has(domain.trim().toLowerCase());
}

/**
 * Whether the record is a video transcript. YouTube transcripts are stored
 * under the `audio` source type, but records saved before that type existed
 * are still marked as articles and are recognised by their source domain.
 */
export function isVideo(article: ArticleMeta): boolean {
	return article.source_type === 'audio' || isVideoDomain(article.source_domain);
}

/** Apply the library filter. `'all'` returns the input array unchanged. */
export function filterLibrary(
	articles: ArticleMeta[],
	filter: LibraryFilter,
	titleQuery = ''
): ArticleMeta[] {
	let byType = articles;
	if (filter === 'discussions') byType = articles.filter(isDiscussion);
	if (filter === 'videos') byType = articles.filter(isVideo);
	if (filter === 'articles') byType = articles.filter((a) => !isDiscussion(a) && !isVideo(a));

	const query = titleQuery.trim().toLowerCase();
	if (!query) return byType;
	return byType.filter(
		(article) => article.status === 'enriched' && article.title.toLowerCase().includes(query)
	);
}
