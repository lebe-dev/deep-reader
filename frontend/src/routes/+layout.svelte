<script lang="ts">
	import '../app.css';
	import { onMount } from 'svelte';
	import favicon from '$lib/assets/favicon.svg';
	import { ModeWatcher, mode, theme } from 'mode-watcher';
	import { page } from '$app/state';
	import { navigating } from '$app/stores';
	import { goto, afterNavigate } from '$app/navigation';
	import { Toaster } from '$lib/components/ui/sonner';
	import { Button, buttonVariants } from '$lib/components/ui/button';
	import { Separator } from '$lib/components/ui/separator';
	import * as DropdownMenu from '$lib/components/ui/dropdown-menu';
	import LibraryIcon from '@lucide/svelte/icons/library';
	import SettingsIcon from '@lucide/svelte/icons/settings';
	import BookMarkedIcon from '@lucide/svelte/icons/book-marked';
	import AppLogo from '$lib/components/AppLogo.svelte';
	import SunIcon from '@lucide/svelte/icons/sun';
	import MoonIcon from '@lucide/svelte/icons/moon';
	import CoffeeIcon from '@lucide/svelte/icons/coffee';
	import CastleIcon from '@lucide/svelte/icons/castle';
	import CheckIcon from '@lucide/svelte/icons/check';
	import ArrowUpIcon from '@lucide/svelte/icons/arrow-up';
	import { cn } from '$lib/utils';
	import {
		READER_THEME_OPTIONS,
		resolveReaderTheme,
		applyReaderTheme,
		isDarkReaderTheme
	} from '$lib/reader-theme';
	import { readerFullscreen } from '$lib/reader-fullscreen.svelte';
	import { scrollBehavior } from '$lib/a11y';
	import { initSync } from '$lib/sync/store.svelte';
	import { bootstrapPWA } from '$lib/pwa/bootstrap';
	import { isNative } from '$lib/platform';
	import { connectState, initConnect } from '$lib/platform/connect.svelte';
	import { initNativeUI, syncStatusBar } from '$lib/platform/native-ui';
	import { authState, refreshAuth } from '$lib/auth/store.svelte';
	import { captureError } from '$lib/sentry';
	import UpdateBanner from '$lib/components/UpdateBanner.svelte';
	import MarkdownBudgetBanner from '$lib/components/MarkdownBudgetBanner.svelte';

	let { children } = $props();

	// App-wide render error boundary. A synchronous throw during a component's
	// render or in a `$derived`/`$effect` (e.g. mapping a backend array that came
	// back null) is NOT caught by SvelteKit's `handleError` hook — it surfaces as
	// an uncaught error and never reaches Sentry, leaving a blank screen. Catching
	// it here gives the user a recoverable fallback and reports it deliberately.
	function reportRenderError(error: unknown) {
		console.error('[ui] render error', error);
		captureError(error, { area: 'ui', extra: { path: page.url.pathname } });
	}

	// Routes that render without the app chrome and are reachable before login.
	const AUTH_ROUTES = ['/setup', '/login'];

	let syncStarted = false;

	onMount(async () => {
		// PWA machinery (service worker, update banner, hourly update checks) is
		// web-only: on native the app shell is a local bundle and no SW is
		// registered (MOBILE-ARCH.md §9, D6).
		if (!isNative()) bootstrapPWA();

		// Native chrome: hide the splash and wire the Android back button (§12).
		void initNativeUI();

		// Native must resolve its server-URL gate before any auth/network work (§7).
		// On web this is an immediate no-op (same-origin ⇒ already configured).
		await initConnect();
		if (connectState.serverConfigured) refreshAuth();
	});

	// Always land at the top when navigating between pages. The reader window
	// scroll (set via scrollIntoView for position restore) otherwise leaks into
	// Library / Settings, since SvelteKit's automatic scroll reset is unreliable
	// in SPA mode. The reader restores its own position later, in TokenRenderer's
	// onMount, so this never fights the reading-position restore. Anchor links
	// (URLs with a hash) keep their native scroll-into-view behaviour.
	afterNavigate((nav) => {
		if (nav.to?.url.hash) return;
		window.scrollTo(0, 0);
	});

	// Auth guard: route between /setup, /login and the app based on auth state,
	// and start background sync once authenticated. Re-runs on auth/path changes.
	$effect(() => {
		const path = page.url.pathname;

		// Native onboarding gate (§7): until a server URL is configured, route to
		// /connect and let nothing else run. No-op on web (always configured).
		if (connectState.ready && !connectState.serverConfigured) {
			if (path !== '/connect') goto('/connect');
			return;
		}

		if (!authState.checked) return;

		if (authState.initialized === false) {
			if (path !== '/setup') goto('/setup');
			return;
		}
		if (!authState.authenticated) {
			if (path !== '/login') goto('/login');
			return;
		}
		// Authenticated: keep the user out of the onboarding/auth pages and sync.
		if (AUTH_ROUTES.includes(path) || path === '/connect') {
			goto('/');
			return;
		}
		if (!syncStarted) {
			syncStarted = true;
			initSync();
		}
	});

	// The content destinations, labelled. Settings is NOT here: it is a rarely
	// visited, icon-only control, so it lives with the other trailing icon
	// buttons (theme, scroll-to-top) rather than among the labelled links.
	const navItems = [
		{ href: '/', label: 'Library', icon: LibraryIcon },
		{ href: '/words', label: 'Words', icon: BookMarkedIcon }
	];

	function isActive(href: string): boolean {
		if (href === '/') return page.url.pathname === '/';
		return page.url.pathname.startsWith(href);
	}

	// Show the app chrome only for an authenticated user on a non-auth route.
	const showChrome = $derived(authState.authenticated && !AUTH_ROUTES.includes(page.url.pathname));

	// Active reading theme, derived from mode-watcher.
	const currentTheme = $derived(resolveReaderTheme(mode.current, theme.current));

	// Keep the native status bar in step with the theme (no-op on web, §12).
	$effect(() => {
		void syncStatusBar(isDarkReaderTheme(currentTheme));
	});

	// Minimal-chrome reading: auto-hide the sticky header when scrolling down in
	// the reader and reveal it on scroll up, so the text owns the screen. Limited
	// to the reader route — forms elsewhere want the header to stay put.
	let headerHidden = $state(false);
	const isReader = $derived(page.url.pathname.startsWith('/article/'));

	// True while the header's theme menu is open. The menu (bits-ui) locks body
	// scroll on open and restores it on close — those programmatic scroll jumps
	// would otherwise be read as "scrolled down" and hide the header out from
	// under the open menu (and keep it hidden until you scroll back to the top).
	let themeMenuOpen = $state(false);
	let lastScrollY = 0;
	// performance.now() deadline during which scroll events only update the
	// baseline and make no hide/show decision — covers the async scroll-lock
	// restore that fires just after the menu closes.
	let ignoreScrollUntil = 0;

	$effect(() => {
		if (!isReader) {
			headerHidden = false;
			return;
		}
		lastScrollY = window.scrollY;
		function onScroll() {
			const y = window.scrollY;
			// While the menu is open or settling after close, track position only.
			if (themeMenuOpen || performance.now() < ignoreScrollUntil) {
				lastScrollY = y;
				return;
			}
			if (y < 80) headerHidden = false;
			else if (y > lastScrollY + 6) headerHidden = true;
			else if (y < lastScrollY - 6) headerHidden = false;
			lastScrollY = y;
		}
		window.addEventListener('scroll', onScroll, { passive: true });
		return () => window.removeEventListener('scroll', onScroll);
	});

	// Keep the header visible while the menu is open; on close, resync the
	// baseline and briefly ignore the scroll-lock restore jump.
	$effect(() => {
		if (themeMenuOpen) {
			headerHidden = false;
			return;
		}
		lastScrollY = window.scrollY;
		ignoreScrollUntil = performance.now() + 300;
	});

	// "Back to top" button in the header, shown once the page has scrolled
	// down a bit. Independent of the reader's auto-hide behaviour above and
	// active on every route that has the app chrome.
	let showScrollTop = $state(false);
	const SCROLL_TOP_THRESHOLD = 120;

	$effect(() => {
		if (!showChrome) return;
		function onScroll() {
			showScrollTop = window.scrollY > SCROLL_TOP_THRESHOLD;
		}
		onScroll();
		window.addEventListener('scroll', onScroll, { passive: true });
		return () => window.removeEventListener('scroll', onScroll);
	});

	function scrollToTop() {
		window.scrollTo({ top: 0, behavior: scrollBehavior() });
	}

	const MAIN_CONTENT_ID = 'main-content';

	// Skip link: the first thing Tab reaches, so a keyboard or switch user can
	// jump the header on every page instead of walking it again each navigation.
	// Focus is moved explicitly — the browser's own hash behaviour is unreliable
	// in an SPA, and scrolling without moving focus leaves the next Tab back at
	// the top of the header.
	function skipToContent(event: MouseEvent) {
		event.preventDefault();
		const target = document.getElementById(MAIN_CONTENT_ID);
		if (!target) return;
		target.focus();
		target.scrollIntoView({ block: 'start', behavior: 'auto' });
	}
