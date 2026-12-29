# 24seven.FM for Music Assistant

Adds the five [24seven.FM](https://24seven.fm) stations to Music Assistant as a music source: 1980s.FM, Adagio.FM,
Death.FM, Entranced.FM and StreamingSoundtracks.com. They play at 192 kbps, and show the song, artist, album and cover
as they change. There's no account to set up.

Written for and tested with Music Assistant 2.11.1. `python3 -B test_feed.py` runs the feed's tests.

## Install (Docker)

Copy `providers/twentyfourseven_fm` next to the server's `docker-compose.yaml`, in a `providers` folder, and mount it
among the server's own providers:

```yaml
    volumes:
      - ./providers/twentyfourseven_fm:/app/venv/lib/python3.14/site-packages/music_assistant/providers/twentyfourseven_fm:ro
```

Then `docker compose up -d`. This restarts Music Assistant, which stops any music.

The path has the image's Python version in it. If 24seven.FM goes missing after an update, find the new path and
correct the line:

```sh
docker exec music-assistant-server python3 -c "import music_assistant.providers as p; print(list(p.__path__)[0])"
```

## Add it

In Music Assistant, as an admin: Settings, Music, Add a music source, then search for 24seven.FM. The stations then
appear under Radio.

## What's coming up, and what has played

Under Browse, 24seven.FM has a folder for each station with its next songs and its last ones. They can't be played from
there, as the station decides the order, so opening one looks for it in your other music sources. The station's history
leaves out the artists, so those show the album instead.

Apps can ask for the same lists with the `twentyfourseven_fm/songs` command, giving the `station` (`80s`, `afm`, `dfm`,
`efm` or `sst`). myTV Music shows them on its Now playing screen.

## Remove it

Remove it in Settings, Music first. Then take the line out of `docker-compose.yaml`, run `docker compose up -d`, and
delete the folder.
