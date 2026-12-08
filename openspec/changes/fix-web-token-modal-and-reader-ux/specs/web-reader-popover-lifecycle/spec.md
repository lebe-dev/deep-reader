# Web Reader Popover Lifecycle Specification

## ADDED Requirements

### Requirement: Synchronize word highlight state with popover open state

The web reader SHALL tie token highlight styling and `aria-describedby` to the active popover state so dismissing a tooltip immediately clears the word or phrase highlight.

#### Scenario: Closing tooltip via outside click clears highlight
- **WHEN** the user clicks an annotated word or phrase to open `WordPopover` and then clicks outside the popover and tokens
- **THEN** `WordPopover` closes immediately
- **AND** the active highlight styling and `aria-describedby` are removed from the previously selected word or phrase

#### Scenario: Closing tooltip via Escape clears highlight
- **WHEN** `WordPopover` is open and the user presses `Escape`
- **THEN** `WordPopover` closes immediately
- **AND** the active highlight styling and `aria-describedby` are removed from the previously selected word or phrase

#### Scenario: Opening another overlay or switching articles clears highlight and popover
- **WHEN** `WordPopover` is open and the user opens the sentence menu, sentence sheet, article chat sheet, or navigates to another article
- **THEN** `WordPopover` closes and no stale highlight remains

### Requirement: Prevent closed tooltips from re-opening on vocabulary updates

The web reader SHALL NOT re-open a dismissed word or phrase tooltip when the vocabulary index refreshes in the background.

#### Scenario: Periodic or progress-triggered sync after closing tooltip does not re-open it
- **WHEN** the user clicks a translated word, closes `WordPopover`, and a later background sync or vocabulary refresh emits a new `vocabIndex`
- **THEN** `WordPopover` remains closed
- **AND** the word remains unhighlighted

#### Scenario: Open pending tooltip still updates live when translation arrives
- **WHEN** the user taps a manually saved word whose translation is pending and keeps `WordPopover` open while the translation arrives via sync
- **THEN** `WordPopover` updates in place to display the received translation
