"""24seven.FM's five stations as a source for Music Assistant, with live songs and covers."""

from __future__ import annotations

import asyncio
import time
from dataclasses import asdict
from typing import TYPE_CHECKING, Any
from urllib.parse import quote, unquote

import aiohttp
from music_assistant_models.auth import Scope
from music_assistant_models.enums import (
    ContentType,
    ImageType,
    MediaType,
    ProviderFeature,
    StreamType,
)
from music_assistant_models.errors import (
    MediaNotFoundError,
    ProviderUnavailableError,
    UnplayableMediaError,
)
from music_assistant_models.media_items import (
    AudioFormat,
    BrowseFolder,
    ItemMapping,
    MediaItemImage,
    MediaItemMetadata,
    MediaItemType,
    ProviderMapping,
    Radio,
    SearchResults,
)
from music_assistant_models.streamdetails import StreamDetails, StreamMetadata

from music_assistant.controllers.streams.constants import (
    STREAMDETAILS_INBAND_TITLE_HANDOFF_KEY,
    STREAMDETAILS_INBAND_TITLE_KEY,
)
from music_assistant.models.music_provider import MusicProvider

from .feed import MIN_REFRESH, STATIONS, ListedSong, Song, Station, parse_list, parse_song

if TYPE_CHECKING:
    from collections.abc import AsyncGenerator, Callable, Sequence

    from music_assistant_models.config_entries import ConfigEntry, ProviderConfig
    from music_assistant_models.provider import ProviderManifest

    from music_assistant import MusicAssistant
    from music_assistant.models import ProviderInstanceType

SUPPORTED_FEATURES = {
    ProviderFeature.BROWSE,
    ProviderFeature.SEARCH,
    ProviderFeature.LIBRARY_RADIOS,
}


# How long a station's lists are kept before they're asked for again, in seconds.
LISTS_KEPT = 20
# The folders under each station.
COMING_UP = "next"
JUST_PLAYED = "played"


async def setup(
    mass: MusicAssistant, manifest: ProviderManifest, config: ProviderConfig
) -> ProviderInstanceType:
    """Initialize provider(instance) with given configuration."""
    return TwentyFourSevenProvider(mass, manifest, config, SUPPORTED_FEATURES)


