<script lang="ts">
	// WordPopover — displays word or phrase translation in a floating card
	// anchored just below the clicked token element.
	//
	// We implement a custom floating panel rather than using bits-ui Popover
	// because the bits-ui Popover requires its Trigger to be the reference
	// element, which conflicts with our "click any span" interaction model.

	import { cn } from '$lib/utils';
	import { WORD_POPOVER_ID, type PopoverContent } from './reader-utils';
	import { pendingTranslationLabel } from '$lib/vocab/pending';
	import { syncStatus } from '$lib/sync/store.svelte';

	interface Props {
		content: PopoverContent | null;
		anchorEl: HTMLElement | null;
		/**
		 * BCP 47 tag of the translation (the user's target language). Tagged on the
		 * translated runs only: without it a screen reader reads Russian with an
		 * English voice, which is not "accented" but unintelligible.
		 */
		lang: string;
		onclose: () => void;
	}

	let { content, anchorEl, lang, onclose }: Props = $props();

	// A tick bumped on scroll/resize so the position recomputes and the panel
	// stays glued to its token. Without it, the panel keeps its initial fixed
	// viewport coordinates while the text scrolls underneath, so the tooltip
	// "drifts away" from the word it describes.
	let reflowTick = $state(0);

	$effect(() => {
		if (!content || !anchorEl) return;
		let frame = 0;
		function reflow() {
			if (frame) return;
			frame = requestAnimationFrame(() => {
				frame = 0;
				reflowTick++;
			});
		}
		window.addEventListener('scroll', reflow, { capture: true, passive: true });
		window.addEventListener('resize', reflow);
		return () => {
			window.removeEventListener('scroll', reflow, true);
			window.removeEventListener('resize', reflow);
			if (frame) cancelAnimationFrame(frame);
		};
	});

	// Recompute position whenever anchor, content, or the reflow tick changes.
	let rect = $derived.by(() => {
		reflowTick; // track for recomputation on scroll/resize
		if (!anchorEl || !content) return null;
		return anchorEl.getBoundingClientRect();
	});

	// Position the panel just below (or above if close to viewport bottom).
	// The panel is `position: fixed`, so coordinates are viewport-relative —
	// getBoundingClientRect() already returns viewport-relative values, so we
	// must NOT add window.scrollY (doing so pushed the panel off-screen by the
	// scroll amount once the user scrolled down — it looked like "no tooltip").
	let style = $derived.by(() => {
		if (!rect) return '';
		const vw = window.innerWidth;
		const vh = window.innerHeight;
		const panelW = Math.min(288, vw - 24); // w-72 = 288px, respect viewport

		// Horizontal: align left edge with token, clamp to viewport.
		let left = rect.left;
		if (left + panelW > vw - 8) left = vw - panelW - 8;
		if (left < 8) left = 8;

		// Vertical: below token by default; above if insufficient space.
		const spaceBelow = vh - rect.bottom;
		const isAbove = spaceBelow < 160;

		return isAbove
			? `left:${left}px;top:${rect.top - 6}px;transform:translateY(-100%)`
			: `left:${left}px;top:${rect.bottom + 6}px`;
	});

	// Close when clicking outside the popover. We use a window listener instead
	// of a full-screen backdrop so that clicking a *different* token re-targets
	// the popover in a single click (a backdrop would swallow that click and
	// force a second tap).
	$effect(() => {
		if (!content || !anchorEl) return;
		function onPointerDown(e: PointerEvent) {
			const t = e.target as HTMLElement | null;
			// Token clicks are handled by the renderer (re-target / sentence).
			if (t?.closest('.token') || t?.closest('[role="tooltip"]')) return;
			onclose();
		}
		window.addEventListener('pointerdown', onPointerDown, true);
		return () => window.removeEventListener('pointerdown', onPointerDown, true);
	});

	// Escape closes the panel. Focus is left where it is: the keyboard reader is
	// standing on the word the panel described and expects to carry on from there.
	$effect(() => {
		if (!content) return;
		function onKeydown(e: KeyboardEvent) {
			if (e.key !== 'Escape') return;
			e.stopPropagation();
			onclose();
		}
		window.addEventListener('keydown', onKeydown);
		return () => window.removeEventListener('keydown', onKeydown);
	});

	/**
	 * Shown in place of the translation of a word the user just saved: the entry
	 * exists locally the moment they ask for it, and its translation arrives when
	 * the outbox reaches POST /api/translate — which offline means "later"
	 * (WORD-CACHE-ARCH.md §18). The wording follows the connection, so an offline
	 * save never claims to be translating; it flips on its own when the network
	 * returns, and again when the translation lands.
	 */
	const pendingLabel = $derived(pendingTranslationLabel(syncStatus.online));

	const phraseTypeLabel: Record<string, string> = {
		idiom: 'Idiom',
		phrasal_verb: 'Phrasal verb',
		term: 'Term'
	};
