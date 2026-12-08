# API Token Reveal Dialog Specification

## ADDED Requirements

### Requirement: Wrap long plaintext API tokens inside the reveal modal

The "Token created" reveal dialog in Settings > API SHALL wrap long plaintext tokens within the modal's maximum width so the dialog never stretches past its width constraint and the Copy button remains fully inside the modal.

#### Scenario: Newly created Read-Write API token fits within modal bounds
- **WHEN** the user creates a new API token (59-character `dr_<public_id>_<secret>` format) and the "Token created" dialog opens on desktop or mobile viewports
- **THEN** the dialog width does not exceed `max-w-md` (or `calc(100% - 2rem)` on narrow screens)
- **AND** the token text wraps cleanly across lines inside its `<code>` container (`min-w-0 break-all`)
- **AND** the Copy icon button (`shrink-0`) stays aligned inside the modal content area and remains clickable

#### Scenario: Long token name does not overflow modal header
- **WHEN** the user creates a token with a 64-character name without spaces
- **THEN** the dialog title wraps within the modal width without pushing controls outside the dialog