class TwentyFourSevenProvider(MusicProvider):
    """The stations, their streams, and what each is playing."""

    def __init__(self, *args: Any, **kwargs: Any) -> None:
        """Initialize the provider."""
        super().__init__(*args, **kwargs)
        self._lists: dict[str, tuple[float, dict[str, list[ListedSong]]]] = {}
        self._lists_lock = asyncio.Lock()
        self._unregister: Callable[[], None] | None = None

    async def loaded_in_mass(self) -> None:
        """Offer the stations' lists to apps."""
        await super().loaded_in_mass()
        self._unregister = self.mass.register_api_command(
            f"{self.domain}/songs", self.songs, required_scope=Scope.LIBRARY_READ
        )

    async def unload(self, is_removed: bool = False) -> None:
        """Take the command away again."""
        if self._unregister:
            self._unregister()
            self._unregister = None
        await super().unload(is_removed)

    async def songs(self, station: str) -> dict[str, list[dict[str, Any]]]:
        """
        Return what a station is about to play, soonest first, and has played, latest first.

        :param station: The station's id: 80s, afm, dfm, efm or sst.
        """
        lists = await self._read_lists(self._station(station))
        return {name: [asdict(song) for song in songs] for name, songs in lists.items()}

    @property
    def max_concurrent_streams(self) -> None:
        """Allow unlimited concurrent upstream source streams."""
        return None

    @property
    def is_streaming_provider(self) -> bool:
        """Return True if the provider is a streaming provider."""
        return True

    async def get_config_entries(self) -> tuple[ConfigEntry, ...]:
        """Return Config entries: there's nothing to set up."""
        return ()

    async def get_library_radios(self) -> AsyncGenerator[Radio]:
        """Put all five stations in the library."""
        for station in STATIONS.values():
            yield self._radio(station)

    async def browse(self, path: str) -> Sequence[MediaItemType | ItemMapping | BrowseFolder]:
        """
        List the stations, and a folder for each of what it's about to play and has played.

        A song in those can't be played from the station, so opening one looks for it in the
        other music sources.
        """
        base, _, below = path.partition("://")
        station_id, _, below = below.strip("/").partition("/")
        if not station_id:
            return [
                *(self._radio(station) for station in STATIONS.values()),
                *(
                    self._folder(base, s.id, f"{s.name}: coming up and just played", s.logo_url)
                    for s in STATIONS.values()
                ),
            ]
        station = self._station(station_id)
        which, _, index = below.partition("/")
        if not which:
            return [
                self._folder(base, f"{station_id}/{COMING_UP}", "Coming up", station.logo_url),
                self._folder(base, f"{station_id}/{JUST_PLAYED}", "Just played", station.logo_url),
            ]
        if index:
            found = await self.mass.music.search(unquote(index), [MediaType.TRACK], limit=10)
            return found.tracks
        songs = (await self._read_lists(station)).get(which, [])
        return [
            self._folder(
                base,
                f"{station_id}/{which}/{quote(f'{song.artist or song.album} {song.title}'.strip(), safe='')}",
                f"{song.artist} – {song.title}" if song.artist else f"{song.title} ({song.album})",
                song.image_url or station.logo_url,
            )
            for song in songs
        ]

    async def search(
        self, search_query: str, media_types: list[MediaType], limit: int = 5
    ) -> SearchResults:
        """Find stations by name, description or genre."""
        results = SearchResults()
        query = search_query.casefold().strip()
        if MediaType.RADIO in media_types and query:
            results.radio = [
                self._radio(s)
                for s in STATIONS.values()
                if query in " ".join(("24seven.fm", s.name, s.description, *s.genres)).casefold()
            ][:limit]
        return results

    async def get_radio(self, prov_radio_id: str) -> Radio:
        """Return one station."""
        return self._radio(self._station(prov_radio_id))

    async def get_stream_details(self, item_id: str, media_type: MediaType) -> StreamDetails:
        """Return a station's stream, starting with the song it's playing."""
        if media_type != MediaType.RADIO:
            raise UnplayableMediaError(f"Unsupported media type: {media_type}")
        station = self._station(item_id)
        song = await self._read_feed(station, {})
        return StreamDetails(
            provider=self.instance_id,
            item_id=item_id,
            audio_format=AudioFormat(content_type=ContentType.AAC, channels=2, bit_rate=192),
            media_type=MediaType.RADIO,
            stream_type=StreamType.HTTP,
            path=station.stream_url,
            allow_seek=False,
            can_seek=False,
            stream_metadata=self._metadata(station, song) if song else None,
            stream_metadata_update_callback=self._update_metadata,
            stream_metadata_update_interval=MIN_REFRESH,
            # Hands the title sent inside the stream to _update_metadata, not to the screen.
            data={STREAMDETAILS_INBAND_TITLE_HANDOFF_KEY: True, "song": song},
        )

    async def _update_metadata(self, stream_details: StreamDetails, elapsed_time: int) -> None:
        """
        Show the song being heard.

        The title inside the stream says which that is: the feed runs ahead of the buffered sound,
        so its song and cover are only shown once the stream names the same song.

        :param stream_details: The stream to update.
        :param elapsed_time: How long it has played, in seconds.
        """
        station = STATIONS[stream_details.item_id]
        if stream_details.data is None:
            stream_details.data = {}
        data = stream_details.data
        heard = (data.get(STREAMDETAILS_INBAND_TITLE_KEY) or "").strip()
        song: Song | None = data.get("song")
        if heard and song and song.is_called(heard):
            # Known already, so the feed is left alone until the stream moves on.
            if data.get("shown") != song.play_id:
                data["shown"] = song.play_id
                stream_details.stream_metadata = self._metadata(station, song)
            return

        latest = await self._read_feed(station, data)
        if latest and (not heard or latest.is_called(heard)):
            data["song"] = latest
            data["shown"] = latest.play_id
            stream_details.stream_metadata = self._metadata(station, latest)
        elif heard and data.get("shown") != heard:
            # A jingle, or the feed is down or on another song: the stream's own words and the logo.
            data["shown"] = heard
            stream_details.stream_metadata = StreamMetadata(title=heard, image_url=station.logo_url)
        elif not heard and data.get("shown"):
            # Nothing says what's playing any more, so stop saying it's the last song.
            data["song"] = data["shown"] = None
            stream_details.stream_metadata = StreamMetadata(
                title=station.name, image_url=station.logo_url
            )

    async def _read_lists(self, station: Station) -> dict[str, list[ListedSong]]:
        """Return a station's queue and history, read again only once they're a little old."""
        async with self._lists_lock:
            read_at, lists = self._lists.get(station.id, (0.0, {}))
            if lists and time.monotonic() - read_at < LISTS_KEPT:
                return lists
            try:
                coming, played = await asyncio.gather(
                    self._read_list(station.queue_url), self._read_list(station.history_url)
                )
            except (aiohttp.ClientError, TimeoutError, ValueError) as err:
                self.logger.debug("%s's lists can't be read: %s", station.name, err)
                msg = f"{station.name}'s lists can't be read just now"
                raise ProviderUnavailableError(msg) from err
            lists = {COMING_UP: coming, JUST_PLAYED: played}
            self._lists[station.id] = (time.monotonic(), lists)
            return lists

    async def _read_list(self, url: str) -> list[ListedSong]:
        async with self.mass.http_session.get(
            url, timeout=aiohttp.ClientTimeout(total=8), raise_for_status=True
        ) as response:
            return parse_list(await response.json(content_type=None))

    def _folder(self, base: str, item_id: str, name: str, image_url: str) -> BrowseFolder:
        return BrowseFolder(
            item_id=item_id,
            provider=self.instance_id,
            path=f"{base}://{item_id}",
            name=name,
            image=MediaItemImage(
                provider=self.instance_id,
                type=ImageType.THUMB,
                path=image_url,
                remotely_accessible=True,
            ),
        )

    async def _read_feed(self, station: Station, data: dict) -> Song | None:
        """
        Return the song a station's feed names, or None when it can't be had.

        :param station: The station.
        :param data: The stream's scratch data, which remembers when the feed asked to be left alone.
        """
        if time.monotonic() < data.get("retry_at", 0):
            return None
        try:
            async with self.mass.http_session.get(
                station.feed_url, timeout=aiohttp.ClientTimeout(total=8)
            ) as response:
                if response.status != 200:
                    wait = response.headers.get("Retry-After", "")
                    seconds = min(int(wait), 600) if wait.isdecimal() else 30
                    data["retry_at"] = time.monotonic() + max(seconds, MIN_REFRESH)
                    self.logger.debug("%s's feed answered %s", station.name, response.status)
                    return None
                return parse_song(await response.json(content_type=None))
        except (aiohttp.ClientError, TimeoutError, ValueError) as err:
            data["retry_at"] = time.monotonic() + 30
            self.logger.debug("%s's feed can't be read: %s", station.name, err)
            return None

    @staticmethod
    def _station(item_id: str) -> Station:
        if station := STATIONS.get(item_id):
            return station
        raise MediaNotFoundError(f"24seven.FM has no station {item_id}")

    @staticmethod
    def _metadata(station: Station, song: Song) -> StreamMetadata:
        return StreamMetadata(
            title=song.title,
            artist=song.artist or None,
            album=song.album or None,
            image_url=song.artwork_url or station.logo_url,
        )

    def _radio(self, station: Station) -> Radio:
        radio = Radio(
            provider=self.instance_id,
            item_id=station.id,
            name=station.name,
            metadata=MediaItemMetadata(
                description=station.description, genres=set(station.genres)
            ),
            provider_mappings={
                ProviderMapping(
                    provider_domain=self.domain,
                    provider_instance=self.instance_id,
                    item_id=station.id,
                    available=True,
                    audio_format=AudioFormat(content_type=ContentType.AAC, bit_rate=192),
                )
            },
        )
        radio.metadata.add_image(
            MediaItemImage(
                provider=self.instance_id,
                type=ImageType.THUMB,
                path=station.logo_url,
                remotely_accessible=True,
            )
        )
        return radio
