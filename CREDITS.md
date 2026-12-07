# Credits and licenses

- **Cameron Pak, [muse-r1](https://github.com/cameronapak/muse-r1)**: native Android Home app, pairing, transport, display history, physical-button foundation, tests and original installation research. Export based on commit `c0dd741f0896f85540625d52be01750672e00eca`. The original [MIT notice](LICENSE) is preserved.
- **youlim-bot, [MUSE Gadget for Rabbit r1](https://github.com/youlim-bot/MUSE-Gadget-for-Rabbit-r1)**: this repository starts from that project at commit `e3f6580`. Korean/Japanese/English UI and interpretation, ElevenLabs integration, camera/photo workflow, keyboard, library, tasks, reading settings, the Android install research and the side-button key map. Its pet game, artwork, trilingual guides and showcase are not carried over; find them there.
- **datasurfer82, built with Claude Code: Charm-style interface (2026-12)**: account avatar and clips, conversation bubbles and cards, gadget commands, music, games, sleep and lock, installer scripts and guides.
- **Meta Muse SDK-derived transport**: see [transport provenance](app/src/main/java/dev/cameronpak/muser1/transport/PROVENANCE.md) and in-file Apache-2.0 notices.
- **Noise Java**: see [cryptography provenance and license](app/src/main/java/com/southernstorm/noise/PROVENANCE.md); preserve vendored headers and license files.
- **Firmware references**: [r1_escape](https://github.com/RabbitHoleEscapeR1/r1_escape), [TurboTheTurtle's archive](https://github.com/TurboTheTurtle/rabbit-r1-firmware), [Andy Yan GSI builds](https://sourceforge.net/projects/andyyan-gsi/), Android GSI/platform-tools and the community recovery sources linked in the guides. No firmware is redistributed.

## Artwork

No character artwork is bundled. The avatar shown is fetched at run time from the signed-in owner's own Muse
account and stays on their device. The pet game of the earlier version, with its pictures and sounds, was removed.

## Services

Product names identify the services involved; this is not an official Rabbit or Meta product.

Weather data: [Open-Meteo](https://open-meteo.com/), [CC BY 4.0 attribution](https://open-meteo.com/en/terms). 
