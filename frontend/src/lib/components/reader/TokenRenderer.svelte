<script lang="ts">
	// TokenRenderer — renders an article's token array as interactive inline spans.
	// Each word token is a <span class="token" data-index={i}>.
	// Whitespace/punctuation tokens are rendered verbatim (preserves layout).
	//
	// Interactions:
	//   Click word        → phrase (if in phrase range) or difficult-word popover.
	//   Long-press (touch, ≥500ms) → in-place word/sentence action menu: the only
	//                      path to a sentence translation, and the entry point for
	//                      saving a word or phrase to the vocabulary. It opens on
	//                      EVERY token, annotated or not.
	//   Right-click (desktop) → the same action menu, the pointer-based
	//                      counterpart of the touch long-press.
	//
	// Keyboard: the annotated words form ONE composite widget with a roving
	// tabindex, so Tab enters the article text once instead of stopping on every
	// word in it. Within the text:
	//   ← / →             → previous / next annotated word.
	//   Enter / Space     → the same panel a click opens.
	//   Shift+F10, Menu   → the sentence action menu (the keyboard's right-click).
	//   Escape            → close whatever is open, focus stays on the word.
	// Only annotated words take part: a plain word is inert to a click too, so
	// making it a stop would promise something the reader cannot deliver. The one
	// exception is phrase-selection mode, where every word is a valid endpoint.
	//
	// Reading position: IntersectionObserver tracks furthest-seen word token;
	// calls onProgress(tokenIndex) when it advances.

	import { onMount, onDestroy } from 'svelte';
	import type { Enrichment, Token } from '$lib/types';
	import {
		buildByteToStrMap,
		buildDifficultWordMap,
		buildInteractiveIndices,
		buildPhraseMap,
		buildRenderSegments,
		changedPopoverContent,
		extractSentenceQuote,
		findCoveringSentence,
		popoverSelection,
		resolveClickContent,
		resolveSentenceHighlightRange,
		sliceText,
		stepInteractiveIndex,
		WORD_POPOVER_ID,
		type PopoverContent,
		type SentenceHighlightRange,
		type SentenceMenuContent,
		type SentenceRange
	} from './reader-utils';
	import {
		buildMarkdownBlocks,
		commentText,
		groupComments,
		nestBlocks,
		type BlockNode,
		type CommentNode,
		type InlineMark,
		type InlineSegment,
		type RenderNode
	} from './markdown-blocks';
	import ChevronDownIcon from '@lucide/svelte/icons/chevron-down';
	import ChevronRightIcon from '@lucide/svelte/icons/chevron-right';
	import CheckIcon from '@lucide/svelte/icons/check';
	import CopyIcon from '@lucide/svelte/icons/copy';
	import { toast } from 'svelte-sonner';
	import {
		buildOverlayIndices,
		emptyVocabIndex,
		matchWord,
		type VocabIndex
	} from '$lib/vocab/overlay';
	import { createReadGeometry } from './read-background';
	import ImageLightbox from './ImageLightbox.svelte';

	const TOKEN_CLASS_PLAIN = 'token rounded-sm px-[1px] transition-colors duration-100';
	const TOKEN_CLASS_DIFFICULT = `${TOKEN_CLASS_PLAIN} underline decoration-dotted decoration-foreground/30 decoration-1 underline-offset-4`;
	const TOKEN_CLASS_PHRASE = `${TOKEN_CLASS_PLAIN} underline decoration-solid decoration-foreground/25 decoration-1 underline-offset-4`;
	const TOKEN_CLASS_VOCAB = `${TOKEN_CLASS_PLAIN} underline decoration-dotted decoration-foreground/20 decoration-1 underline-offset-4`;

	interface Props {
		tokens: Token[];
		originalText: string;
		enrichment: Enrichment;
		/** Article content format. 'markdown' renders Markdown structure (headings,
		 *  lists, blockquotes, emphasis, code, tables) while keeping words
		 *  interactive; anything else renders the token stream as prose. */
		format?: string;
		/** Furthest-read token index (for restore-position scroll). */
		initialPosition?: number;
		/** Called with the furthest-seen token index as the user scrolls (debounce externally). */
		onProgress: (tokenIndex: number) => void;
		readBoundary?: number;
		isRead?: boolean;
		onReadBoundary?: (offset: number) => void;
		/**
		 * The user's collected vocabulary, as a prebuilt matcher index. Words in
		 * it are hinted from the local dictionary in place of the annotations the
		 * LLM no longer produces (WORD-CACHE-ARCH.md §10). Defaults to an empty
		 * index, which renders exactly as before this feature existed.
		 */
		vocabIndex?: VocabIndex;
		activePopover?: PopoverContent | null;
		/** Covering sentence range for the open sentence menu, if any. */
		sentenceRange?: SentenceRange | null;
		/** Called when word/phrase popover content changes. */
		onWordClick: (
			content: PopoverContent | null,
			anchor: HTMLElement | null,
			refresh?: boolean
		) => void;
		/** Called on long-press to open the in-place word/sentence action menu. */
		onSentenceMenu: (content: SentenceMenuContent | null, anchor: HTMLElement | null) => void;
		/**
		 * The first token of a phrase the user is picking, or null when not in
		 * phrase-selection mode (WORD-CACHE-ARCH.md §18). While it is set, a tap on
		 * any token completes the phrase instead of opening a translation — which
		 * is the whole reason this state lives with the page rather than here: the
		 * page owns the menu that starts it and the toast that explains it.
		 */
		phraseAnchor?: number | null;
		/**
		 * Called during phrase selection with the token the user tapped, or null
		 * when the selection was cancelled (Escape).
		 */
		onPhraseSelect?: (tokenIndex: number | null) => void;
		/**
		 * True for a comment thread, where each author line opens a branch the
		 * reader can fold. An ordinary Markdown article keeps its headings as
		 * headings: a section is not a comment with replies under it.
		 */
		threaded?: boolean;
		/**
		 * Keys (author-line token indices) of the branches currently folded. The
		 * page owns this state because it is persisted and synced; the renderer
		 * only reads it and reports toggles.
		 */
		collapsed?: Set<number>;
		/** Called with a branch key when the user folds or unfolds it. */
		onToggleCollapse?: (key: number) => void;
	}

	let {
		tokens,
		originalText,
		enrichment,
		format,
		initialPosition = 0,
		vocabIndex = emptyVocabIndex(),
		activePopover = null,
		sentenceRange = null,
		onProgress,
		readBoundary,
		isRead = false,
		onReadBoundary,
		onWordClick,
		onSentenceMenu,
		phraseAnchor = null,
		onPhraseSelect,
		threaded = false,
		collapsed,
		onToggleCollapse
	}: Props = $props();

	/** True while the user is picking the second end of a phrase. */
	const phraseSelecting = $derived(phraseAnchor !== null);

	// ---------------------------------------------------------------------------
	// Derived lookup maps
	// ---------------------------------------------------------------------------

	const difficultWordMap = $derived(buildDifficultWordMap(enrichment));
	const phraseMap = $derived(buildPhraseMap(enrichment));
	// The difficult-word token indices — the keys of difficultWordMap, reused here
	// rather than re-reading enrichment.difficult_words (which may be null).
	const difficultSet = $derived(new Set(difficultWordMap.keys()));

	// Tokens the vocabulary overlay decorates: known words and phrases the
	// enrichment did NOT annotate. Built once per (article, vocabulary) pair,
	// never per click.
	const vocabSet = $derived(
		buildOverlayIndices(vocabIndex, tokens, (i) => difficultSet.has(i) || phraseMap.has(i))
	);

	// Every token that answers to activation — the set resolveClickContent will
	// return something for. These are the ones exposed as buttons; the rest stay
	// plain text for pointer and assistive tech alike.
	const clickableSet = $derived.by(() => {
		const set = new Set<number>();
		for (const token of tokens) {
			const i = token.index;
			if (difficultSet.has(i) || phraseMap.has(i) || vocabSet.has(i)) set.add(i);
		}
		return set;
	});

	// Static per-token class (difficult/phrase styling). Depends only on the
	// enrichment maps, so it's computed once per article — NOT on every click.
	// Highlight styling is appended cheaply in tokenClass(); previously every
	// click ran tailwind-merge (via cn()) across *all* tokens, which lagged.
	const baseTokenClass = $derived.by(() => {
		const map = new Map<number, string>();
		for (const token of tokens) {
			const isDifficult = difficultSet.has(token.index);
			const isPhrase = phraseMap.has(token.index);
			const isVocab = vocabSet.has(token.index);
			map.set(
				token.index,
				isDifficult
					? TOKEN_CLASS_DIFFICULT
					: isPhrase
						? TOKEN_CLASS_PHRASE
						: isVocab
							? TOKEN_CLASS_VOCAB
							: TOKEN_CLASS_PLAIN
			);
		}
		return map;
	});

	// ---------------------------------------------------------------------------
	// Render segments
	// ---------------------------------------------------------------------------
	//
	// Word tokens, the reconstructed gaps between them, and any markdown
	// image/link spans surviving in originalText. See buildRenderSegments.

	const segments = $derived(buildRenderSegments(tokens, originalText));

	// Markdown rendering: when the article is Markdown, parse it into structural
	// blocks (headings, lists, blockquotes, code, tables) whose inline runs keep
	// the same interactive word tokens, then nest them by blockquote depth.
	// Plain articles use the flat `segments`.
	const isMarkdown = $derived(format === 'markdown');
	const blockTree = $derived.by((): RenderNode[] => {
		if (!isMarkdown) return [];
		const nested = nestBlocks(buildMarkdownBlocks(tokens, originalText));
		// In a thread the quote levels are regrouped into comments so a branch —
		// a comment plus everything under it — can be folded as one unit.
		return threaded ? groupComments(nested) : nested;
	});

	/** Whether a branch is folded. A comment with no key cannot be folded. */
	function isFolded(node: CommentNode): boolean {
		return node.key >= 0 && (collapsed?.has(node.key) ?? false);
	}

	/** The visible text of an inline run — used for the fold button's label. */
	function inlineText(segments: InlineSegment[]): string {
		return segments
			.map((s) => (s.kind === 'image' ? '' : s.text))
			.join('')
			.trim();
	}

	// A quote level that opens with a heading is a comment in a discussion
	// thread (the heading is its author), so it renders as an indented column of
	// ordinary text. A quote level without one is someone quoting something —
	// the muted italic block quotes have always been.
	function isCommentLevel(node: Extract<BlockNode, { kind: 'quote' }>): boolean {
		return node.children.some((c) => c.kind === 'heading');
	}

	/** Map inline emphasis marks to the CSS classes that render them. */
	function marksClass(marks: InlineMark[]): string {
		if (marks.length === 0) return '';
		let c = '';
		if (marks.includes('strong')) c += ' font-semibold';
		if (marks.includes('em')) c += ' italic';
		if (marks.includes('strike')) c += ' line-through';
		if (marks.includes('code')) c += ' reader-inline-code';
		return c;
	}

	// ---------------------------------------------------------------------------
	// Highlight state
	// ---------------------------------------------------------------------------

	let clickedIndex: number | null = $state(null);
	const selection = $derived(popoverSelection(activePopover, clickedIndex));
	const describedIndex = $derived(selection?.describedIndex ?? null);
	const highlightRange = $derived(selection);

	const SENTENCE_HIGHLIGHT_NAME = 'reader-sentence';
	const SENTENCE_PUNCTUATION_RE = /[.!?"')\]”’]/;

	type HighlightRegistry = {
		set(name: string, highlight: unknown): void;
		delete(name: string): void;
	};
	type HighlightConstructor = new (...ranges: Range[]) => unknown;

	const highlightRegistry =
		typeof CSS !== 'undefined'
			? (CSS as unknown as { highlights?: HighlightRegistry }).highlights
			: undefined;
	const HighlightApi = (globalThis as { Highlight?: HighlightConstructor }).Highlight;
	const supportsSentenceHighlight = highlightRegistry !== undefined && HighlightApi !== undefined;

	const sentenceHighlight = $derived(
		selection ? null : resolveSentenceHighlightRange(sentenceRange, tokens, originalText)
	);

	const sentenceFallbackIndices = $derived.by(() => {
		const range = sentenceHighlight;
		if (!range || supportsSentenceHighlight) return new Set<number>();
		const indices = new Set<number>();
		for (let i = range.start; i <= range.end; i++) {
			const token = tokens[i];
			if (token) indices.add(token.index);
		}
		return indices;
	});

	// Zoomed image shown in the full-screen lightbox (null = closed).
	let lightboxImage: { url: string; alt: string } | null = $state(null);

	// ---------------------------------------------------------------------------
	// Copying a comment, or a link out of one
	// ---------------------------------------------------------------------------

	// Copying is a control, not a gesture: word tokens are deliberately not
	// selectable (a long-press opens the action menu instead), so on a phone there
	// is no way to select a comment by hand.
	const COPY_FEEDBACK_MS = 1500;

	/** Key of the control used last, so it can confirm itself with a check mark. */
	let copiedKey: string | null = $state(null);
	let copiedTimer: ReturnType<typeof setTimeout> | undefined;

	async function copyToClipboard(text: string, key: string, message: string) {
		try {
			await navigator.clipboard.writeText(text);
		} catch {
			toast.error('Could not copy to the clipboard.');
			return;
		}
		toast(message);
		copiedKey = key;
		if (copiedTimer !== undefined) clearTimeout(copiedTimer);
		copiedTimer = setTimeout(() => (copiedKey = null), COPY_FEEDBACK_MS);
	}

	/** Copy one comment's own text — its replies stay behind. */
	function copyComment(node: CommentNode) {
		const text = commentText(node);
		if (!text) {
			toast.error('This comment has no text to copy.');
			return;
		}
		void copyToClipboard(text, `comment:${node.key}`, 'Comment copied to clipboard.');
	}

	/** The accessible name of a comment's copy control: whose comment it copies. */
	function copyCommentLabel(node: CommentNode): string {
		const author = inlineText(node.heading.inline);
		return author ? `Copy the comment by ${author}` : 'Copy the comment';
	}

	function copyLink(url: string) {
		void copyToClipboard(url, `link:${url}`, 'Link copied to clipboard.');
	}

	// ---------------------------------------------------------------------------
	// Keyboard navigation (roving tabindex)
	// ---------------------------------------------------------------------------

	// The annotated words, in reading order, one stop per phrase — except while a
	// phrase is being picked, when EVERY word is a valid endpoint and arrow keys
	// must be able to reach the plain ones too.
	const interactiveIndices = $derived(
		phraseSelecting
			? tokens.map((token) => token.index)
			: buildInteractiveIndices(tokens, difficultSet, phraseMap, vocabSet)
	);

	/** The word that currently owns the article's single tab stop. */
	let activeIndex: number | null = $state(null);

	// Before anything has been focused, the tab stop sits at the first annotated
	// word at or after the restored reading position — tabbing into a
	// half-finished article should not throw the reader back to its first page.
	const rovingIndex = $derived(
		activeIndex ??
			stepInteractiveIndex(interactiveIndices, initialPosition > 0 ? initialPosition - 1 : null, 1)
	);
	let previousRoving: number | null = null;
	$effect(() => {
		const next = rovingIndex;
		if (previousRoving !== null && previousRoving !== next)
			tokenEls.get(previousRoving)?.setAttribute('tabindex', '-1');
		if (next !== null) tokenEls.get(next)?.setAttribute('tabindex', '0');
		previousRoving = next;
	});

	let previousRange: { start: number; end: number } | null = null;
	let previousDescribed: number | null = null;
	let previousPhraseAnchor: number | null = null;
	$effect(() => {
		const next = phraseAnchor;
		if (previousPhraseAnchor !== null)
			tokenEls.get(previousPhraseAnchor)?.removeAttribute('data-phrase-anchor');
		if (next !== null) tokenEls.get(next)?.setAttribute('data-phrase-anchor', 'true');
		previousPhraseAnchor = next;
	});
	$effect(() => {
		const next = highlightRange;
		const described = describedIndex;
		if (previousRange) {
			for (let i = previousRange.start; i <= previousRange.end; i++)
				tokenEls.get(i)?.removeAttribute('data-active');
		}
		if (previousDescribed !== null)
			tokenEls.get(previousDescribed)?.removeAttribute('aria-describedby');
		if (next) {
			for (let i = next.start; i <= next.end; i++)
				tokenEls.get(i)?.setAttribute('data-active', 'true');
		}
		if (described !== null)
			tokenEls.get(described)?.setAttribute('aria-describedby', WORD_POPOVER_ID);
		previousRange = next;
		previousDescribed = described;
	});

	function moveFocus(from: number, direction: 1 | -1) {
		const next = stepInteractiveIndex(interactiveIndices, from, direction);
		if (next === null || next === from) return;
		activeIndex = next;
		tokenEls.get(next)?.focus();
	}

	// ---------------------------------------------------------------------------
	// DOM refs and intersection observer
	// ---------------------------------------------------------------------------

	let column: HTMLElement | undefined = $state();
	const byteToStr = $derived(buildByteToStrMap(originalText));
	let shadeHeight = $state(0);
	let hasScrolledDown = false;

	$effect(() => {
		const body = column;
		if (!body) return;
		const mapping = byteToStr;
		let geometry: ReturnType<typeof createReadGeometry> | undefined;
		let frame = 0;
		let lastY = window.scrollY;
		let scrollingDown = false;
		let settled = false;
		let readingUntil = 0;
		let touchY: number | undefined;
		let scrollbarPressed = false;
		const events = new AbortController();
		const passive = { passive: true, signal: events.signal };
		const viewport = window.visualViewport;
		const continueReading = () => (readingUntil = performance.now() + 250);

		function schedule() {
			if (frame) return;
			frame = requestAnimationFrame(() => {
				frame = 0;
				if (!settled) {
					lastY = window.scrollY;
					settled = true;
				}
				geometry ??= createReadGeometry(body!, mapping);
				if (scrollingDown && !isRead) {
					const header = document.querySelector('[data-reader-header]');
					const viewportTop = viewport?.offsetTop ?? 0;
					const top = Math.max(viewportTop, header?.getBoundingClientRect().bottom ?? 0);
					const bottom = viewportTop + (viewport?.height ?? window.innerHeight);
					const boundary = geometry.firstLine(top, bottom);
					if (boundary !== undefined) onReadBoundary?.(boundary);
				}
				scrollingDown = false;
				shadeHeight = geometry.boundaryHeight(readBoundary ?? -1);
			});
		}

		const scheduleProjection = () => schedule();
		updateReadProjection = scheduleProjection;
		function reproject() {
			scrollingDown = false;
			readingUntil = 0;
			lastY = window.scrollY;
			schedule();
		}

		function onScroll() {
			const y = window.scrollY;
			scrollingDown =
				settled && y > lastY && (scrollbarPressed || performance.now() < readingUntil);
			lastY = y;
			if (!scrollingDown) return;
			hasScrolledDown = true;
			continueReading();
			schedule();
		}

		window.addEventListener(
			'wheel',
			(event) => {
				if (event.deltaY > 0 && !event.ctrlKey) continueReading();
			},
			passive
		);
		window.addEventListener(
			'touchstart',
			(event) => {
				touchY = event.touches.length === 1 ? event.touches[0].clientY : undefined;
			},
			passive
		);
		window.addEventListener(
			'touchmove',
			(event) => {
				const y = event.touches.length === 1 ? event.touches[0].clientY : undefined;
				if (touchY !== undefined && y !== undefined && y < touchY) continueReading();
				touchY = y;
			},
			passive
		);
		window.addEventListener(
			'keydown',
			(event) => {
				if (event.defaultPrevented || event.altKey || event.metaKey) return;
				const target = event.target;
				if (
					target instanceof Element &&
					target.closest('input, textarea, select, [contenteditable=true]')
				)
					return;
				const pageSpace =
					event.key === ' ' &&
					!event.shiftKey &&
					!(target instanceof Element && target.closest('button, [role=button]'));
				if (pageSpace || ['ArrowDown', 'PageDown', 'End'].includes(event.key)) continueReading();
			},
			passive
		);
		window.addEventListener(
			'pointerdown',
			(event) => {
				const border = document.documentElement.getBoundingClientRect();
				scrollbarPressed =
					event.button === 0 && (event.clientX >= border.right || event.clientX < border.left);
				if (scrollbarPressed) continueReading();
			},
			passive
		);
		window.addEventListener('pointerup', () => (scrollbarPressed = false), passive);
		window.addEventListener('pointercancel', () => (scrollbarPressed = false), passive);
		window.addEventListener('scrollend', () => (readingUntil = 0), passive);
		const changes = new MutationObserver(() => {
			geometry = undefined;
			reproject();
		});
		changes.observe(body, {
			childList: true,
			subtree: true,
			characterData: true,
			attributes: true,
			attributeFilter: ['data-read-source']
		});
		const resize = new ResizeObserver(reproject);
		resize.observe(body);
		window.addEventListener('scroll', onScroll, passive);
		window.addEventListener('resize', reproject, passive);
		viewport?.addEventListener('resize', reproject, passive);
		document.fonts.addEventListener('loadingdone', reproject, passive);
		schedule();
		return () => {
			updateReadProjection = undefined;
			cancelAnimationFrame(frame);
			events.abort();
			resize.disconnect();
			changes.disconnect();
		};
	});

	let updateReadProjection: (() => void) | undefined = $state();
	$effect(() => {
		// Repaint when a reset, restore, or synchronized boundary changes.
		if (readBoundary === undefined) shadeHeight = 0;
		updateReadProjection?.();
	});

	/** token index → span element (populated by the `track` action). */
	const tokenEls = new Map<number, HTMLElement>();

	function firstTextNodeIn(node: Node): Text | null {
		if (node.nodeType === Node.TEXT_NODE) return node as Text;
		const walker = document.createTreeWalker(node, NodeFilter.SHOW_TEXT);
		return walker.nextNode() as Text | null;
	}

	function lastTextNodeIn(node: Node): Text | null {
		if (node.nodeType === Node.TEXT_NODE) return node as Text;
		const walker = document.createTreeWalker(node, NodeFilter.SHOW_TEXT);
		let last: Text | null = null;
		let current: Node | null;
		while ((current = walker.nextNode())) last = current as Text;
		return last;
	}

	function nextTextNodeAfter(node: Text, root: Node): Text | null {
		const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
		walker.currentNode = node;
		return walker.nextNode() as Text | null;
	}

	function extendRangeWithPunctuation(range: Range, lastText: Text, count: number, root: Node) {
		let remaining = count;
		let next = nextTextNodeAfter(lastText, root);
		while (remaining > 0 && next) {
			const data = next.data;
			let i = 0;
			while (i < data.length && remaining > 0 && SENTENCE_PUNCTUATION_RE.test(data[i])) {
				i++;
				remaining--;
			}
			if (i === 0) break;
			range.setEnd(next, i);
			if (i < data.length) break;
			next = nextTextNodeAfter(next, root);
		}
	}

	function buildSentenceDomRange(range: SentenceHighlightRange, root: HTMLElement): Range | null {
		let firstEl: HTMLElement | undefined;
		let lastEl: HTMLElement | undefined;
		let lastIndex = -1;
		for (let i = range.start; i <= range.end; i++) {
			const el = tokenEls.get(i);
			if (!el || !root.contains(el)) continue;
			if (!firstEl) firstEl = el;
			lastEl = el;
			lastIndex = i;
		}
		if (!firstEl || !lastEl) return null;
		const startText = firstTextNodeIn(firstEl);
		const endText = lastTextNodeIn(lastEl);
		if (!startText || !endText) return null;
		const domRange = document.createRange();
		domRange.setStart(startText, 0);
		domRange.setEnd(endText, endText.length);
		if (lastIndex === range.end && range.trailingPunctuation > 0) {
			extendRangeWithPunctuation(domRange, endText, range.trailingPunctuation, root);
		}
		return domRange;
	}

	$effect(() => {
		const range = sentenceHighlight;
		if (!range || !highlightRegistry || !HighlightApi) return;
		const root = column;
		if (!root) return;
		const domRange = buildSentenceDomRange(range, root);
		if (!domRange) return;
		highlightRegistry.set(SENTENCE_HIGHLIGHT_NAME, new HighlightApi(domRange));
		return () => {
			highlightRegistry.delete(SENTENCE_HIGHLIGHT_NAME);
		};
	});

	// Intentionally captures the initial prop value for scroll restoration (one-time).
	// svelte-ignore state_referenced_locally
	let furthestSeen = $state(initialPosition);
	let observer: IntersectionObserver | undefined;

	$effect(() => {
		if (initialPosition === 0) furthestSeen = 0;
	});

	/** Register a token span and observe sampled progress checkpoints. */
	function track(el: HTMLElement, index: number) {
		tokenEls.set(index, el);
		if (index === 0 || index === tokens.length - 1 || index % 20 === 0) observer?.observe(el);
		return {
			destroy() {
				observer?.unobserve(el);
				tokenEls.delete(index);
			}
		};
	}

	onMount(() => {
		// Restore scroll position.
		if (initialPosition > 0) {
			const el = tokenEls.get(initialPosition);
			el?.scrollIntoView({ block: 'center', behavior: 'instant' });
		}

		// Skip the initial IntersectionObserver batch that fires for all observed
		// elements at once. That batch reflects the viewport state on mount (not
		// actual reading), and if the article fits in the viewport it would advance
		// furthestSeen to the last token — causing every subsequent open to scroll
		// to the end of the page.
		let settling = true;

		observer = new IntersectionObserver(
			(entries) => {
				if (settling) {
					settling = false;
					return;
				}
				if (!hasScrolledDown) return;
				let changed = false;
				for (const entry of entries) {
					if (!entry.isIntersecting) continue;
					const idx = Number((entry.target as HTMLElement).dataset.index);
					if (!isNaN(idx) && idx > furthestSeen) {
						furthestSeen = idx;
						changed = true;
					}
				}
				if (changed) onProgress(furthestSeen);
			},
			{ threshold: 0.5 }
		);

		// Observe already-registered elements (mounted before observer created).
		for (const [index, el] of tokenEls) {
			if (index === 0 || index === tokens.length - 1 || index % 20 === 0) observer.observe(el);
		}
	});

	onDestroy(() => {
		observer?.disconnect();
		if (copiedTimer !== undefined) clearTimeout(copiedTimer);
	});

	// ---------------------------------------------------------------------------
	// Long-press (touch devices)
	// ---------------------------------------------------------------------------

	let longPressTimer: ReturnType<typeof setTimeout> | undefined;
	// True between a fired long-press and the trailing synthetic click the browser
	// emits on finger-up; used to swallow that click so it can't open the sentence
	// sheet on top of the just-opened action menu.
	let longPressFired = false;
	const LONG_PRESS_MS = 500;

	function clearLongPress() {
		if (longPressTimer !== undefined) {
			clearTimeout(longPressTimer);
			longPressTimer = undefined;
		}
	}

	// ---------------------------------------------------------------------------
	// Sentence helpers
	// ---------------------------------------------------------------------------

	// The menu opens for ANY token, including one no sentence covers: its word
	// actions (save to the vocabulary) are exactly what a plain, unannotated word
	// needs, and those are the words this feature exists for. The sentence
	// actions simply drop out when there is no sentence.
	function showSentenceMenuForToken(tokenIndex: number, anchor: HTMLElement, viaKeyboard = false) {
		const token = tokens[tokenIndex];
		if (!token) return;
		const sentence = findCoveringSentence(tokenIndex, enrichment.sentences);
		const original = sentence
			? sliceText(tokens, sentence.start_index, sentence.end_index, originalText)
			: '';
		const quote =
			original.trim() ||
			extractSentenceQuote(tokenIndex, tokens, originalText, enrichment.sentences);
		onSentenceMenu(
			{
				kind: 'sentence-menu',
				tokenIndex,
				word: token.text,
				alreadySaved: matchWord(vocabIndex, token) !== undefined,
				original,
				translation: sentence?.translation ?? '',
				sentenceRange: sentence ? { start: sentence.start_index, end: sentence.end_index } : null,
				quote,
				viaKeyboard
			},
			anchor
		);
	}

	// ---------------------------------------------------------------------------
	// Click handler
	// ---------------------------------------------------------------------------

	// Open the word/phrase panel for a token. Shared by pointer and keyboard
	// activation so the two can never drift apart.
	function openWordPanel(anchor: HTMLElement, tokenIndex: number) {
		const result = resolveClickContent(
			tokenIndex,
			tokens,
			originalText,
			difficultWordMap,
			phraseMap,
			vocabIndex
		);

		// Plain words (no difficult-word / phrase enrichment) are inert on click —
		// sentence translation is reachable only via the long-press action menu.
		if (!result) {
			onWordClick(null, null);
			return;
		}
		clickedIndex = tokenIndex;
		onWordClick(result, anchor);
	}

	// A manually saved word joins the vocabulary WITHOUT a translation and gains
	// one moments later, when the outbox reaches POST /api/translate. The open
	// popover is a snapshot taken at click time, so without this it would keep
	// showing the pending state forever. Re-resolving on a vocabulary change
	// keeps exactly one code path deciding what the panel shows.
	// svelte-ignore state_referenced_locally
	let renderedVocabIndex = vocabIndex;
	$effect(() => {
		const current = vocabIndex;
		if (current === renderedVocabIndex) return;
		renderedVocabIndex = current;
		const opened = activePopover;
		const index = describedIndex;
		if (opened === null || index === null) return;
		const updated = changedPopoverContent(
			opened,
			resolveClickContent(index, tokens, originalText, difficultWordMap, phraseMap, current)
		);
		if (!updated) return;
		const el = tokenEls.get(index);
		if (el) onWordClick(updated, el, true);
	});

	function handleWordClick(anchor: HTMLElement, tokenIndex: number) {
		// Swallow the synthetic click that trails a long-press so it doesn't open
		// the sentence sheet over the action menu.
		if (longPressFired) {
			longPressFired = false;
			return;
		}

		// Picking a phrase: this tap names its other end, not a word to translate.
		if (phraseSelecting) {
			onPhraseSelect?.(tokenIndex);
			return;
		}

		// Keep the keyboard's tab stop where the pointer last worked, so switching
		// between mouse and keyboard resumes in the same place.
		activeIndex = tokenIndex;
		openWordPanel(anchor, tokenIndex);
	}

	function handleTokenKeydown(event: KeyboardEvent, tokenIndex: number, anchor: HTMLElement) {
		switch (event.key) {
			case 'Enter':
			case ' ':
				// Space would otherwise page down out from under the word.
				event.preventDefault();
				if (phraseSelecting) {
					onPhraseSelect?.(tokenIndex);
					return;
				}
				openWordPanel(anchor, tokenIndex);
				return;
			case 'ArrowRight':
				event.preventDefault();
				moveFocus(tokenIndex, 1);
				return;
			case 'ArrowLeft':
				event.preventDefault();
				moveFocus(tokenIndex, -1);
				return;
			// Up/Down are deliberately left alone: they scroll the article, which is
			// what a reader parked on a word expects them to do.
			case 'Escape':
				if (phraseSelecting) {
					onPhraseSelect?.(null);
					return;
				}
				onWordClick(null, null);
				onSentenceMenu(null, null);
				return;
			case 'ContextMenu':
				event.preventDefault();
				showSentenceMenuForToken(tokenIndex, anchor, true);
				return;
			case 'F10':
				if (!event.shiftKey) return;
				event.preventDefault();
				showSentenceMenuForToken(tokenIndex, anchor, true);
				return;
		}
	}

	// Touch: short tap = click, long press = the action menu.
	function handleTouchStart(tokenIndex: number, anchor: HTMLElement) {
		// While a phrase is being picked every token means "end the phrase here";
		// opening the menu on top of that would offer a second, contradictory
		// answer to the same press.
		if (phraseSelecting) return;
		clearLongPress();
		longPressFired = false;
		// Capture the anchor now; currentTarget is null once the timer fires.
		longPressTimer = setTimeout(() => {
			longPressTimer = undefined;
			longPressFired = true;
			onWordClick(null, null);
			showSentenceMenuForToken(tokenIndex, anchor);
		}, LONG_PRESS_MS);
	}

	function handleTouchEnd() {
		clearLongPress();
	}

	function handleTouchMove() {
		clearLongPress();
	}

	// ---------------------------------------------------------------------------
	// Right-click (desktop) — pointer counterpart of the touch long-press.
	// ---------------------------------------------------------------------------

	function handleContextMenu(event: MouseEvent, tokenIndex: number, anchor: HTMLElement) {
		// Suppress the native context menu and open our action menu, anchored to
		// the right-clicked token (mirrors long-press positioning).
		event.preventDefault();
		if (phraseSelecting) return;
		onWordClick(null, null);
		showSentenceMenuForToken(tokenIndex, anchor);
	}

	// ---------------------------------------------------------------------------
	// Per-token CSS classes
	// ---------------------------------------------------------------------------

	function tokenClass(index: number): string {
		return baseTokenClass.get(index) ?? TOKEN_CLASS_PLAIN;
	}

	function tokenTarget(target: EventTarget | null): HTMLElement | null {
		const element =
			target instanceof Element ? target : target instanceof Node ? target.parentElement : null;
		const token = element?.closest('.token');
		return token instanceof HTMLElement ? token : null;
	}

	function delegatedClick(event: MouseEvent) {
		const token = tokenTarget(event.target);
		if (token) handleWordClick(token, Number(token.dataset.index));
	}

	function delegatedKeydown(event: KeyboardEvent) {
		const token = tokenTarget(event.target);
		if (token && token.getAttribute('role') === 'button')
			handleTokenKeydown(event, Number(token.dataset.index), token);
	}

	function delegatedFocus(event: FocusEvent) {
		const token = tokenTarget(event.target);
		if (token && token.getAttribute('role') === 'button') activeIndex = Number(token.dataset.index);
	}

	function delegatedContextMenu(event: MouseEvent) {
		const token = tokenTarget(event.target);
		if (token) handleContextMenu(event, Number(token.dataset.index), token);
	}

	function delegatedTouchStart(event: TouchEvent) {
		const token = tokenTarget(event.target);
		if (token) handleTouchStart(Number(token.dataset.index), token);
	}
</script>

<!-- Interactive word token — shared by the plain and Markdown render paths.
	 An annotated word is exposed as a button (it opens a panel, and that is what
	 the underline promises); a plain word stays plain text, because it does
	 nothing when activated. -->
{#snippet wordSpan(index: number, text: string, extra: string)}
	{@const clickable = clickableSet.has(index) || phraseSelecting}
	<!-- svelte-ignore a11y_click_events_have_key_events -->
	<!-- svelte-ignore a11y_no_static_element_interactions a11y_no_noninteractive_element_interactions -->
	<!-- a11y_no_noninteractive_tabindex: role and tabindex are set from the SAME
		 `clickable` flag, so a token is never focusable without also being a
		 button — the compiler just cannot see that through the expression. -->
	<!-- svelte-ignore a11y_no_noninteractive_tabindex -->
	<span
		use:track={index}
		data-index={index}
		data-read-source={byteToStr[tokens[index]?.start]}
		data-sentence-highlight={sentenceFallbackIndices.has(index) ? 'true' : undefined}
		class="{tokenClass(index)}{extra}"
		role={clickable ? 'button' : undefined}
		tabindex={clickable ? -1 : undefined}>{text}</span
	>
{/snippet}

<!-- An article image, wrapped in a real button rather than given role="button":
	 the wrapper is what makes zooming reachable by keyboard and by every screen
	 reader, and the title names the control when the image has no alt text. -->
{#snippet articleImage(url: string, alt: string)}
	<button
		type="button"
		class="reader-image-button"
		title="Open image full size"
		onclick={() => (lightboxImage = { url, alt })}
	>
		<img class="reader-image" src={url} {alt} loading="lazy" />
	</button>
{/snippet}

<!-- A copy control. Quiet by design (see .reader-copy): it appears when the
	 pointer or keyboard reaches the comment it belongs to, and stays put on touch
	 devices, where a finger cannot hover to look for it. -->
{#snippet copyButton(key: string, label: string, onclick: () => void, extra: string)}
	<button type="button" class="reader-copy {extra}" aria-label={label} title={label} {onclick}>
		{#if copiedKey === key}
			<CheckIcon class="size-3.5" />
		{:else}
			<CopyIcon class="size-3.5" />
		{/if}
	</button>
{/snippet}

<!-- A run of Markdown inline segments (words keep their token interactivity). -->
{#snippet inline(segs: InlineSegment[])}
	{#each segs as seg, i (i)}
		{#if seg.kind === 'word'}
			{@render wordSpan(seg.index, seg.text, marksClass(seg.marks))}
		{:else if seg.kind === 'image'}
			{@render articleImage(seg.url, seg.alt)}
		{:else if seg.kind === 'link'}
			<a
				class="reader-link{marksClass(seg.marks)}"
				data-read-source={seg.sourceStart}
				href={seg.url}
				target="_blank"
				rel="noopener noreferrer">{seg.text}</a
			>
			{#if threaded}
				{@render copyButton(
					`link:${seg.url}`,
					`Copy the link to ${seg.url}`,
					() => copyLink(seg.url),
					'reader-copy-link'
				)}
			{/if}
		{:else if seg.marks.length > 0}
			<span class={marksClass(seg.marks).trim()}>{seg.text}</span>
		{:else}
			{seg.text}
		{/if}
	{/each}
{/snippet}

{#snippet blockNodes(nodes: RenderNode[])}
	{#each nodes as node, bi (bi)}
		{#if node.kind === 'comment'}
			{@const folded = isFolded(node)}
			<!-- One comment of a thread: the author line always stays visible so a
			     folded branch can be found and reopened; the body and every reply
			     under it live inside the fold. -->
			<div class="reader-comment" class:is-reply={node.depth > 0}>
				<div class="reader-comment-head">
					{#if node.key >= 0}
						<button
							type="button"
							class="reader-fold"
							aria-expanded={!folded}
							aria-label={folded
								? `Expand the branch by ${inlineText(node.heading.inline)}`
								: `Collapse the branch by ${inlineText(node.heading.inline)}`}
							onclick={() => onToggleCollapse?.(node.key)}
						>
							{#if folded}
								<ChevronRightIcon class="size-3.5" />
							{:else}
								<ChevronDownIcon class="size-3.5" />
							{/if}
						</button>
					{/if}
					<svelte:element this={`h${node.heading.level}`} class="reader-heading"
						>{@render inline(node.heading.inline)}</svelte:element
					>
					{#if folded && node.replies > 0}
						<button
							type="button"
							class="reader-fold-count"
							onclick={() => onToggleCollapse?.(node.key)}
						>
							{node.replies}
							{node.replies === 1 ? 'reply' : 'replies'}
						</button>
					{/if}
					{@render copyButton(
						`comment:${node.key}`,
						copyCommentLabel(node),
						() => copyComment(node),
						'reader-copy-comment'
					)}
				</div>
				{#if !folded}
					{@render blockNodes(node.children)}
				{/if}
			</div>
		{:else if node.kind === 'quote'}
			<!-- One reply level of a discussion thread (or one level of an ordinary
			     nested quote): an indented column with a rail, so who answers whom
			     is visible instead of implied by a heading size. -->
			<div class="reader-quote {isCommentLevel(node) ? 'is-comment' : 'is-quotation'}">
				{@render blockNodes(node.children)}
			</div>
		{:else if node.kind === 'heading'}
			<svelte:element this={`h${node.level}`} class="reader-heading"
				>{@render inline(node.inline)}</svelte:element
			>
		{:else if node.kind === 'paragraph'}
			<p>{@render inline(node.inline)}</p>
		{:else if node.kind === 'list'}
			{#if node.ordered}
				<ol class="reader-list reader-list-ordered">
					{#each node.items as item, ii (ii)}<li>{@render inline(item)}</li>{/each}
				</ol>
			{:else}
				<ul class="reader-list reader-list-unordered">
					{#each node.items as item, ii (ii)}<li>{@render inline(item)}</li>{/each}
				</ul>
			{/if}
		{:else if node.kind === 'code'}
			<pre class="reader-pre"><code
					>{#each node.lines as line, i (i)}{#if i > 0}{'\n'}{/if}<span
							data-read-source={line.start}>{line.text}</span
						>{/each}</code
				></pre>
		{:else if node.kind === 'table'}
			<div class="reader-table-wrap">
				<table class="reader-table">
					<thead>
						<tr
							>{#each node.header as cell, ci (ci)}<th>{@render inline(cell)}</th>{/each}</tr
						>
					</thead>
					<tbody>
						{#each node.rows as row, ri (ri)}
							<tr
								>{#each row as cell, ci (ci)}<td>{@render inline(cell)}</td>{/each}</tr
							>
						{/each}
					</tbody>
				</table>
			</div>
		{:else if node.kind === 'hr'}
			<hr class="reader-hr" />
		{/if}
	{/each}
{/snippet}

{#if isMarkdown}
	<!-- No role="document" here: that role only means anything inside a
		 role="application" subtree, and on a plain container some screen readers
		 announce a nesting the reader does not have. -->
	<!-- svelte-ignore a11y_no_static_element_interactions a11y_no_noninteractive_element_interactions -->
	<div
		bind:this={column}
		style:--reader-read-height={isRead ? '100%' : `${shadeHeight}px`}
		class="reader-content reader-markdown"
		onclick={delegatedClick}
		onkeydown={delegatedKeydown}
		onfocusin={delegatedFocus}
		oncontextmenu={delegatedContextMenu}
		ontouchstart={delegatedTouchStart}
		ontouchend={handleTouchEnd}
		ontouchmove={handleTouchMove}
	>
		{@render blockNodes(blockTree)}
	</div>
{:else}
	<!-- svelte-ignore a11y_no_static_element_interactions a11y_no_noninteractive_element_interactions -->
	<div
		bind:this={column}
		style:--reader-read-height={isRead ? '100%' : `${shadeHeight}px`}
		class="reader-content"
		onclick={delegatedClick}
		onkeydown={delegatedKeydown}
		onfocusin={delegatedFocus}
		oncontextmenu={delegatedContextMenu}
		ontouchstart={delegatedTouchStart}
		ontouchend={handleTouchEnd}
		ontouchmove={handleTouchMove}
	>
		{#each segments as segment, i (i)}
			{#if segment.kind === 'word'}
				{@render wordSpan(segment.index, segment.text, '')}
			{:else if segment.kind === 'image'}
				{@render articleImage(segment.url, segment.alt)}
			{:else if segment.kind === 'link'}
				<a
					class="reader-link"
					data-read-source={segment.sourceStart}
					href={segment.url}
					target="_blank"
					rel="noopener noreferrer">{segment.text}</a
				>
			{:else}
				{segment.text}
			{/if}
		{/each}
	</div>
{/if}

<ImageLightbox image={lightboxImage} onclose={() => (lightboxImage = null)} />

<style>
	.reader-content {
		background-image: linear-gradient(
			to bottom,
			var(--reader-read-background) 0 var(--reader-read-height),
			transparent var(--reader-read-height)
		);
		/* Driven by the synced Appearance settings via custom properties set on an
		   ancestor; the fallbacks reproduce the previous hard-coded defaults. */
		font-size: var(--reader-font-size, 1.0625rem);
		line-height: var(--reader-line-height, 1.8);
		font-family: var(--font-sans, sans-serif);
		overflow-wrap: break-word;
		word-break: break-word;
		/* Preserve exact whitespace/newlines from the token stream. */
		white-space: pre-wrap;
	}

	/* Prevent iOS callout / selection on word tokens. */
	:global(.token) {
		-webkit-touch-callout: none;
		-webkit-user-select: none;
		user-select: none;
	}

	/* Per-token fallback when the CSS Custom Highlight API is unavailable. */
	:global(.token[data-sentence-highlight='true']) {
		background-color: var(--reader-sentence-highlight);
	}

	/* The word whose panel is open. --reader-accent rather than --primary: the
	   latter is tuned as a button fill and only reaches 3.4:1 as text on the dark
	   background, under the 4.5:1 body text needs. */
	:global(.token[data-active='true']),
	:global(.token[data-phrase-anchor='true']) {
		background-color: color-mix(in oklab, var(--reader-accent) 15%, transparent);
		color: var(--reader-accent);
	}

	/* Keyboard focus must be unmistakable inside a wall of text — an underline
	   shift would read as just another enrichment marker. Mouse clicks do not
	   trigger :focus-visible, so this never fires for pointer users. */
	:global(.token:focus-visible) {
		outline: 2px solid var(--reader-accent);
		outline-offset: 2px;
		border-radius: 3px;
	}

	@media (pointer: coarse) {
		:global(.token) {
			cursor: pointer;
		}
	}

	/* Markdown images rendered inline in the token stream. */
	.reader-image-button {
		display: block;
		width: 100%;
		padding: 0;
		border: 0;
		background: none;
		cursor: zoom-in;
	}

	.reader-image-button:focus-visible {
		outline: 2px solid var(--reader-accent);
		outline-offset: 3px;
		border-radius: 0.6rem;
	}

	.reader-image {
		display: block;
		max-width: 100%;
		height: auto;
		margin: 1.25rem auto;
		border-radius: 0.5rem;
	}

	/* Markdown links rendered inline in the token stream. */
	.reader-link {
		color: var(--reader-accent, #3b82f6);
		text-decoration: underline;
		text-decoration-thickness: 1px;
		text-underline-offset: 2px;
		cursor: pointer;
	}

	/* ── Markdown render mode ──────────────────────────────────────────────
	   When the article is Markdown the document is laid out as real block
	   elements, so the pre-wrap whitespace handling of the plain token stream is
	   replaced by normal block flow. Word tokens inside keep their interactivity
	   and styling (the .token rules above still apply). */
	.reader-markdown {
		white-space: normal;
	}

	.reader-heading {
		font-weight: 650;
		line-height: 1.3;
		margin: 1.6em 0 0.6em;
	}
	.reader-heading:first-child {
		margin-top: 0;
	}
	:global(h1.reader-heading) {
		font-size: 1.6em;
	}
	:global(h2.reader-heading) {
		font-size: 1.35em;
	}
	:global(h3.reader-heading) {
		font-size: 1.18em;
	}
	:global(h4.reader-heading),
	:global(h5.reader-heading),
	:global(h6.reader-heading) {
		font-size: 1.05em;
	}

	.reader-markdown p {
		margin: 0 0 1em;
	}

	.reader-list {
		margin: 0 0 1em;
		padding-left: 1.6em;
	}
	.reader-list-unordered {
		list-style: disc;
	}
	.reader-list-ordered {
		list-style: decimal;
	}
	.reader-list li {
		margin: 0.2em 0;
	}

	/* One comment of a thread. A reply carries the rail its parent's replies
	   share, the same line quote nesting draws — the fold lives on the comment,
	   so the rail is drawn per comment rather than per quote level. */
	.reader-comment.is-reply {
		margin: 0 0 1em;
		padding-left: 0.9em;
		border-left: 2px solid var(--color-border, #d4d4d8);
	}
	.reader-comment > :global(*:last-child) {
		margin-bottom: 0;
	}
	.reader-comment-head {
		display: flex;
		align-items: baseline;
		gap: 0.4em;
	}
	/* The fold control sits in the gutter of the author line, close enough to
	   read as part of it and large enough to hit on a phone. */
	.reader-fold {
		flex: none;
		display: inline-flex;
		align-items: center;
		justify-content: center;
		width: 1.5em;
		height: 1.5em;
		margin-left: -0.35em;
		border: 0;
		border-radius: 0.35rem;
		background: none;
		color: var(--color-muted-foreground, #6b7280);
		cursor: pointer;
	}
	.reader-fold:hover,
	.reader-fold:focus-visible {
		background: var(--color-muted, #f4f4f5);
	}
	.reader-fold-count {
		border: 0;
		background: none;
		padding: 0;
		color: var(--color-muted-foreground, #6b7280);
		font-family: inherit;
		font-size: 0.8em;
		cursor: pointer;
	}
	.reader-fold-count:hover {
		text-decoration: underline;
	}

	/* Copy controls — one on each comment's author line, one beside each link in
	   a thread. They stay in the layout at all times (hidden by opacity, never by
	   display) so revealing one never shifts the text under the reader's eyes. */
	.reader-copy {
		flex: none;
		display: inline-flex;
		align-items: center;
		justify-content: center;
		width: 1.5em;
		height: 1.5em;
		padding: 0;
		border: 0;
		border-radius: 0.35rem;
		background: none;
		color: var(--color-muted-foreground, #6b7280);
		cursor: pointer;
		vertical-align: middle;
		align-self: center;
		opacity: 0;
		transition: opacity 120ms ease;
	}
	.reader-copy-comment {
		margin-left: auto;
	}
	.reader-copy-link {
		margin-left: 0.1em;
	}
	.reader-copy:hover,
	.reader-copy:focus-visible {
		opacity: 1;
		background: var(--color-muted, #f4f4f5);
	}
	.reader-copy:focus-visible {
		outline: 2px solid var(--reader-accent);
		outline-offset: 2px;
	}
	/* Reveal on the comment the pointer or the keyboard is in, and on the link
	   whose control the pointer is heading for. */
	.reader-comment:hover .reader-copy,
	.reader-comment:focus-within .reader-copy,
	.reader-link:hover + .reader-copy-link {
		opacity: 1;
	}
	/* No hover on a touch screen: the controls have to be visible to be found. */
	@media (pointer: coarse) {
		.reader-copy {
			opacity: 1;
		}
	}

	@media (max-width: 480px) {
		.reader-comment.is-reply {
			padding-left: 0.6em;
		}
	}

	/* One level of quote nesting. In a comment thread this is one reply level,
	   so the rail is the thread line; the indentation is deliberately small
	   because a deep chain multiplies it (the backend caps the depth at 6). */
	.reader-quote {
		margin: 0 0 1em;
		padding: 0.1em 0 0.1em 0.9em;
		border-left: 2px solid var(--color-border, #d4d4d8);
	}
	.reader-quote > :global(*:last-child) {
		margin-bottom: 0;
	}
	/* A quote that is not a comment is someone quoting: keep the muted italic
	   look block quotes have always had in the reader. */
	.reader-quote.is-quotation {
		color: var(--color-muted-foreground, #6b7280);
		font-style: italic;
	}
	/* The author line of a comment reads as a label, not as a section heading. */
	.reader-comment :global(h4.reader-heading),
	.reader-quote.is-comment :global(h4.reader-heading),
	.reader-markdown > :global(h4.reader-heading) {
		margin-bottom: 0.35em;
		color: var(--color-muted-foreground, #6b7280);
		font-size: 1em;
		font-weight: 600;
	}

	@media (max-width: 480px) {
		.reader-quote {
			padding-left: 0.6em;
		}
	}

	.reader-pre {
		margin: 0 0 1em;
		padding: 0.9em 1em;
		overflow-x: auto;
		border-radius: 0.5rem;
		background: var(--color-muted, #f4f4f5);
		font-size: 0.9em;
		line-height: 1.5;
		white-space: pre;
	}
	.reader-pre code {
		font-family:
			ui-monospace, SFMono-Regular, 'SF Mono', Menlo, Consolas, 'Liberation Mono', monospace;
	}

	/* Inline emphasis marks applied to interactive word tokens. */
	:global(.reader-inline-code) {
		font-family:
			ui-monospace, SFMono-Regular, 'SF Mono', Menlo, Consolas, 'Liberation Mono', monospace;
		font-size: 0.9em;
		padding: 0.1em 0.3em;
		border-radius: 0.25rem;
		background: var(--color-muted, #f4f4f5);
	}

	.reader-table-wrap {
		margin: 0 0 1em;
		overflow-x: auto;
	}
	.reader-table {
		border-collapse: collapse;
		width: 100%;
		font-size: 0.95em;
	}
	.reader-table th,
	.reader-table td {
		border: 1px solid var(--color-border, #d4d4d8);
		padding: 0.4em 0.7em;
		text-align: left;
		vertical-align: top;
	}
	.reader-table th {
		font-weight: 650;
		background: var(--color-muted, #f4f4f5);
	}

	.reader-hr {
		margin: 1.6em 0;
		border: 0;
		border-top: 1px solid var(--color-border, #d4d4d8);
	}
</style>
