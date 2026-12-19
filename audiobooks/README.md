# Audiobooks: an audiobook player for the Light Phone III

This branch (`audiobooks`) builds a separate tool, "Audiobooks", from `tool/`. It doesn't change Ask, which is built from `main`.

## What it does

- Remembers your exact spot in every book, saving every few seconds while playing and whenever playback pauses (in the tool, from the lock screen, or when headphones disconnect). Each book keeps its own spot.
- Chapters: PREV CHAPTER goes to the start of this chapter, or to the previous chapter if you're in its first 3 seconds. NEXT CHAPTER and a chapter list are there too. Chapters come from the markers inside an .m4b file, or one file = one chapter.
- -30s and +30s buttons. In books made of several files, skipping crosses into the previous or next file.
- Speed: tap SPEED to step through 0.8x, 1x, 1.1x, 1.2x, 1.3x, 1.5x, 1.75x and 2x. The speed you choose is remembered.
- Keeps playing when you leave the tool or the screen turns off.
- Books are downloaded to the phone, so listening needs no signal.

## Where the books come from

Your own DRM-free audiobook files (MP3, M4B, M4A, AAC, OGG, Opus, FLAC or WAV), for example from Libro.fm, Downpour, LibriVox or CDs you ripped. Audible and Apple Books files are copy-protected and won't play. This tool doesn't remove copy protection.

Light tools can't read the phone's shared storage or the built-in Music tool's files, so the books come from a small server you run yourself:

- `audiobooks/server/book_server.py` keeps the books in one folder. It has an upload page you open in a web browser, and it lets the phone download books. Every request needs a secret key.
- `audiobooks/server/setup.sh` installs it on an Ubuntu server next to the Ask relay. It publishes the server with Tailscale Funnel on port 8443 of the same address Ask uses. Ask keeps port 443.

## Privacy

- **What leaves the phone:** requests to your own server, to list and download books. Nothing else.
- **What stays on the phone:** the downloaded books, your place in each, your speed, the server address and secret key, all in the tool's private storage.
- **What isn't collected:** there are no analytics, tracking, ads or third-party servers.
