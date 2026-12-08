<!-- API & MCP settings (Settings > API, backend-only for token management).
     Displays live PUBLIC_API_ENABLED / MCP_ENABLED status from ServerInfo,
     manages personal API tokens (/api/tokens), and provides the MCP endpoint
     and client configuration snippet. -->
<script lang="ts">
	import { onMount } from 'svelte';
	import { liveQuery } from 'dexie';
	import { toast } from 'svelte-sonner';
	import { browser } from '$app/environment';
	import * as Alert from '$lib/components/ui/alert';
	import { Badge } from '$lib/components/ui/badge';
	import { Button } from '$lib/components/ui/button';
	import * as Card from '$lib/components/ui/card';
	import * as Dialog from '$lib/components/ui/dialog';
	import { Input } from '$lib/components/ui/input';
	import { Label } from '$lib/components/ui/label';
	import * as Select from '$lib/components/ui/select';
	import {
		createApiToken,
		deleteApiToken,
		listApiTokens,
		OfflineError,
		updateApiToken
	} from '$lib/api';
	import { db, SYNC_STATE_ID } from '$lib/db';
	import { captureError } from '$lib/sentry';
	import { syncStatus } from '$lib/sync/store.svelte';
	import type { ApiTokenScope, ApiTokenView, ServerInfo } from '$lib/types';
	import CheckIcon from '@lucide/svelte/icons/check';
	import CopyIcon from '@lucide/svelte/icons/copy';
	import InfoIcon from '@lucide/svelte/icons/info';
	import KeyIcon from '@lucide/svelte/icons/key';
	import Loader2Icon from '@lucide/svelte/icons/loader-2';
	import PlusIcon from '@lucide/svelte/icons/plus';
	import TriangleAlertIcon from '@lucide/svelte/icons/triangle-alert';

	const MAX_NAME_LEN = 64;

	const SCOPE_OPTIONS: { value: ApiTokenScope; label: string }[] = [
		{ value: 'read', label: 'Read only' },
		{ value: 'write', label: 'Write' }
	];

	let serverInfo = $state<ServerInfo | undefined>(undefined);
	let configuredServerUrl = $state<string | undefined>(undefined);

	let tokens = $state<ApiTokenView[]>([]);
	let loading = $state(true);
	let loadError = $state<string | undefined>(undefined);
	let busyId = $state<string | undefined>(undefined);

	// Create dialog
	let createOpen = $state(false);
	let createName = $state('');
	let createScope = $state<ApiTokenScope>('read');
	let creating = $state(false);

	// One-time plaintext token reveal dialog
	let revealToken = $state<string | undefined>(undefined);
	let revealName = $state('');
	let copiedKey = $state<string | undefined>(undefined);

	// Edit dialog
	let editTarget = $state<ApiTokenView | undefined>(undefined);
	let editName = $state('');
	let editScope = $state<ApiTokenScope>('read');
	let savingEdit = $state(false);

	// Revoke confirmation dialog
	let deleteTarget = $state<ApiTokenView | undefined>(undefined);
	let deleting = $state(false);

	const online = $derived(syncStatus.online);
	const bothDisabled = $derived(
		serverInfo !== undefined && !serverInfo.public_api_enabled && !serverInfo.mcp_enabled
	);

	const origin = $derived.by(() => {
		const raw = configuredServerUrl?.trim();
		if (raw) return raw.replace(/\/$/, '');
		if (browser) return window.location.origin;
		return 'https://your-server';
	});

	const mcpEndpoint = $derived(`${origin}/api/mcp`);

	const mcpConfigSnippet = $derived(
		JSON.stringify(
			{
				mcpServers: {
					'deep-reader': {
						url: mcpEndpoint,
						headers: {
							Authorization: 'Bearer <YOUR_TOKEN>'
						}
					}
				}
			},
			null,
			2
		)
	);

	onMount(() => {
		const sub = liveQuery(() => db.sync_state.get(SYNC_STATE_ID)).subscribe({
			next(state) {
				if (state?.serverInfo) serverInfo = state.serverInfo;
				configuredServerUrl = state?.serverUrl;
			},
			error(err) {
				console.error('[settings] api serverInfo liveQuery error', err);
			}
		});

		void load();

		return () => sub.unsubscribe();
	});

	async function load() {
		loading = true;
		loadError = undefined;
		try {
			tokens = await listApiTokens();
		} catch (err) {
			if (err instanceof OfflineError) {
				loadError = 'offline';
			} else {
				loadError = err instanceof Error ? err.message : String(err);
			}
		} finally {
			loading = false;
		}
	}

	function openCreate() {
		createName = '';
		createScope = 'read';
		createOpen = true;
	}

	async function handleCreate() {
		const name = createName.trim();
		if (!name) return;

		creating = true;
		try {
			const res = await createApiToken({ name, scope: createScope });
			tokens = [res.item, ...tokens];
			createOpen = false;
			revealToken = res.token;
			revealName = res.item.name;
			toast.success(`"${res.item.name}" created`);
		} catch (err) {
			toast.error('Could not create the API token');
			captureError(err, { area: 'api', extra: { action: 'api-token-create' } });
		} finally {
			creating = false;
		}
	}

	function openEdit(t: ApiTokenView) {
		editTarget = t;
		editName = t.name;
		editScope = t.scope;
	}

	async function handleEdit() {
		const target = editTarget;
		const name = editName.trim();
		if (!target || !name) return;

		savingEdit = true;
		try {
			const updated = await updateApiToken(target.id, { name, scope: editScope });
			tokens = tokens.map((t) => (t.id === target.id ? updated : t));
			editTarget = undefined;
			toast.success('Token updated');
		} catch (err) {
			toast.error('Could not update the API token');
			captureError(err, { area: 'api', extra: { action: 'api-token-update' } });
		} finally {
			savingEdit = false;
		}
	}

	async function handleDelete() {
		const target = deleteTarget;
		if (!target) return;

		deleting = true;
		busyId = target.id;
		try {
			await deleteApiToken(target.id);
			tokens = tokens.filter((t) => t.id !== target.id);
			deleteTarget = undefined;
			toast(`"${target.name}" revoked`);
		} catch (err) {
			toast.error('Could not revoke the API token');
			captureError(err, { area: 'api', extra: { action: 'api-token-delete' } });
		} finally {
			deleting = false;
			busyId = undefined;
		}
	}

	async function copyText(text: string, key: string, message: string) {
		try {
			await navigator.clipboard.writeText(text);
			copiedKey = key;
			toast.success(message);
			setTimeout(() => {
				if (copiedKey === key) copiedKey = undefined;
			}, 2000);
		} catch {
			toast.error('Could not copy to the clipboard.');
		}
	}

	function scopeLabel(scope: ApiTokenScope): string {
		return scope === 'write' ? 'Write' : 'Read only';
	}

	function formatDate(value: string | null): string {
		if (!value) return '-';
		const date = new Date(value);
		return Number.isNaN(date.getTime()) ? '-' : date.toLocaleDateString();
	}