</script>

<svelte:head>
	<link rel="icon" href={favicon} />
</svelte:head>

<ModeWatcher />
<Toaster richColors closeButton position="bottom-right" />

{#if $navigating}
	<div
		class="fixed inset-x-0 top-0 z-50 h-[2px] overflow-hidden"
		role="progressbar"
		aria-label="Loading"
	>
		<div class="nav-bar bg-primary absolute h-full w-1/2"></div>
	</div>
{/if}

<svelte:boundary onerror={reportRenderError}>
	{#if !authState.checked && page.url.pathname !== '/connect'}
		<div class="bg-background min-h-svh"></div>
	{:else if showChrome}
		<div class="bg-background text-foreground flex min-h-svh flex-col">
			<a href="#{MAIN_CONTENT_ID}" onclick={skipToContent} class="skip-link">Skip to content</a>
			{#if !readerFullscreen.active}
				{#if !isNative()}
					<UpdateBanner />
				{/if}
				<MarkdownBudgetBanner />
				<header
					data-reader-header
					class={cn(
						'bg-background/95 supports-[backdrop-filter]:bg-background/60 sticky top-0 z-40 w-full border-b pt-[env(safe-area-inset-top)] backdrop-blur transition-transform duration-300',
						headerHidden && '-translate-y-full'
					)}
				>
					<div class="mx-auto flex h-14 w-full max-w-3xl items-center gap-2 px-4">
						<!-- The mark carries the identity on its own; the wordmark that
							 used to sit beside it is gone at every width. -->
						<a href="/" class="mr-2 flex items-center" aria-label="Deep Reader">
							<AppLogo class="size-6" />
						</a>

						<Separator orientation="vertical" class="mx-1 h-6" />

						<nav class="flex items-center gap-1" aria-label="Main">
							{#each navItems as item (item.href)}
								{@const Icon = item.icon}
								<Button
									href={item.href}
									variant="ghost"
									size="sm"
									aria-current={isActive(item.href) ? 'page' : undefined}
									class={cn(
										'gap-2',
										isActive(item.href) ? 'text-foreground bg-accent' : 'text-muted-foreground'
									)}
								>
									<Icon class="size-4" />
									<span>{item.label}</span>
								</Button>
							{/each}
						</nav>

						<div class="ml-auto flex items-center gap-1">
							{#if showScrollTop}
								<Button
									variant="ghost"
									size="icon"
									onclick={scrollToTop}
									aria-label="Scroll to top"
									title="Scroll to top"
									class="animate-in fade-in zoom-in-95 duration-150"
								>
									<ArrowUpIcon class="size-4" />
								</Button>
							{/if}
							<DropdownMenu.Root bind:open={themeMenuOpen}>
								<DropdownMenu.Trigger
									class={buttonVariants({ variant: 'ghost', size: 'icon' })}
									aria-label="Reading theme"
									title="Reading theme"
								>
									{#if currentTheme === 'sky-castle'}
										<CastleIcon class="size-4" />
									{:else if currentTheme === 'dark'}
										<MoonIcon class="size-4" />
									{:else if currentTheme === 'sepia'}
										<CoffeeIcon class="size-4" />
									{:else}
										<SunIcon class="size-4" />
									{/if}
								</DropdownMenu.Trigger>
								<DropdownMenu.Content align="end" class="w-36">
									{#each READER_THEME_OPTIONS as opt (opt.value)}
										<DropdownMenu.Item onSelect={() => applyReaderTheme(opt.value)}>
											{#if opt.value === 'light'}
												<SunIcon class="size-4" />
											{:else if opt.value === 'sepia'}
												<CoffeeIcon class="size-4" />
											{:else if opt.value === 'sky-castle'}
												<CastleIcon class="size-4" />
											{:else}
												<MoonIcon class="size-4" />
											{/if}
											{opt.label}
											{#if currentTheme === opt.value}
												<CheckIcon class="ml-auto size-4" />
											{/if}
										</DropdownMenu.Item>
									{/each}
								</DropdownMenu.Content>
							</DropdownMenu.Root>
							<Button
								href="/settings"
								variant="ghost"
								size="icon"
								aria-label="Settings"
								title="Settings"
								aria-current={isActive('/settings') ? 'page' : undefined}
								class={cn(isActive('/settings') ? 'text-foreground bg-accent' : '')}
							>
								<SettingsIcon class="size-4" />
							</Button>
						</div>
					</div>
				</header>
			{/if}

			<!-- tabindex="-1" makes the skip link's target focusable without adding a
				 tab stop of its own. -->
			<main
				id={MAIN_CONTENT_ID}
				tabindex="-1"
				class={cn(
					'mx-auto w-full max-w-3xl flex-1 px-4 focus:outline-none',
					readerFullscreen.active ? 'pt-[calc(env(safe-area-inset-top)+1rem)] pb-6' : 'py-6'
				)}
			>
				{@render children?.()}
			</main>
		</div>
	{:else}
		<!-- Auth pages render bare, centered. -->
		<div class="bg-background text-foreground flex min-h-svh flex-col">
			{@render children?.()}
		</div>
	{/if}

	{#snippet failed(error, reset)}
		<div
			class="bg-background text-foreground flex min-h-svh flex-col items-center justify-center gap-4 px-4 text-center"
		>
			<h1 class="text-lg font-semibold">Something went wrong</h1>
			<p class="text-muted-foreground max-w-xs text-sm">
				The page hit an unexpected error. Try again, or reload if it persists.
			</p>
			{#if error instanceof Error && error.message}
				<p class="text-muted-foreground max-w-xs font-mono text-xs break-words">{error.message}</p>
			{/if}
			<div class="flex items-center gap-2">
				<Button variant="outline" onclick={reset}>Try again</Button>
				<Button variant="ghost" onclick={() => location.reload()}>Reload</Button>
			</div>
		</div>
	{/snippet}
</svelte:boundary>

<style>
	/* Skip link. Written as plain CSS rather than `sr-only focus:not-sr-only`
	   because those two utilities set `position` in opposite directions and which
	   one wins depends on Tailwind's own output order — not something a skip link
	   should be gambling on. Hidden by moving it out of the viewport, never with
	   display:none, which would also take it out of the tab order. */
	.skip-link {
		position: fixed;
		/* Clear of the notch on the native shells, where the header pads for it. */
		top: max(0.5rem, env(safe-area-inset-top));
		left: 0.5rem;
		z-index: 60;
		padding: 0.5rem 1rem;
		border-radius: var(--radius-md);
		background: var(--color-background);
		color: var(--color-foreground);
		font-size: 0.875rem;
		font-weight: 500;
		box-shadow: 0 2px 10px oklch(0 0 0 / 0.18);
		transform: translateY(-250%);
	}

	.skip-link:focus {
		transform: translateY(0);
		outline: 2px solid var(--color-ring);
		outline-offset: 2px;
	}

	.nav-bar {
		animation: nav-slide 1.2s ease-in-out infinite;
	}

	@keyframes nav-slide {
		0% {
			left: -55%;
		}
		100% {
			left: 110%;
		}
	}
</style>
