import { describe, it, expect } from 'vitest';
import type { ArticleMeta } from '$lib/types';
import {
	readingProgressPercent,
	compareLibrary,
	sortLibrary,
	isDiscussion,
	isVideo,
	isYouTubeVideoUrl,
	filterLibrary,
	type LibraryFilter
} from './library-utils';

describe('isYouTubeVideoUrl', () => {
	it('recognizes supported video links and excludes other YouTube pages', () => {
		const id = 'dQw4w9WgXcQ';
		for (const url of [
			`https://youtu.be/${id}`,
			`https://www.youtube.com/watch?v=${id}`,
			`https://m.youtube.com/shorts/${id}`,
			`https://music.youtube.com/live/${id}`,
			`https://youtube.com/embed/${id}`
		])
			expect(isYouTubeVideoUrl(url)).toBe(true);
		for (const url of [
			'https://youtube.com/@creator',
			'https://youtube.com/playlist?list=abc',
			'https://youtube.com/watch?v=short',
			`https://example.com/watch?v=${id}`
		])
			expect(isYouTubeVideoUrl(url)).toBe(false);
	});
});

// Minimal ArticleMeta factory — only the fields the helpers read matter; the
// rest are filled with sane defaults.
function meta(over: Partial<ArticleMeta> & Pick<ArticleMeta, 'id'>): ArticleMeta {
	return {
		source_url: 'https://example.com',
		title: 'T',
		author: '',
		source_domain: 'example.com',
		lang: 'en',
		status: 'enriched',
		pinned: false,
		enrichment_version: 1,
		created_at: '2024-01-01T00:00:00Z',
		updated_at: '2024-01-01T00:00:00Z',
		token_count: 100,
		enrichment_coverage: 1,
		...over
	};
}

describe('readingProgressPercent', () => {
	it('returns 0 when token count is zero or negative', () => {
		expect(readingProgressPercent(5, 0)).toBe(0);
		expect(readingProgressPercent(5, -3)).toBe(0);
	});

	it('returns 0 for a negative position', () => {
		expect(readingProgressPercent(-1, 100)).toBe(0);
	});

	it('counts the furthest-seen token as seen (position + 1)', () => {
		// Token index 0 of 100 → 1/100 = 1%.
		expect(readingProgressPercent(0, 100)).toBe(1);
		// Halfway: index 49 of 100 → 50/100 = 50%.
		expect(readingProgressPercent(49, 100)).toBe(50);
	});

	it('reaches 100% at the last token', () => {
		expect(readingProgressPercent(99, 100)).toBe(100);
	});

	it('clamps an out-of-range position to 100', () => {
		expect(readingProgressPercent(500, 100)).toBe(100);
	});

	it('rounds to the nearest integer', () => {
		// index 0 of 3 → 1/3 = 33.33% → 33.
		expect(readingProgressPercent(0, 3)).toBe(33);
	});
});

describe('compareLibrary', () => {
	it('orders pinned articles before unpinned ones', () => {
		const pinned = meta({ id: 'a', pinned: true });
		const plain = meta({ id: 'b', pinned: false });
		expect(compareLibrary(pinned, plain, new Set())).toBeLessThan(0);
		expect(compareLibrary(plain, pinned, new Set())).toBeGreaterThan(0);
	});

	it('orders unread articles before read ones', () => {
		const a = meta({ id: 'a' });
		const b = meta({ id: 'b' });
		const read = new Set(['b']);
		expect(compareLibrary(a, b, read)).toBeLessThan(0);
	});

	it('prioritises pin over read state', () => {
		const pinnedRead = meta({ id: 'a', pinned: true });
		const unpinnedUnread = meta({ id: 'b', pinned: false });
		const read = new Set(['a']);
		// Pinned-but-read still comes before unpinned-unread.
		expect(compareLibrary(pinnedRead, unpinnedUnread, read)).toBeLessThan(0);
	});

	it('treats equal pin+read state as equal', () => {
		const a = meta({ id: 'a' });
		const b = meta({ id: 'b' });
		expect(compareLibrary(a, b, new Set())).toBe(0);
	});

	it('orders processing articles before pinned ones', () => {
		const processing = meta({ id: 'a', status: 'enriching' });
		const pinned = meta({ id: 'b', pinned: true });
		expect(compareLibrary(processing, pinned, new Set())).toBeLessThan(0);
		expect(compareLibrary(pinned, processing, new Set())).toBeGreaterThan(0);
	});

	it('treats all in-flight statuses as processing', () => {
		const statuses = ['queued', 'fetching', 'fetched', 'enriching'] as const;
		const enriched = meta({ id: 'z' });
		for (const status of statuses) {
			const a = meta({ id: 'a', status });
			expect(compareLibrary(a, enriched, new Set())).toBeLessThan(0);
		}
	});
});

