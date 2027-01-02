---
version: alpha
name: tl;dh
description: Dark, calm and local-first. A long voice note compresses into a short, readable signal.
colors:
  primary: "#A50B5E"
  on-primary: "#FDF7FB"
  primary-deep: "#6F063F"
  glow: "#D72B84"
  background: "#08030A"
  on-background: "#FDF7FB"
  surface: "#160815"
  surface-raised: "#1F0C1B"
  on-surface: "#FDF7FB"
  on-surface-muted: "#D7B8CA"
  divider: "#2A1424"
  outline: "#4A2140"
  success: "#34D399"
  danger: "#FB7185"
  unsure: "#FBBF24"
  glass-bar: "rgba(8, 3, 10, 0.62)"
  glass-pane: "rgba(31, 12, 27, 0.72)"
typography:
  display-lg:
    fontFamily: Bricolage Grotesque
    fontSize: 44px
    fontWeight: 700
    lineHeight: 46px
    letterSpacing: -0.02em
  headline-md:
    fontFamily: Bricolage Grotesque
    fontSize: 30px
    fontWeight: 700
    lineHeight: 34px
    letterSpacing: -0.015em
  title-md:
    fontFamily: Bricolage Grotesque
    fontSize: 24px
    fontWeight: 700
    lineHeight: 30px
    letterSpacing: -0.01em
  tldr:
    fontFamily: Bricolage Grotesque
    fontSize: 26px
    fontWeight: 500
    lineHeight: 33px
    letterSpacing: -0.01em
  body-lg:
    fontFamily: Roboto
    fontSize: 16px
    fontWeight: 400
    lineHeight: 24px
  transcript:
    fontFamily: Roboto
    fontSize: 16px
    fontWeight: 400
    lineHeight: 27px
  body-md:
    fontFamily: Roboto
    fontSize: 15px
    fontWeight: 400
    lineHeight: 22px
  label-lg:
    fontFamily: Roboto
    fontSize: 14px
    fontWeight: 500
    lineHeight: 20px
  caption:
    fontFamily: Roboto
    fontSize: 13px
    fontWeight: 400
    lineHeight: 18px
    fontFeature: tnum
  micro:
    fontFamily: Roboto
    fontSize: 12px
    fontWeight: 500
    lineHeight: 16px
    fontFeature: tnum
rounded:
  control: 12px
  inner: 14px
  button: 16px
  group: 20px
  full: 9999px
spacing:
  xs: 4px
  sm: 8px
  md: 12px
  lg: 16px
  margin: 20px
  section: 28px
  section-lg: 32px
