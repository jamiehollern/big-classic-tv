# The remote

The Fire TV Cube (3rd gen) remote, top to bottom. "Reaches the app" means Big Classic TV
gets a key event for it. Rows marked *to confirm* come from Amazon's documentation and
have not been checked on this Cube yet: open the app, press the button, and look for
`key KEYCODE_…` in `adb logcat -s BigClassic` (every button that reaches the app is logged).

| Row | Button | Key code | Reaches the app | What it does in Big Classic TV |
|---|---|---|---|---|
| 1 | Power | none (IR/HDMI-CEC to the TV) | No | |
| 2 | Alexa (microphone) | none (voice) | No | |
| 3 | Navigation ring: Up, Down, Left, Right | `DPAD_UP` `DPAD_DOWN` `DPAD_LEFT` `DPAD_RIGHT` | Yes | Live TV: Up/Down zap, Left/Right channel list. Everywhere else: move. |
| 3 | Select (centre) | `DPAD_CENTER` | Yes | Live TV: now/next banner; hold for the guide. Guide: watch; hold to favourite. |
| 4 | Back | `BACK` | Yes | Live TV: previous channel, twice for Home. Home: up one level, then back to live TV. |
| 4 | Home | `HOME` | No, always the Fire TV home screen | |
| 4 | Menu (three lines) | `MENU` | Yes | Opens and closes Home (guide, movies, series, search, settings). |
| 5 | Rewind | `MEDIA_REWIND` | Yes | Movies and catch-up: back 30s. Guide: page up. Live TV: nothing yet. |
| 5 | Play/Pause | `MEDIA_PLAY_PAUSE` | Yes | Movies and catch-up: pause. Guide: favourite the channel. Hold: statistics overlay. Live TV: nothing yet. |
| 5 | Fast forward | `MEDIA_FAST_FORWARD` | Yes | Movies and catch-up: forward 30s. Guide: page down. Live TV: nothing yet. |
| 6 | Volume + / − | none (IR/HDMI-CEC to the TV or soundbar) | No | |
| 6 | Channel up / down | `CHANNEL_UP` `CHANNEL_DOWN` | *To confirm* | Zap, same as Up/Down; in the guide, move a row. |
| 6 | Live TV / guide (TV icon) | `GUIDE` or none | *To confirm*; it may always open Fire TV's own Live tab | If it arrives: opens the guide. |
| 7 | Mute | none (IR/HDMI-CEC) | No | |
| 7 | Settings (cog) | none | No, always Fire TV quick settings | |
| 7 | Recents (two squares) | none | No, always Fire TV recent apps | |
| 8–9 | Prime Video, Netflix, Disney+, Apps | none | No, they launch those apps | |

## What is free to use

Sure: the ring, Select, Back, Menu, Rewind, Play/Pause, Fast forward, and a long press of
any of them. To confirm: Channel up/down and the Live TV button.

Unused today, so candidates for better controls:

- **Rewind / Fast forward on live TV.** Options: jump to the previous / next favourite; or
  jump a category at a time.
- **Play/Pause on live TV.** Options: pause live TV (needs a timeshift buffer, not built);
  or favourite the current channel.
- **Long Back.** Straight to live TV from anywhere in Home.
- **Long Menu.** Search.
- **Long Rewind / Fast forward in the guide.** A day back / forward.

There are no number or colour buttons on this remote, so direct channel-number entry only
works from a keyboard or the Fire TV phone app.
