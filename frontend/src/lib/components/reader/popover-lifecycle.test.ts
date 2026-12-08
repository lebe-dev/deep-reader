import { describe, expect, it } from 'vitest';
import { changedPopoverContent, popoverSelection, type WordPopoverContent } from './reader-utils';

const pending: WordPopoverContent = {
	kind: 'word',
	tokenIndex: 4,
	original: 'alpha',
	translation: '',
	lemma: 'alpha',
	cefrLevel: '',
	fromGlossary: false,
	fromVocab: true
};

describe('word popover lifecycle', () => {
	for (const dismiss of ['outside click', 'Escape']) {
		it(`clears selection on ${dismiss} and ignores later vocabulary changes`, () => {
			let open: WordPopoverContent | null = pending;
			expect(popoverSelection(open, 4)).toEqual({ start: 4, end: 4, describedIndex: 4 });
			open = null;
			expect(popoverSelection(open, 4)).toBeNull();
			expect(changedPopoverContent(open, { ...pending, translation: 'перевод' })).toBeNull();
		});
	}

	it('updates a pending translation only while the popover is open', () => {
		expect(changedPopoverContent(pending, { ...pending })).toBeNull();
		expect(changedPopoverContent(pending, { ...pending, translation: 'перевод' })).toMatchObject({
			translation: 'перевод'
		});
	});
});