</script>

<div class="space-y-4">
	<!-- Feature Status -->
	<Card.Root>
		<Card.Header>
			<Card.Title>Feature Status</Card.Title>
			<Card.Description>
				Server-level flags controlling external REST API and MCP access.
			</Card.Description>
		</Card.Header>

		<Card.Content class="space-y-4">
			{#if !serverInfo}
				<p class="text-muted-foreground text-sm">Loading server status...</p>
			{:else}
				<div class="divide-border divide-y rounded-md border">
					<div class="flex items-center justify-between gap-4 px-3 py-2.5">
						<div class="min-w-0">
							<code class="text-xs font-medium">PUBLIC_API_ENABLED</code>
							<p class="text-muted-foreground text-xs">
								Versioned REST endpoints under <code>/api/v1/*</code>.
							</p>
						</div>
						<Badge variant={serverInfo.public_api_enabled ? 'default' : 'secondary'}>
							{serverInfo.public_api_enabled ? 'Enabled' : 'Disabled'}
						</Badge>
					</div>

					<div class="flex items-center justify-between gap-4 px-3 py-2.5">
						<div class="min-w-0">
							<code class="text-xs font-medium">MCP_ENABLED</code>
							<p class="text-muted-foreground text-xs">
								Model Context Protocol endpoint at <code>/api/mcp</code>.
							</p>
						</div>
						<Badge variant={serverInfo.mcp_enabled ? 'default' : 'secondary'}>
							{serverInfo.mcp_enabled ? 'Enabled' : 'Disabled'}
						</Badge>
					</div>
				</div>

				{#if bothDisabled}
					<Alert.Root>
						<InfoIcon />
						<Alert.Title>Public API and MCP are disabled</Alert.Title>
						<Alert.Description>
							You can create and manage API tokens now, and enable access when ready by setting
							<code>PUBLIC_API_ENABLED=true</code> and/or <code>MCP_ENABLED=true</code> in the server
							environment and restarting the server.
						</Alert.Description>
					</Alert.Root>
				{/if}
			{/if}
		</Card.Content>
	</Card.Root>

	<!-- API Tokens -->
	<Card.Root>
		<Card.Header>
			<Card.Title>API Tokens</Card.Title>
			<Card.Description>
				Personal bearer tokens for scripts, CLI tools, and MCP clients. Tokens are hashed on the
				server and shown only once at creation.
			</Card.Description>
		</Card.Header>

		<Card.Content class="space-y-4">
			{#if !online}
				<p class="text-muted-foreground text-sm">
					You're offline. Connect to the server to manage API tokens.
				</p>
			{:else if loading}
				<p class="text-muted-foreground text-sm">Loading API tokens...</p>
			{:else if loadError === 'offline'}
				<p class="text-muted-foreground text-sm">
					Couldn't reach the server. Check your connection and try again.
				</p>
				<Button variant="outline" size="sm" onclick={load}>Retry</Button>
			{:else if loadError}
				<p class="text-destructive text-sm">Couldn't load API tokens: {loadError}.</p>
				<Button variant="outline" size="sm" onclick={load}>Retry</Button>
			{:else}
				{#if tokens.length === 0}
					<p class="text-muted-foreground text-sm">
						No API tokens yet. Create one to authenticate external clients.
					</p>
				{:else}
					<ul class="space-y-2">
						{#each tokens as t (t.id)}
							<li class="rounded-lg border p-3">
								<div class="flex flex-col gap-3 sm:flex-row sm:items-start sm:justify-between">
									<div class="flex min-w-0 items-start gap-2.5">
										<KeyIcon class="text-muted-foreground mt-0.5 size-4 shrink-0" />
										<div class="min-w-0 space-y-1">
											<div class="flex flex-wrap items-center gap-2">
												<p class="truncate font-medium">{t.name}</p>
												<Badge variant={t.scope === 'write' ? 'default' : 'secondary'}>
													{scopeLabel(t.scope)}
												</Badge>
											</div>
											<p class="text-muted-foreground text-xs">
												<code>{t.prefix}...</code>
											</p>
											<p class="text-muted-foreground text-xs">
												Created {formatDate(t.created_at)} · Last used {formatDate(t.last_used_at)}
											</p>
										</div>
									</div>
									<div class="flex shrink-0 flex-wrap items-center gap-1.5">
										<Button variant="outline" size="sm" onclick={() => openEdit(t)}>Edit</Button>
										<Button
											variant="ghost"
											size="sm"
											disabled={busyId === t.id}
											onclick={() => (deleteTarget = t)}
										>
											{#if busyId === t.id}
												<Loader2Icon class="size-4 animate-spin" />
											{/if}
											Revoke
										</Button>
									</div>
								</div>
							</li>
						{/each}
					</ul>
				{/if}

				<Button variant="outline" size="sm" onclick={openCreate}>
					<PlusIcon class="size-4" />
					Create token
				</Button>
			{/if}
		</Card.Content>
	</Card.Root>

	<!-- MCP -->
	<Card.Root>
		<Card.Header>
			<div class="flex flex-wrap items-center justify-between gap-2">
				<Card.Title>MCP</Card.Title>
				{#if serverInfo}
					<Badge variant={serverInfo.mcp_enabled ? 'default' : 'secondary'}>
						{serverInfo.mcp_enabled ? 'Enabled' : 'Disabled'}
					</Badge>
				{/if}
			</div>
			<Card.Description>
				Connect AI assistants to your library and vocabulary over Streamable HTTP MCP.
			</Card.Description>
		</Card.Header>

		<Card.Content class="space-y-4">
			<div class="space-y-1.5">
				<Label>Endpoint URL</Label>
				<div class="flex min-w-0 items-center gap-2">
					<code class="bg-muted min-w-0 flex-1 truncate rounded-md border px-3 py-2 text-xs">
						{mcpEndpoint}
					</code>
					<Button
						class="shrink-0"
						variant="outline"
						size="icon"
						aria-label="Copy MCP endpoint URL"
						onclick={() => copyText(mcpEndpoint, 'mcp-url', 'Endpoint URL copied.')}
					>
						{#if copiedKey === 'mcp-url'}
							<CheckIcon class="size-4" />
						{:else}
							<CopyIcon class="size-4" />
						{/if}
					</Button>
				</div>
			</div>

			<div class="space-y-1.5">
				<div class="flex items-center justify-between gap-2">
					<Label>Client configuration snippet</Label>
					<Button
						variant="ghost"
						size="sm"
						onclick={() => copyText(mcpConfigSnippet, 'mcp-json', 'MCP config copied.')}
					>
						{#if copiedKey === 'mcp-json'}
							<CheckIcon class="size-4" />
						{:else}
							<CopyIcon class="size-4" />
						{/if}
						Copy JSON
					</Button>
				</div>
				<pre class="bg-muted overflow-x-auto rounded-md border p-3 text-xs"><code
						>{mcpConfigSnippet}</code
					></pre>
			</div>
		</Card.Content>
	</Card.Root>
</div>

<!-- Create token dialog -->
<Dialog.Root bind:open={createOpen}>
	<Dialog.Content class="max-w-md">
		<Dialog.Header>
			<Dialog.Title>Create API token</Dialog.Title>
			<Dialog.Description>
				Choose a descriptive name and permission scope for this token.
			</Dialog.Description>
		</Dialog.Header>

		<div class="grid gap-3 py-2">
			<div class="grid gap-1.5">
				<Label for="token-create-name">Name</Label>
				<Input
					id="token-create-name"
					bind:value={createName}
					maxlength={MAX_NAME_LEN}
					placeholder="Claude Desktop"
				/>
			</div>

			<div class="grid gap-1.5">
				<Label for="token-create-scope">Scope</Label>
				<Select.Root
					type="single"
					value={createScope}
					onValueChange={(v) => {
						if (v === 'read' || v === 'write') createScope = v;
					}}
				>
					<Select.Trigger id="token-create-scope" class="w-full">
						{scopeLabel(createScope)}
					</Select.Trigger>
					<Select.Content>
						{#each SCOPE_OPTIONS as opt (opt.value)}
							<Select.Item value={opt.value} label={opt.label} />
						{/each}
					</Select.Content>
				</Select.Root>
			</div>
		</div>

		<Dialog.Footer class="mt-2 flex justify-end gap-2">
			<Button variant="outline" onclick={() => (createOpen = false)} disabled={creating}>
				Cancel
			</Button>
			<Button onclick={handleCreate} disabled={creating || createName.trim().length === 0}>
				{#if creating}
					<Loader2Icon class="size-4 animate-spin" />
				{/if}
				Create
			</Button>
		</Dialog.Footer>
	</Dialog.Content>
</Dialog.Root>

<!-- One-time plaintext token reveal dialog -->
<Dialog.Root
	open={revealToken !== undefined}
	onOpenChange={(v) => {
		if (!v) revealToken = undefined;
	}}
>
	<Dialog.Content class="max-w-md grid-cols-[minmax(0,1fr)]">
		<Dialog.Header>
			<Dialog.Title class="break-words">Token created: {revealName}</Dialog.Title>
			<Dialog.Description>
				Copy your new personal API token now. For security reasons, it cannot be viewed again after
				you close this dialog.
			</Dialog.Description>
		</Dialog.Header>

		<div class="min-w-0 space-y-3 py-2">
			<Alert.Root variant="destructive">
				<TriangleAlertIcon />
				<Alert.Title>Save this token now</Alert.Title>
				<Alert.Description>
					This secret is shown only once. If you lose it, revoke this token and create a new one.
				</Alert.Description>
			</Alert.Root>

			<div class="flex min-w-0 items-start gap-2">
				<code
					class="bg-muted min-w-0 flex-1 break-all rounded-md border px-3 py-2 font-mono text-xs select-all"
				>
					{revealToken}
				</code>
				<Button
					class="shrink-0"
					variant="outline"
					size="icon"
					aria-label="Copy API token"
					onclick={() => revealToken && copyText(revealToken, 'reveal-token', 'Token copied.')}
				>
					{#if copiedKey === 'reveal-token'}
						<CheckIcon class="size-4" />
					{:else}
						<CopyIcon class="size-4" />
					{/if}
				</Button>
			</div>
		</div>

		<Dialog.Footer class="mt-2 flex justify-end">
			<Button onclick={() => (revealToken = undefined)}>Done</Button>
		</Dialog.Footer>
	</Dialog.Content>
</Dialog.Root>

<!-- Edit token dialog -->
<Dialog.Root
	open={editTarget !== undefined}
	onOpenChange={(v) => {
		if (!v) editTarget = undefined;
	}}
>
	<Dialog.Content class="max-w-md">
		<Dialog.Header>
			<Dialog.Title>Edit API token</Dialog.Title>
			<Dialog.Description>
				Update the token name or scope. The token secret does not change.
			</Dialog.Description>
		</Dialog.Header>

		<div class="grid gap-3 py-2">
			<div class="grid gap-1.5">
				<Label for="token-edit-name">Name</Label>
				<Input id="token-edit-name" bind:value={editName} maxlength={MAX_NAME_LEN} />
			</div>

			<div class="grid gap-1.5">
				<Label for="token-edit-scope">Scope</Label>
				<Select.Root
					type="single"
					value={editScope}
					onValueChange={(v) => {
						if (v === 'read' || v === 'write') editScope = v;
					}}
				>
					<Select.Trigger id="token-edit-scope" class="w-full">
						{scopeLabel(editScope)}
					</Select.Trigger>
					<Select.Content>
						{#each SCOPE_OPTIONS as opt (opt.value)}
							<Select.Item value={opt.value} label={opt.label} />
						{/each}
					</Select.Content>
				</Select.Root>
			</div>
		</div>

		<Dialog.Footer class="mt-2 flex justify-end gap-2">
			<Button variant="outline" onclick={() => (editTarget = undefined)} disabled={savingEdit}>
				Cancel
			</Button>
			<Button onclick={handleEdit} disabled={savingEdit || editName.trim().length === 0}>
				{#if savingEdit}
					<Loader2Icon class="size-4 animate-spin" />
				{/if}
				Save
			</Button>
		</Dialog.Footer>
	</Dialog.Content>
</Dialog.Root>

<!-- Revoke confirmation dialog -->
<Dialog.Root
	open={deleteTarget !== undefined}
	onOpenChange={(v) => {
		if (!v) deleteTarget = undefined;
	}}
>
	<Dialog.Content class="max-w-md">
		<Dialog.Header>
			<Dialog.Title>Revoke "{deleteTarget?.name}"?</Dialog.Title>
			<Dialog.Description>
				Any client using this token will immediately lose access. This action cannot be undone.
			</Dialog.Description>
		</Dialog.Header>

		<Dialog.Footer class="mt-2 flex justify-end gap-2">
			<Button variant="outline" onclick={() => (deleteTarget = undefined)} disabled={deleting}>
				Cancel
			</Button>
			<Button variant="destructive" onclick={handleDelete} disabled={deleting}>
				{#if deleting}
					<Loader2Icon class="size-4 animate-spin" />
				{/if}
				Revoke
			</Button>
		</Dialog.Footer>
	</Dialog.Content>
</Dialog.Root>
