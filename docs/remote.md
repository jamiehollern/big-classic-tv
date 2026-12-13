# The remote

The Fire TV Cube (3rd gen) remote, top to bottom. "Reaches the app" means Big Classic TV
gets a key event for it. Checked on this Cube on 13 Dec 2026 by pressing each button and
reading `adb logcat -s BigClassic` (every button that reaches the app is logged as
`key KEYCODE_…`).

| Row | Button | Key code | Reaches the app | What it does in Big Classic TV |
|---|---|---|---|---|
| 1 | Power | none (IR/HDMI-CEC to the TV) | No | |
| 2 | Alexa (microphone) | none (voice) | No | |
| 3 | Navigation ring: Up, Down, Left, Right | `DPAD_UP` `DPAD_DOWN` `DPAD_LEFT` `DPAD_RIGHT` | Yes | Live TV: Up/Down zap, Left/Right channel list. Everywhere else: move. |
| 3 | Select (centre) | `DPAD_CENTER` | Yes | Live TV: now/next banner, again for record options; hold for the guide. Guide: watch, or record a programme that has not started; hold to favourite. |
| 4 | Back | `BACK` | Yes | Live TV: previous channel, twice for Home; when paused or rewound, back to live. Home: up one level, then back to live TV. |
| 4 | Home | `HOME` | No, always the Fire TV home screen | |
| 4 | Menu (three lines) | `MENU` | Yes | Opens and closes Home (guide, movies, series, search, settings). |
| 5 | Rewind | `MEDIA_REWIND` | Yes | Live TV, movies, recordings and catch-up: rewind at 1×; press again for 2×, 4×, 10×. Guide: page up. |
| 5 | Play/Pause | `MEDIA_PLAY_PAUSE` | Yes | Live TV, movies and catch-up: pause and resume; while rewinding or fast forwarding, watch from there. Guide: favourite the channel. Hold: statistics overlay. |
| 5 | Fast forward | `MEDIA_FAST_FORWARD` | Yes | Same speeds forwards; on live TV only when behind live, ending at live. Guide: page down. |
| 6 | Volume + / − | none (IR/HDMI-CEC to the TV or soundbar) | No | |
| 6 | Channel up / down | `CHANNEL_UP` `CHANNEL_DOWN` | Yes | Zap, same as Up/Down; in the guide, move a row. |
| 6 | Live TV / guide (TV icon) | none | No, nothing arrived when it was pressed | |
| 7 | Mute | none (IR/HDMI-CEC) | No | |
| 7 | Settings (cog) | none | No, always Fire TV quick settings | |
| 7 | Recents (two squares) | none | No, always Fire TV recent apps | |
| 8–9 | Prime Video, Netflix, Disney+, Apps | none | No, they launch those apps | |

## Rewind and fast forward

The first press holds the picture and moves the position at 1×; each further press of the same
button is the next speed (2×, 4×, 10×), and the other button turns round at 1×. The bar shows the
speed and the position as it moves (on live TV, the time of day and how far behind live). Play/Pause
or Select watches from there, Back cancels and returns to where the picture was, and reaching either
end plays from that end. A transport stream cannot be played backwards or fast with hardware decoding,
so the picture follows the search as stills: three or four a second on live TV and recordings, which
are on the device, and about one a second in movies, series and catch-up, where each still is a new
request to the provider (made only after the last one has closed).
In movies, recordings and catch-up, Left and Right still skip 10 seconds.

## What is free to use

The ring, Select, Back, Menu, Rewind, Play/Pause, Fast forward, Channel up/down, and a long
press of any of them. Everything else is taken by Fire OS or goes to the TV.

Unused today, so candidates for better controls:

- **Long Back.** Straight to live TV from anywhere in Home.
- **Long Menu.** Search.
- **Long Rewind / Fast forward in the guide.** A day back / forward.

There are no number or colour buttons on this remote, so direct channel-number entry only
works from a keyboard or the Fire TV phone app.
