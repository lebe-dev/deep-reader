# article-extraction-quality Specification

## Purpose

Ensures web article extraction rejects degraded navigation-chrome or truncated primary conversions in favor of local Readability, keeps adjacent inline link labels separated as distinct words, and records extraction diagnostics across backend and Android.

## Requirements

### Requirement: Degraded primary extraction triggers Readability fallback
The extraction chain MUST evaluate the cleaned output of the primary conversion service for basic prose quality before accepting it. When the output looks like navigation chrome, link-dominated markup, or a truncated non-prose stub, the chain SHALL fall back to the local Readability extractor and compare the two results.

#### Scenario: Primary returns a mega-menu dump
- **WHEN** the primary conversion service returns HTTP 200 with content dominated by short navigation labels and link density above the prose threshold
- **THEN** the extraction chain runs the local Readability fallback
- **AND** selects the Readability result when it contains substantially more prose sentences

#### Scenario: Primary returns a truncated fragment
- **WHEN** the primary conversion service returns HTTP 200 with cleaned text that ends mid-word or lacks sentence-ending punctuation while local Readability succeeds with longer prose
- **THEN** the extraction chain selects the Readability result

#### Scenario: Primary returns valid article prose
- **WHEN** the primary conversion service returns HTTP 200 with normal prose paragraphs and sentence punctuation
- **THEN** the extraction chain accepts the primary result without invoking the local Readability fallback

#### Scenario: Fallback fails after primary quality rejection
- **WHEN** the primary conversion service fails the quality gate and the local Readability fallback fails or returns an error
- **THEN** the extraction chain keeps the primary result so ingestion degrades gracefully instead of failing unnecessarily

### Requirement: Rejected primary extraction refunds daily budget units
When the extraction chain rejects a primary conversion result via the quality gate and adopts the Readability fallback, it SHALL refund the reserved daily budget unit for that attempt.

#### Scenario: Quality-gate fallback refunds budget
- **WHEN** the extraction chain reserves a unit, rejects the primary result on quality grounds, and accepts the Readability result
- **THEN** the reserved budget unit is refunded

#### Scenario: Accepted primary keeps budget spent
- **WHEN** the extraction chain reserves a unit and accepts the primary result (either directly or because Readability did not beat it)
- **THEN** the reserved budget unit remains consumed

### Requirement: Adjacent inline links preserve word boundaries
When converting extracted Markdown or HTML into plain text, adjacent inline links and adjacent inline elements MUST NOT have their visible labels concatenated without whitespace.

#### Scenario: Adjacent Markdown links are separated
- **WHEN** Markdown-to-text conversion receives consecutive inline links such as `[Books](/book)[Movies](/movies)[Series](/series)`
- **THEN** the resulting plain text contains spaces between labels (`Books Movies Series`) rather than a single fused token

#### Scenario: Adjacent tag links are separated
- **WHEN** Markdown-to-text conversion receives consecutive tag links such as `[#Tag One](/tag/one)[#Tag Two](/tag/two)`
- **THEN** the resulting plain text separates the tags with a space (`#Tag One #Tag Two`)

#### Scenario: Punctuation directly following a link stays attached
- **WHEN** an inline link is immediately followed by punctuation such as `[Word](/word),` or `[Word](/word).`
- **THEN** no extra space is inserted before the punctuation

#### Scenario: Android Readability preserves boundaries between adjacent inline elements
- **WHEN** Android Readability HTML-to-text conversion encounters adjacent inline elements with non-empty text and no intervening whitespace
- **THEN** a single space is inserted between their text runs unless the next run begins with closing punctuation

### Requirement: Extraction diagnostics record conversion metadata
The primary extractor and chain MUST log conversion metadata on backend and Android without exposing full article bodies, including the conversion method, raw Markdown size, cleaned text size, and any quality-gate or fallback decision.

#### Scenario: Successful primary conversion logs method and sizes
- **WHEN** the primary conversion service returns a successful response
- **THEN** the logs include the reported conversion method, raw content length, and cleaned text length

#### Scenario: Quality-gate rejection logs reason and outcome
- **WHEN** the quality gate triggers a Readability fallback
- **THEN** the logs include the rejection reason and which extractor's result was selected