components:
  button-primary:
    backgroundColor: "{colors.primary}"
    textColor: "{colors.on-primary}"
    typography: "{typography.body-lg}"
    rounded: "{rounded.button}"
    height: 52px
    padding: 20px
  button-secondary:
    backgroundColor: "{colors.background}"
    textColor: "{colors.on-surface}"
    typography: "{typography.body-md}"
    rounded: "{rounded.button}"
    height: 52px
  button-danger:
    backgroundColor: "{colors.background}"
    textColor: "{colors.danger}"
    typography: "{typography.body-md}"
    rounded: "{rounded.button}"
    height: 52px
  icon-button:
    backgroundColor: "{colors.background}"
    textColor: "{colors.on-background}"
    rounded: "{rounded.full}"
    size: 48px
  group:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.on-surface}"
    rounded: "{rounded.group}"
    padding: 20px
  group-row-secondary:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.on-surface-muted}"
    typography: "{typography.caption}"
  divider:
    backgroundColor: "{colors.divider}"
    height: 1px
  segmented-track:
    backgroundColor: "{colors.background}"
    textColor: "{colors.on-surface-muted}"
    rounded: "{rounded.button}"
    padding: 4px
  segmented-selected:
    backgroundColor: "{colors.primary}"
    textColor: "{colors.on-primary}"
    typography: "{typography.label-lg}"
    rounded: "{rounded.control}"
    height: 44px
  reply-option:
    backgroundColor: "{colors.surface-raised}"
    textColor: "{colors.on-surface}"
    typography: "{typography.body-md}"
    rounded: "{rounded.inner}"
    height: 56px
  outline-hairline:
    backgroundColor: "{colors.outline}"
    height: 1px
  pill-ready:
    backgroundColor: "rgba(52, 211, 153, 0.14)"
    textColor: "{colors.success}"
    typography: "{typography.micro}"
    rounded: "{rounded.full}"
  pill-unsure:
    backgroundColor: "rgba(251, 191, 36, 0.14)"
    textColor: "{colors.unsure}"
    typography: "{typography.micro}"
    rounded: "{rounded.full}"
  pill-very-unsure:
    backgroundColor: "rgba(251, 113, 133, 0.14)"
    textColor: "{colors.danger}"
    typography: "{typography.micro}"
    rounded: "{rounded.full}"
  pill-recommended:
    backgroundColor: "rgba(215, 43, 132, 0.18)"
    textColor: "{colors.on-surface}"
    typography: "{typography.micro}"
    rounded: "{rounded.full}"
  word-unsure:
    backgroundColor: "rgba(251, 191, 36, 0.15)"
    textColor: "{colors.on-surface}"
    typography: "{typography.transcript}"
  word-very-unsure:
    backgroundColor: "rgba(251, 113, 133, 0.18)"
    textColor: "{colors.on-surface}"
    typography: "{typography.transcript}"
  word-subtle:
    backgroundColor: "{colors.background}"
    textColor: "{colors.on-surface}"
    typography: "{typography.transcript}"
  word-own:
    backgroundColor: "{colors.background}"
    textColor: "{colors.on-surface}"
    typography: "{typography.transcript}"
  word-selected:
    backgroundColor: "rgba(215, 43, 132, 0.34)"
    textColor: "{colors.on-surface}"
    typography: "{typography.transcript}"
    rounded: 4px
  place-pane:
    backgroundColor: "rgba(31, 12, 27, 0.90)"
    textColor: "{colors.on-surface}"
    rounded: "{rounded.group}"
    padding: 18px
  check-line:
    backgroundColor: "{colors.glass-bar}"
    textColor: "{colors.on-surface-muted}"
    typography: "{typography.caption}"
    height: 52px
  row-missing-speech:
    backgroundColor: "rgba(251, 113, 133, 0.14)"
    textColor: "{colors.on-surface}"
    typography: "{typography.label-lg}"
    rounded: "{rounded.inner}"
    height: 48px
  mark-possible-gap:
    backgroundColor: "{colors.background}"
    textColor: "{colors.on-surface-muted}"
    typography: "{typography.micro}"
    rounded: "{rounded.full}"
    height: 24px
  glass-bar:
    backgroundColor: "{colors.glass-bar}"
    textColor: "{colors.on-background}"
  glass-pane:
    backgroundColor: "{colors.glass-pane}"
    textColor: "{colors.on-surface}"
    rounded: "{rounded.full}"
  waveform-idle:
    backgroundColor: "{colors.outline}"
    width: 3px
  waveform-done:
    backgroundColor: "{colors.glow}"
    width: 3px
  waveform-tail:
    backgroundColor: "{colors.primary-deep}"
    width: 4px
  headline:
    backgroundColor: "{colors.background}"
    textColor: "{colors.on-background}"
    typography: "{typography.display-lg}"
  screen-title:
    backgroundColor: "{colors.background}"
    textColor: "{colors.on-background}"
    typography: "{typography.headline-md}"
  settings-title:
    backgroundColor: "{colors.background}"
    textColor: "{colors.on-background}"
    typography: "{typography.title-md}"
  summary:
    backgroundColor: "{colors.background}"
    textColor: "{colors.on-background}"
    typography: "{typography.tldr}"
---

# tl;dh Design System

## Overview

tl;dh turns a long WhatsApp voice note into something you can read in seconds. The interface carries that idea: a long, muted waveform compresses into three short bars and a dot. Everything else stays quiet so the content (the summary, the words to check, the replies) is the loudest thing on screen.

The mood is dark, calm and private. The app works offline; nothing in the visual language suggests clouds, sync or AI magic. It should feel like a precise instrument with one moment of delight per screen, not a dashboard.

**The One Focal Moment Rule.** Each screen has a single moving or emphasized element: the breathing waveform on start, the filling waveform while processing, the summary in large type on the result. Nothing competes with it.

**The Verbatim Rule.** Summaries and replies are built from what was said. The UI says so ("Wörtlich aus dem Transkript, nichts dazuerfunden") and never decorates generated content with sparkles or AI symbols.

Motion is short and physical. Entering elements and state changes use a fast-out, soft-landing curve (cubic-bezier 0.23, 1, 0.32, 1); elements moving on screen use 0.77, 0, 0.175, 1. Pressed controls scale to 0.97 over 160 ms. UI transitions stay under 300 ms; only ambient loops (breathing waveform 2.4 s, frontier blink) are longer. When the system turns animations off, every loop stops and transitions snap.

## Colors

The palette is fixed brand color: a near-black aubergine background, one step of plum surface, and a magenta accent.

