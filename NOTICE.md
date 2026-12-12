# Attribution

`extension/tvnav.js` adapts the TV arrow-key navigation from Silo Server's
community fork:

- Discussion: https://github.com/Silo-Server/silo-server/discussions/6003
  ("Web app: get around with a TV remote's arrow keys")
- Source: https://github.com/cavnfox-lab/silo-server
  - commit `9057c555134113d6407f6dc06a5425ec603a2c01`
    `feat(web): move focus with the arrow keys on TV browsers`
  - commit `9696a31cd1fca1a04b1453c3a2b69c8fba646138`
    `fix(web): let TV arrow keys pass closed pickers and start near the screen edge`
- Original file: `web/src/lib/tvNavigation.ts` and its test.

Silo Server is licensed AGPL-3.0-or-later. The adapted extension is distributed
under the same license. The changes are noted at the top of `extension/tvnav.js`:
activation on any browser for the Steam Deck, card-level focus units, skipping the
carousel viewport/row headings/arrows, intercepting the carousel's own scroll and
the star rating's vertical arrows, row and landmark scoping, a card focus ring,
Enter-as-play/pause in the player, Escape/Backspace/GoBack keys, text-field
handling, modal-aware Back, an F8 toggle and a `?tvnav=debug` HUD.

Silo's name and logo are trademarks of Silo Media L.L.C. This is an independent
test tool, not an official Silo project.