describe('sortLibrary', () => {
	it('groups processing first, then pinned, then unread, then read', () => {
		// Input is pre-sorted by created_at desc: newest first.
		const input = [
			meta({ id: 'newest-read' }),
			meta({ id: 'newest-unread' }),
			meta({ id: 'pinned-old', pinned: true }),
			meta({ id: 'processing', status: 'enriching' }),
			meta({ id: 'old-unread' })
		];
		const read = new Set(['newest-read']);

		const ordered = sortLibrary(input, read).map((a) => a.id);

		expect(ordered).toEqual([
			'processing',
			'pinned-old',
			'newest-unread',
			'old-unread',
			'newest-read'
		]);
	});

	it('does not mutate the input array', () => {
		const input = [meta({ id: 'a' }), meta({ id: 'b', pinned: true })];
		const copy = [...input];
		sortLibrary(input, new Set());
		expect(input).toEqual(copy);
	});
});

describe('isDiscussion', () => {
	it('is true only for a comment thread', () => {
		expect(isDiscussion(meta({ id: 'thread', source_type: 'comments' }))).toBe(true);
		expect(isDiscussion(meta({ id: 'article', source_type: 'article' }))).toBe(false);
		expect(isDiscussion(meta({ id: 'video', source_type: 'audio' }))).toBe(false);
	});

	it('treats a record without the field as an article', () => {
		// Everything ingested before comment sources existed has no source_type.
		expect(isDiscussion(meta({ id: 'legacy' }))).toBe(false);
	});
});

describe('isVideo', () => {
	it('is true only for a video transcript', () => {
		expect(isVideo(meta({ id: 'video', source_type: 'audio' }))).toBe(true);
		expect(isVideo(meta({ id: 'article', source_type: 'article' }))).toBe(false);
		expect(isVideo(meta({ id: 'thread', source_type: 'comments' }))).toBe(false);
	});

	it('treats a record without the field as an article', () => {
		expect(isVideo(meta({ id: 'legacy' }))).toBe(false);
	});

	it('recognises a legacy transcript saved as an article by its YouTube domain', () => {
		expect(
			isVideo(
				meta({ id: 'legacy-video', source_type: 'article', source_domain: 'www.youtube.com' })
			)
		).toBe(true);
		expect(isVideo(meta({ id: 'short-link', source_domain: 'youtu.be' }))).toBe(true);
		expect(isVideo(meta({ id: 'blog', source_domain: 'blog.youtube.com' }))).toBe(false);
		expect(isVideo(meta({ id: 'lookalike', source_domain: 'youtube.com.evil.example' }))).toBe(
			false
		);
	});
});

describe('filterLibrary', () => {
	const items = [
		meta({ id: 'legacy' }),
		meta({ id: 'article', source_type: 'article' }),
		meta({ id: 'thread', source_type: 'comments' }),
		meta({ id: 'video', source_type: 'audio' })
	];

	const cases: Array<{ filter: LibraryFilter; want: string[] }> = [
		{ filter: 'all', want: ['legacy', 'article', 'thread', 'video'] },
		{ filter: 'articles', want: ['legacy', 'article'] },
		{ filter: 'discussions', want: ['thread'] },
		{ filter: 'videos', want: ['video'] }
	];

	for (const { filter, want } of cases) {
		it(`keeps ${want.length} item(s) for the "${filter}" filter`, () => {
			expect(filterLibrary(items, filter).map((a) => a.id)).toEqual(want);
		});
	}

	it('returns the same array instance for the "all" filter', () => {
		// The library re-renders on every sync; not copying keeps the keyed each
		// block from rebuilding when nothing was filtered out.
		expect(filterLibrary(items, 'all')).toBe(items);
	});

	it('matches only enriched titles in the selected type and preserves their order', () => {
		const matches = [
			meta({ id: 'video-1', title: 'Learning Japanese', source_type: 'audio' }),
			meta({ id: 'discussion', title: 'Japanese books', source_type: 'comments' }),
			meta({ id: 'video-2', title: 'JAPANESE lessons', source_type: 'audio' }),
			meta({ id: 'processing', title: 'Japanese', source_type: 'audio', status: 'enriching' }),
			meta({ id: 'failed', title: 'Japanese', source_type: 'audio', status: 'enrich_failed' }),
			meta({ id: 'summary-only', title: 'Languages', source_type: 'audio', summary: 'Japanese' })
		];

		expect(filterLibrary(matches, 'videos', '  japanese ').map(({ id }) => id)).toEqual([
			'video-1',
			'video-2'
		]);
		expect(filterLibrary(matches, 'discussions', 'JAPANESE').map(({ id }) => id)).toEqual([
			'discussion'
		]);
		expect(filterLibrary(matches, 'all', '  ')).toBe(matches);
	});
});