- **primary** (#A50B5E) marks the one main action per screen, the selected segment and the active radio. It is never used for body text: as text it fails contrast (2.7:1 on background).
- **glow** (#D72B84) is for large or graphic elements only: the waveform progress, the mark, the semicolon in the wordmark, spinners. Below 18 px it does not reach 4.5:1, so small labels use on-surface on a glow-tinted background instead.
- **surface** and **surface-raised** create depth by stepping up in lightness, not by shadow.
- **on-surface-muted** carries secondary text; **divider** and **outline** separate rows and outline secondary buttons.
- **success**, **danger** and **unsure** are state colors. Unsure (amber) and danger (rose) always come with a second cue: a dotted or wavy underline for words, a text label in pills.

**The Accent Budget Rule.** One filled primary element per screen. If a second thing wants the accent, it gets an outline instead.

## Typography

Two families with separate jobs.

- **Bricolage Grotesque** (bundled, SIL OFL 1.1) is the display voice: the start headline "Long story, short.", screen headlines, the settings title and the summary on the result screen. Bold for headlines, Medium for the summary so longer text stays readable.
- **Roboto** (system sans) does everything else: body, rows, labels, captions.

Numbers, timestamps, percentages and durations use tabular figures (tnum) so counters do not jitter. Text is sentence case everywhere; no all-caps eyebrows. German compound words and long file names must wrap or ellipsize cleanly; numbers and dates are never truncated.

## Layout

A single column on a 4/8 dp rhythm with 20 dp screen margins. Sections are separated by 28–32 dp; rows inside a group by hairline dividers inset to the text start (56 dp after an icon).

Screens are built from a scrolling column with an optional top bar and bottom dock. The primary action lives in the bottom dock, within thumb reach, and stays visible while content scrolls underneath. Touch targets are at least 48 dp; full-width buttons are 52 dp high; reply options 56 dp.

Content is laid out start-aligned. Centering is reserved for single short captions under a button.

## Elevation & Depth

Depth comes from surface steps: background → surface → surface-raised. There are no drop shadows and no glows behind cards.

**The Glass Rule.** Frosted glass appears only on chrome that floats above content, and only while content is actually underneath it:

- **Top bars** (result, settings, processing) are transparent at rest and turn into glass as soon as the content scrolls below them: a 28 dp backdrop blur, a glass-bar tint and a white hairline at 8 % along the bottom edge. The start screen has no top bar; there the same glass covers the status bar only.
- **Bottom docks** (start, processing, setup, error) do the same in reverse: glass while more content is hidden below. The result and the settings have no dock; there the same glass covers the navigation bar only.
- **Floating panes** (the "Session gelöscht" toast, the place pane) are always glass: glass-pane tint, blur, and a lit outline that fades from 18 % white at the top to 4 % at the bottom.

Every pane lies on the opaque background color, so sharp text from below never shows through. Backdrop blur needs Android 12 (RenderEffect); older versions show the same pane without blur, so text contrast never depends on it.

Surfaces and the primary button carry a subtle **lit rim**: a 1 dp border whose white fades from about 9 % (22 % on the button) at the top edge to nothing, like light catching the edge of a pane. It is a nuance, not a border you notice.

## Shapes

Corners scale with size: 12 dp for segmented controls, 14 dp for reply options, 16 dp for buttons, 20 dp for groups, fully round for icon buttons, pills, play buttons and floating panes. The app mark uses a squircle (continuous curvature), which is also the preferred launcher mask.

The mark: three vertical bars of decreasing height (3 : 2 : 1) followed by a dot, on a 108 dp grid with the glyph inside the 66 dp safe zone. The same glyph is the monochrome layer for Android 13 themed icons.

## Components

**Primary button.** Filled primary, on-primary label in body-lg medium, optional 20 dp leading icon, lit rim. Pressed: scale 0.97. Disabled: divider fill, muted label.

**Secondary button.** Transparent with a 1 dp outline border. The danger variant ("Session löschen") uses a danger label and icon, never a filled red block.

**Group.** Surface background, 20 dp corners, lit rim. Holds rows separated by inset dividers. Groups never nest.

**Segmented control.** Recessed track in background color with 4 dp padding; the selected segment fills with primary. Used for the reply tone.

**Radio rows** for model choice: 22 dp ring in outline color, glow ring and dot when selected, title, description and a status line ("Aktiv", "Geladen", "Nicht geladen · 34 MB Download") or a progress bar with "Abbrechen" while downloading. What a phone is too small for is not in the list; one line below says why.

**Pills.** Micro text on a 14–18 % tint of the state color, fully rounded. Always contain words ("Zahl/Betrag · 31 %"), never only a color dot.

**Uncertain words.** Tinted background plus underline: dotted amber for unsure, wavy rose for very unsure. Tapping plays the moment around the word. The same marks appear in the summary, in the check rows and on chips with dates and numbers (there with a warning sign in front), and a legend explains them under the transcript.

**Missing speech.** Where somebody speaks but no words were recognized, a full-width row stands between the words of the transcript: rose tint, play icon, "0:42–1:03 nicht verstanden · anhören". Tapping plays exactly that part, and "stoppen" ends it. The same places open "Stellen prüfen" with their length in a rose pill. If at least 10 seconds or a tenth of the recording are missing, one line with a rose warning sign stands above "Kurz gesagt". Never guess what was said. A sentence that is cut off there ends with "…".

**Possibly missing.** Where only a word or two may be missing, a small outlined "…?" stands in the line, in muted color: it is a hint, not a warning. Tapping plays that moment; the legend under the transcript says "…? hier könnte etwas fehlen", and a screen reader hears it in the flow of the text. Nothing else on the screen mentions it. Below a text from "Schnell" one muted line adds that single words can be missing.

**Check line.** While "Genau" checks a text of "Schnell", one line below the title says so: "Wird genauer geprüft · 45 %", with "Abbrechen". It has no spinner and no bar, because somebody is reading. The same line later offers the accurate text ("12 Unterschiede, davon 2 wichtig", "Genaue Fassung anzeigen"), switches between both, or says in one sentence why there was no check, with "Genauer prüfen". It belongs to the top bar and keeps its height, so the text never moves. Nothing on the screen or in a notification says "fertig" before the last pass is over.

**Differences.** In the accurate text, a wavy rose line with tint means "please check", amber dots without tint mean "unsure, or understood differently by „Schnell“". The quiet mark has no tint, because it is far more frequent and must not disturb reading. Tapping plays the place and opens the place pane with both versions. What only "Schnell" heard is a "…?" in the line, in rose if it is a number, a time or a negation.

**Own words.** What the user has corrected has a thin plain line in muted color and no tint: it is settled, and the eye should pass over it. The legend says "unterstrichen von dir". Where a word was taken out, a small outlined "–" stays in the line. A confirmed word looks like any other.

**Place pane.** Tapping a word or a place without text plays it, highlights it in the text (glow outline and tint) and opens a glass pane at the bottom, on top of the keyboard. First what it is about: the words, the time, what the other recognition understood or what was recognized before. Then one row to change the selection, plus and minus at the side they work on. Then what can be done, as outlined buttons of 48 dp: "„…“ übernehmen", "Selbst tippen", "Stimmt so" (only on marked places; "Hier fehlt nichts" where there is no text), "Zurücksetzen", "Entfernen". While typing, all of that gives way to the place among the words around it, the field, "Abbrechen" and the one filled button "Übernehmen". On a wide, low screen field and buttons share a row; with large letters the buttons stand below each other. Afterwards the same pane says in one sentence what has changed, with "Rückgängig", and goes away after ten seconds. The pane is less see-through than other glass, because there is something to read and to type. It takes up at most 70 % of the height; with large letters its content scrolls.

**A question about a correction.** If nobody can say where a correction belongs in the other text, it comes first under "Stellen prüfen": "Deine Korrektur: „…“, übernehmen?", what stands there now, and two buttons of the same weight. Never guess, and never drop it silently.

**Play button.** Round, outlined, at least 72 × 48 dp, play icon plus timestamp. While playing it fills with primary and shows three equalizer bars. It opens the place pane, which can stop it, too.

**Waveform.** 3 dp bars on a 6 dp pitch. Idle bars use outline color; progress fills them with glow up to a blinking white frontier. The processing waveform is computed from the real loudness of the voice note.

**Toast.** Glass pane with a success check and one sentence, shown for about three seconds after a session is deleted, discarded or expired, or a run is cancelled.

## Do's and Don'ts

- Do keep one filled accent element per screen.
- Do give every state color a second cue (underline style, label text, icon).
- Do use glass only for floating chrome, and only when something is underneath.
- Do return to the start screen with a confirmation after closing a result; never leave old content on screen.
- Do label every icon-only button for TalkBack.
- Do say where text is missing, in the place where it is missing and in copied text.
- Do say in one plain sentence why something does not start right now (memory, heat) and what the user can do. No technical terms.
- Do keep a waiting voice note (interrupted, or before the model is set up) until the user taps "Verwerfen". Back leaves the app or asks; it never deletes.
- Don't change a text somebody is reading. Offer the better one and keep the place.
- Don't let the text move because something above it changed, or because the keyboard comes up, further than it takes to keep the place visible.
- Don't use gradients as backgrounds, glows behind cards, or neon outlines.
- Don't use the accent or glow color for small text.
- Don't use emoji or AI sparkle icons; icons are 24 dp line icons with round caps.
- Don't center whole screens or nest cards in cards.
- Don't animate layout for longer than 300 ms or ignore the system's animation setting.
