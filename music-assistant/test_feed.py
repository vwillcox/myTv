"""Run with: python3 music-assistant/test_feed.py"""

import importlib.util
import json
import sys
import unittest
from datetime import UTC, datetime, timedelta
from pathlib import Path

_path = Path(__file__).parent / "providers/twentyfourseven_fm/feed.py"
_spec = importlib.util.spec_from_file_location("feed", _path)
feed = importlib.util.module_from_spec(_spec)
sys.modules["feed"] = feed
_spec.loader.exec_module(feed)

NOW = datetime(2026, 10, 17, 17, 53, 45, tzinfo=UTC)
# The example at https://24seven.fm/developers.php
EXAMPLE = json.loads("""{"schema_version": 1, "status": "playing",
 "generated_at": "2026-10-17T17:53:41+00:00", "refresh_after_seconds": 10,
 "track": {"id": "12255", "play_id": "2394629", "title": "Doesn't Really Matter",
  "artist": "Platinum Blonde", "album": "Standing In The Dark",
  "started_at": "2026-10-17T17:52:16+00:00", "duration_seconds": 242.183},
 "artwork_url": "https://1980s.fm/images/cover/500/B00000EGZT.jpg?v=1784914994"}""")


class FeedTest(unittest.TestCase):
    def test_example(self):
        song = feed.parse_song(EXAMPLE, NOW)
        self.assertEqual(("Doesn't Really Matter", "Platinum Blonde", 242), (song.title, song.artist, song.duration))
        self.assertTrue(song.artwork_url.endswith("?v=1784914994"))

    def test_nothing_to_show(self):
        for change in (
            {"status": "unavailable"}, {"track": None}, {"schema_version": 2}, {"generated_at": "soon"},
            {"track": {"title": ""}}, {"generated_at": "2026-10-17T17:53:41"},
        ):
            self.assertIsNone(feed.parse_song(EXAMPLE | change, NOW), change)
        self.assertIsNone(feed.parse_song(EXAMPLE, NOW + timedelta(minutes=2)))
        self.assertIsNone(feed.parse_song("<html>", NOW))

    def test_cover_must_be_https(self):
        self.assertIsNone(feed.parse_song(EXAMPLE | {"artwork_url": "file:///etc/passwd"}, NOW).artwork_url)

    def test_stream_title(self):
        song = feed.parse_song(EXAMPLE, NOW)
        self.assertTrue(song.is_called("Platinum Blonde - Doesn’t Really Matter"))
        self.assertTrue(song.is_called("PLATINUM BLONDE - Doesnt Really Matter "))
        for other in ("", " - ", "Luba - Giving Away A Miracle", "Platinum Blonde"):
            self.assertFalse(song.is_called(other), other)

    def test_lists(self):
        one = {"Artist": "Fixx, The", "Album": "Television&#039;s Greatest Hits 3, 70&#039;s &amp; 80&#039;s", "Track": "One Thing",
               "Length": "194303", "CoverLink": "https://1980s.fm/images/cover/B1.jpg", "RequestedBy": "someone", "Message": "hello"}
        two = one | {"Artist": None, "Length": None, "CoverLink": "http://x/y.jpg", "Track": "Earth, Wind &amp; Fire"}
        first, second = feed.parse_list([one, {"Track": ""}, "?", two])
        self.assertEqual(("The Fixx", "Television's Greatest Hits 3, 70's & 80's", 194), (first.artist, first.album, first.duration))
        self.assertEqual(("", "Earth, Wind & Fire", None, None), (second.artist, second.title, second.duration, second.image_url))
        self.assertNotIn("someone", str(first))
        self.assertEqual([], feed.parse_list({"error": 1}))


if __name__ == "__main__":
    unittest.main()
