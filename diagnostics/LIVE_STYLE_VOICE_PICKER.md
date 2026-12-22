# Style and voice selection on the LIVE page

Request: choose the Style and the voices without leaving LIVE.

- Bottom row: new STYLE and VOICE buttons. A tap opens the list over the middle of the page; a second tap, CLOSE or Android BACK closes it. Tapping the Style name in the header opens the Style list too.
- The registration keys, the header and the bottom row stay usable while the list is open.
- VOICE has a row RIGHT 1 / RIGHT 2 / RIGHT 3 / LEFT to choose the part.
- A pick loads / applies at once and returns to LIVE, exactly like the HOME page: it is the same browser object (`BrowserUi`), with the same remembered positions and the same view-model calls. There is no new Style loading or voice path.
- The voice chips in the header are unchanged: tap = part on/off, hold = EXTERNAL list.

Tests: `tools/ui_preview` `LivePickerTest` (real Compose code at 940x340 and 1180x480 dp). Not a device test.
