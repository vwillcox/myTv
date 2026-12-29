"""What 24seven.FM's public feeds say, read without anything from Music Assistant.

The feeds are described at https://24seven.fm/developers.php (schema version 1).
"""

from __future__ import annotations

import html
import re
import unicodedata
from dataclasses import dataclass
from datetime import UTC, datetime
from typing import Any
from urllib.parse import urlsplit

# The feed asks for no more than one read in this many seconds.
MIN_REFRESH = 10
# A response older than this isn't believed, as the feed's documentation suggests.
MAX_AGE = 60


@dataclass(frozen=True)
class Station:
    """One of the stations."""

    id: str
    name: str
    description: str
    domain: str
    genres: tuple[str, ...] = ()

    @property
    def stream_url(self) -> str:
        """Return the public stream, 192 kbps AAC."""
        return f"https://{self.domain}/live"

    @property
    def feed_url(self) -> str:
        """Return the now-playing feed."""
        return f"https://{self.domain}/now-playing.php"

    @property
    def queue_url(self) -> str:
        """Return the list of songs to come, soonest first."""
        return f"https://{self.domain}/soap/FM24sevenJSON.php?action=GetQueue"

    @property
    def history_url(self) -> str:
        """Return the list of songs played, latest first."""
        return f"https://{self.domain}/soap/FM24sevenJSON.php?action=GetHistory"

    @property
    def logo_url(self) -> str:
        """Return the station's logo."""
        return f"https://{self.domain}/images/logos/logo.png"


# The stations listed at https://24seven.fm/station-feeds.json in December 2026. Kept here rather than
# fetched, so they're there when the registry can't be reached.
STATIONS: dict[str, Station] = {
    station.id: station
    for station in (
        Station("80s", "1980s.FM", "Vintage nostalgia and 80s hits.", "1980s.fm", ("Pop", "Rock")),
        Station("afm", "Adagio.FM", "Classical music and compositions.", "adagio.fm", ("Classical",)),
        Station("dfm", "Death.FM", "Hard-hitting metal and heavy tracks.", "death.fm", ("Metal",)),
        Station(
            "efm",
            "Entranced.FM",
            "Ethereal, ambient chillout and electronic music.",
            "entranced.fm",
            ("Ambient", "Electronic"),
        ),
        Station(
            "sst",
            "StreamingSoundtracks.com",
            "Film scores and video game soundtracks.",
            "streamingsoundtracks.com",
            ("Soundtrack",),
        ),
    )
}


@dataclass(frozen=True)
class Song:
    """A song the station has played."""

    play_id: str
    title: str
    artist: str
    album: str
    duration: int | None
    artwork_url: str | None

    def is_called(self, stream_title: str) -> bool:
        """Whether the title sent inside the stream ("Artist - Title") names this song."""
        named = _plain(stream_title)
        return bool(named) and named in {
            _plain(f"{self.artist} - {self.title}"),
            _plain(f"{self.artist} - {self.album} - {self.title}"),
            _plain(f"{self.artist} - {self.title} - {self.album}"),
        }


def parse_song(data: Any, now: datetime | None = None) -> Song | None:
    """
    Return the song a now-playing response names, or None when it names none worth showing.

    :param data: The decoded JSON.
    :param now: The time to judge the response's age by.
    """
    if not isinstance(data, dict) or data.get("schema_version") != 1:
        return None
    track = data.get("track")
    if data.get("status") != "playing" or not isinstance(track, dict):
        return None
    try:
        generated = datetime.fromisoformat(str(data["generated_at"]))
        age = ((now or datetime.now(UTC)) - generated).total_seconds()
    except (KeyError, ValueError, TypeError):
        return None
    # Either way: a server clock that runs a little ahead is as good as one a little behind.
    if abs(age) > MAX_AGE:
        return None
    title = _text(track.get("title"))
    if not title:
        return None
    duration = track.get("duration_seconds")
    return Song(
        play_id=_text(track.get("play_id")),
        title=title,
        artist=_text(track.get("artist")),
        album=_text(track.get("album")),
        duration=int(duration) if isinstance(duration, int | float) and duration > 0 else None,
        artwork_url=_https(data.get("artwork_url")),
    )


@dataclass(frozen=True)
class ListedSong:
    """A song on a station's queue or history."""

    title: str
    # The history leaves this out.
    artist: str
    album: str
    duration: int | None
    image_url: str | None


def parse_list(data: Any) -> list[ListedSong]:
    """
    Return the songs in a queue or history response, in its order.

    Who asked for a song, and what they said, is in there too and is left out: the station's own
    public feed leaves them out as well.

    :param data: The decoded JSON.
    """
    songs = []
    for entry in data if isinstance(data, list) else []:
        if not isinstance(entry, dict) or not (title := _listed(entry.get("Track"))):
            continue
        length = str(entry.get("Length") or "")
        songs.append(
            ListedSong(
                title=title,
                artist=_listed(entry.get("Artist")),
                album=_listed(entry.get("Album")),
                duration=int(length) // 1000 or None if length.isdecimal() else None,
                image_url=_https(entry.get("CoverLink")),
            )
        )
    return songs


def _listed(value: Any) -> str:
    """Return a name from a list as it's usually written: they come as "Fixx, The" and in HTML."""
    return re.sub(r"^([^,]+), (The|A|An)$", r"\2 \1", html.unescape(_text(value)).strip())


def _text(value: Any) -> str:
    return value.strip() if isinstance(value, str) else ""


def _https(value: Any) -> str | None:
    if isinstance(value, str) and urlsplit(value).scheme == "https":
        return value
    return None


def _plain(text: str) -> str:
    """Reduce a name to its letters and digits, for comparing the stream's with the feed's."""
    text = unicodedata.normalize("NFKD", text.casefold())
    return re.sub(r"[\W_]+", "", "".join(c for c in text if not unicodedata.combining(c)))
