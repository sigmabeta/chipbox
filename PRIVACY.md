# Privacy

Chipbox has no accounts and no third-party analytics or advertising SDKs. Release and
nightly builds send a small amount of anonymous **Telemetry** to a server the maintainer
runs, so the maintainer can see whether a release works and which screens get used. This
page lists everything that is sent. The decision record is
[`docs/adr/0004-device-telemetry.md`](docs/adr/0004-device-telemetry.md).

## Turning it off

Telemetry is **on by default**. Switch it off in **Settings → Privacy → Share usage and
crash data**. From that moment nothing new is recorded, anything still waiting
to be sent is deleted at the next send attempt instead of being sent, and later launches
send nothing (not even the app-open Event) until you switch it back on.

## What is sent

Each **Event** is a small record with a name, a time and a few fields:

| Event | When | Fields |
| --- | --- | --- |
| `app_open` | Once per launch, when the app starts. | none |
| `screen_view` | Each time the screen changes from the previous one. | `screen`: the screen's type, such as `Settings` or `GameDetail`. Never which game, artist, playlist or search it shows. |
| `crash` | On the next launch after a crash (Android and desktop), or at once in the browser. Crashes from before Telemetry first ran on this install are never sent; in the browser a crash is held in memory until it is sent, so it is lost if the tab closes first. | The exception's type, the thread it was thrown on, and the code locations in its stack: each frame's class, method, source file and line (including library and system frames) and the exception types it chains; in the browser, the function names and the script's name, line and column. It also carries the names of the parts of the app that logged errors just before it. Error messages, and the names and paths of your files, are left out. In rare cases a line of an error message that looks exactly like a code location, or a one-word error name, can be included. |
| `error` | When the app logs an error. At most once per part of the app, and a capped number per session. | `operation`: the name of the part of the app that logged the error. The error text itself is never sent. |
| `play` | When a play counts toward playback history. | `track_pseudonym`, `game_pseudonym` and `artist_pseudonyms`: opaque hashes made from the titles, never the titles themselves. `game_pseudonym` is left out when the game is unknown. The chip platform, the file extension and the track's length. |
| `search_performed` | When a search's results have finished loading. A search replaced by a newer one before it finishes is not counted. | `result_count`: how many results it found, never the search text. `screen`: the screen's type (`Search`). |
| `action` | When you use one of the listed controls: favorite toggled, playlist created or changed, rescan started or finished, folder added or removed, or a setting changed. | `action`: which action, from a fixed list. `detail`: a fixed value such as `kind=track` or `normalize_volume=on`, never free text. A finished rescan also carries how many games, tracks, failures and skipped files it found. |

Every Event carries the same description of the app and device it came from:

- **Install id**: a random id created on first launch. It identifies this installation of
  the app, not you or your device, and is not derived from anything on the device.
- **Session id**: a random id created on each launch, which groups that launch's Events.
- The app's version, version code, build branch and whether it is a release or a development build.
- The platform (`android`, `desktop` or `web`), the operating system's version, the device
  model name (Android only) and the processor architecture. Anything the platform does not
  report cheaply is sent as `unknown`.

New kinds of Event are added only by a reviewed code change, and this page is updated with it.

## What is never sent

The one exception is the rare text a `crash` can include, described above.

- Your music: no file names, folder paths, track, game or artist names, tags or playlist names.
- Search text, and the arguments of any screen (which game, artist or playlist you opened).
- Names, email addresses, account ids, advertising ids, phone numbers or contacts.
- Hardware identifiers, IP-derived location, or anything else that could identify you or
  your device across installations.

Like any web request, sending Events reveals your network address to the receiving server;
the app never puts it, or any location, into the Events themselves.

## Retention and deletion

Events are kept for **365 days** and then deleted. There is no per-user deletion request,
because nothing links Events to a person: to start over with a new Install id, clear the
app's data (Android), delete the app-data folder (desktop) or clear the site's data
(browser). Events already sent stay until they expire.

## Development builds and forks

The server address and its write-only token are supplied when a release or nightly is
built; they are not in this repository. A build without them, including any build from a
clone or fork of this repository, sends nothing at all and does not even create the
Telemetry queue. The browser app's token is visible to anyone who loads it; it only
allows adding Events, not reading them.