</script>

{#if content && anchorEl}
	<!-- Floating panel -->
	<div
		class={cn(
			'bg-popover text-popover-foreground ring-foreground/10 fixed z-50 w-72 rounded-md p-4 text-sm shadow-md ring-1',
			'animate-in fade-in-0 zoom-in-95 duration-100'
		)}
		{style}
		id={WORD_POPOVER_ID}
		role="tooltip"
		aria-live="polite"
	>
		{#if content.kind === 'phrase'}
			<div class="flex flex-col gap-2">
				<span
					class={cn(
						'self-start rounded px-1.5 py-0.5 text-xs font-medium',
						content.phraseType === 'idiom'
							? 'bg-purple-100 text-purple-700 dark:bg-purple-900/40 dark:text-purple-300'
							: content.phraseType === 'phrasal_verb'
								? 'bg-blue-100 text-blue-700 dark:bg-blue-900/40 dark:text-blue-300'
								: 'bg-amber-100 text-amber-700 dark:bg-amber-900/40 dark:text-amber-300'
					)}
				>
					{phraseTypeLabel[content.phraseType] ?? content.phraseType}
				</span>
				<p class="leading-snug font-semibold">{content.original}</p>
				{#if content.translationOrDefinition}
					<p class="text-muted-foreground leading-relaxed" {lang}>
						{content.translationOrDefinition}
					</p>
				{:else}
					<p class="text-muted-foreground text-sm italic">{pendingLabel}</p>
				{/if}
				{#if content.fromVocab}
					<!-- Marks the translation as the user's own, captured elsewhere,
						 rather than the model's reading of THIS article (§10.4). -->
					<span
						class="bg-secondary text-secondary-foreground self-start rounded px-1.5 py-0.5 text-[10px] font-medium"
					>
						my words
					</span>
					{#if content.seenCount}
						<p class="text-muted-foreground text-xs">
							looked up {content.seenCount}
							{content.seenCount === 1 ? 'time' : 'times'} before
						</p>
					{/if}
				{/if}
			</div>
		{:else}
			<div class="flex flex-col gap-2">
				<div class="flex items-center justify-between gap-2">
					<p class="leading-snug font-semibold">{content.original}</p>
					{#if content.cefrLevel}
						<span
							class="bg-secondary text-secondary-foreground rounded px-1.5 py-0.5 text-[10px] font-medium tabular-nums"
						>
							{content.cefrLevel}
						</span>
					{/if}
				</div>
				{#if content.lemma && content.lemma !== content.original}
					<p class="text-muted-foreground text-xs italic">{content.lemma}</p>
				{/if}
				{#if content.translation}
					<p class="leading-relaxed" {lang}>{content.translation}</p>
				{:else}
					<p class="text-muted-foreground text-sm italic">{pendingLabel}</p>
				{/if}
				{#if content.fromGlossary}
					<span
						class="self-start rounded bg-amber-100 px-1.5 py-0.5 text-[10px] font-medium text-amber-700 dark:bg-amber-900/40 dark:text-amber-300"
					>
						glossary
					</span>
				{/if}
				{#if content.fromVocab}
					<span
						class="bg-secondary text-secondary-foreground self-start rounded px-1.5 py-0.5 text-[10px] font-medium"
					>
						my words
					</span>
					{#if content.seenCount}
						<p class="text-muted-foreground text-xs">
							looked up {content.seenCount}
							{content.seenCount === 1 ? 'time' : 'times'} before
						</p>
					{/if}
				{/if}
			</div>
		{/if}
	</div>
{/if}
