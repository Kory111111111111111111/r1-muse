# Project vocabulary

Muse is the remote assistant. This project is a community Android Home app for the Rabbit R1 that connects to it
as a gadget. LineageOS is the separately installed operating system; this repository does not build a ROM.

The avatar is the owner's own Muse character, fetched from their account at run time. Nothing of it is bundled.

Simple mode is the default interface: avatar, tray, conversation, cards. "Show all features" in Settings brings back
the older interface (interpreting, practice, library, desk clock) inherited from the earlier version.

Display history means locally rendered text; clearing it does not delete the remote Muse conversation.
Voice notes are recordings of up to a minute sent to Muse as one turn; they are not streaming dictation.

A gadget command is something Muse can ask the device to do (show a picture, set a timer, show a weather card).
A card is a full-screen answer drawn by the device from data Muse sends.

A gadget app is a small WebAssembly program Muse writes for the device. It runs in a bounded sandbox against a
fixed set of host functions; not every SDK call is implemented. Compatibility means the implemented subset only,
and its status is in [docs/gadget-apps-compatibility.md](docs/gadget-apps-compatibility.md).
