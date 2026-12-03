import { describe, it, expect } from 'vitest';
import { articleAgentJson, articleMarkdown } from './article-export';
import type { ArticleMeta, ArticlePayload, Progress } from '$lib/types';

function meta(overrides: Partial<ArticleMeta> = {}): ArticleMeta {
	return {
		id: 'a1',
		source_url: 'https://example.com/story',
		title: 'A Story',
		author: 'Jane Doe',
		source_domain: 'example.com',
		lang: 'en',
		status: 'enriched',
		pinned: false,
		enrichment_version: 1,
		created_at: '2026-01-01T00:00:00Z',
		enriched_at: '2026-01-01T00:01:00Z',
		updated_at: '2026-01-01T00:01:00Z',
		token_count: 2,
		enrichment_coverage: 0.9,
		summary: 'A short abstract.',
		llm_model: 'test-model',
		...overrides
	};
}

function payload(overrides: Partial<ArticlePayload> = {}): ArticlePayload {
	return {
		id: 'a1',
		original_text: 'Hello world.',
		content_format: 'plain',
		source_type: 'article',
		tokens: [
			{ index: 0, text: 'Hello', start: 0, end: 5 },
			{ index: 1, text: 'world', start: 6, end: 11 }
		],
		summary: 'A short abstract.',
		enrichment: {
			difficult_words: [{ token_index: 1, lemma: 'world', translation: 'мир', cefr_level: 'A2' }],
			phrases: [],
			sentences: [],
			glossary: [{ term: 'Deep Reader', definition: 'Приложение для чтения.' }]
		},
		enrichment_version: 1,
		status: 'enriched',
		enrichment_coverage: 0.9,
		llm_model: 'test-model',
		...overrides
	};
}

describe('articleMarkdown', () => {
	it('builds a Markdown document with a title, byline, and body', () => {
		expect(articleMarkdown(meta(), payload())).toBe(
			'# A Story\n\n> Jane Doe · [example.com](https://example.com/story)\n\nHello world.\n'
		);
	});

	it('omits the title and byline when there is no metadata', () => {
		expect(articleMarkdown(undefined, payload())).toBe('Hello world.\n');
	});

	it('falls back to a bare domain when the source URL is not http(s)', () => {
		expect(articleMarkdown(meta({ source_url: 'javascript:alert(1)' }), payload())).toContain(
			'> Jane Doe · example.com'
		);
	});
});

describe('articleAgentJson', () => {
	it('bundles metadata, the Markdown body, and the enrichment', () => {
		const bundle = JSON.parse(articleAgentJson(meta(), payload()));

		expect(bundle.schema).toBe('deep-reader/article');
		expect(bundle.schema_version).toBe(1);
		expect(bundle.article.title).toBe('A Story');
		expect(bundle.article.author).toBe('Jane Doe');
		expect(bundle.article.language).toBe('en');
		expect(bundle.article.enrichment_coverage).toBe(0.9);
		expect(bundle.content.markdown).toBe('Hello world.');
		expect(bundle.enrichment.glossary).toEqual([
			{ term: 'Deep Reader', definition: 'Приложение для чтения.' }
		]);
		expect(bundle.reading).toBeUndefined();
	});

	it('includes the reading state when it is known', () => {
		const progress: Progress = {
			article_id: 'a1',
			position: 1,
			is_read: false,
			updated_at: '2026-01-01T00:02:00Z'
		};
		const bundle = JSON.parse(articleAgentJson(meta(), payload(), progress));

		expect(bundle.reading).toEqual({ position: 1, is_read: false });
	});
});
