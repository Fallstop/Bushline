# Text for Google Play

What the Play Console asks for beyond the listing in `fastlane/metadata/android/en-US/`. The answers to its forms are in [stores.md](stores.md#google-play).

## First release's notes

```text
Version 0.2.0. Offline Topo50, Topo250, OpenStreetMap, aerial and satellite maps for Aotearoa New Zealand, with DOC tracks, huts, campsites, alerts and 45,646 place names. Plan routes, save areas offline, follow or record walks with the screen off and use GPX. Not yet field-tested.
```

## Screenshot descriptions

1. Milford Track traced in red on a Topo50 map around McKinnon Pass, with a panel showing 4 days, 4 DOC alerts, Follow and Save route.
2. Route planner on a Topo50 map showing a 7.58 km purple line with four points from Mintaro Hut, 98% on tracks, and Save route.
3. Route profile below the map with an elevation graph from 618 m to 1,140 m, 7.58 km, 631 m climb, 625 m descent and Mintaro Hut.
4. Following Milford Track on a Topo50 map with a blue position dot, On the track badge, 12.0 km left, pause button and Mintaro Hut.
5. Offline map download framing 4.4 by 4.6 km over McKinnon Pass on Topo50, with Topo and Aerial selected and a Download 11.6 MB button.
6. Mintaro Hut marked on a Topo50 map, with details showing 40 bunks, 620 m altitude, and a predator control alert.

## Foreground service, location

Use case: navigation. Video: the website's `/walk-recording.mp4` (`web/public/`).

```text
Bushline uses a location foreground service when the user records a walk or follows a route, including with the screen off. The service starts only when the user starts a walk. While it runs, a notification stays visible with Pause and End controls. The service stops when the user ends the walk.
```

If it is deferred or interrupted:

```text
If the service is deferred or interrupted, the recorded walk has gaps where location updates stop. Route following also stops updating the walker's position on the route, distance remaining and the next stop.
```

## User-initiated data transfer

```text
Offline map downloads run as user-initiated data transfer jobs after the user selects an area, picks layers, checks the size and starts the download. A visible notification shows download progress while the chosen maps download for offline use.
```

## Closed test

Invitation:

```text
I am running a 14-day closed test on Google Play for Bushline, an offline NZ topo map app I built. You need a Google account and an Android 13 or newer phone (64-bit ARM).

Opt in and install here: [LINK]

Please stay opted in for the full 14 days, open the app a few times and send me anything that breaks. It is free with no ads and no account, and still in development so do not rely on it alone outdoors.
```

Things to try:

```text
1. Search for a DOC hut and open its details and alerts.
2. Plan a route between two points and check the elevation profile and walking time estimate.
3. Save an area for offline use, turn on flight mode, then pan the map, search a place and plan a route.
4. Start recording a short walk, turn the screen off while moving, then end the walk from the app or notification.
5. Export the recorded walk as GPX from the Library.

Send back your phone model, Android version, what you were doing and what went wrong.
```

## Applying for production

Who it is for:

```text
Bushline is for trampers and walkers in Aotearoa New Zealand who use a 64-bit Android 13 or newer phone. It is made for people who plan trips and follow tracks in places with no mobile signal.
```

What it gives them:

```text
Bushline puts LINZ Topo50 and Topo250 maps, OpenStreetMap, aerial and satellite imagery, DOC huts, tracks and alerts, and 45,646 NZ Gazetteer place names in one free app with no ads or account. Trampers can plan routes with elevation profiles and walking time estimates, save chosen map layers offline after checking the download size, follow a route or record a walk with the screen off, and import or export GPX. Routes, places and recorded walks stay on the phone unless exported or shared.
```

The questions about the test and what changed because of it are answered from the test itself.
